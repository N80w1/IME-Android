package com.ime.keyboard.engine

import android.util.LruCache
import com.ime.keyboard.data.CandidateItem
import com.ime.keyboard.data.DictionaryDbHelper
import com.ime.keyboard.data.WordEntry
import com.ime.keyboard.prefs.ImePreferences
import java.util.Locale

/**
 * Feelime-inspired offline Pinyin candidate engine:
 * - Full Pinyin (全拼) with fuzzy sound expansion
 * - Pure Initials (简拼: nh -> 你好, zg -> 中国, wm -> 我们, zgr -> 中国人)
 * - Mixed Pinyin & Prefix Completion (混合简拼/补全: zhg -> 中国, zguo -> 中国, zhongg -> 中国, nhao -> 你好, beij -> 北京)
 * - Single-character guaranteed coverage (单字稳定优先)
 * - Offline Chinese Word Association (中文联想: personal bigrams + 100k dictionary suffix association)
 */
class FuzzyPinyinEngine(
    private val db: DictionaryDbHelper,
    private val prefs: ImePreferences
) {
    private val segmentCache = LruCache<String, List<String>>(256)
    private val expandCache = LruCache<String, List<String>>(256)

    fun queryCandidates(
        rawInput: String,
        prevWord: String = "",
        allowPredictions: Boolean = true,
        includePersonal: Boolean = true,
        limit: Int = 24
    ): List<CandidateItem> {
        val clean = rawInput.lowercase(Locale.US).filter { it in 'a'..'z' }
        if (clean.isEmpty()) {
            if (!allowPredictions || prevWord.isBlank()) return emptyList()
            return queryAssociations(prevWord, includePersonal = includePersonal, limit = 18)
        }

        val syllables = segmentCache.get(rawInput) ?: PinyinSyllableTable.segment(rawInput).also {
            segmentCache.put(rawInput, it)
        }
        val fuzzyRules = prefs.getEnabledFuzzyRules()
        val fullRawLen = rawInput.length
        val isSingleSyllable = syllables.size == 1
        val effectiveLimit = if (isSingleSyllable) maxOf(limit, 300) else maxOf(limit, 80)

        // 1. Exact full-pinyin matches (全拼精确命中)
        val expandedCompacts = expandCompactQueries(syllables, fuzzyRules, maxVariants = 24)
        val exactMatches = db.queryPinyinExact(
            expandedCompacts,
            includePersonal = includePersonal,
            limit = if (isSingleSyllable) 600 else 80
        )

        // 2. Prefix completion on compact pinyin (拼音前缀补全: zhongg -> zhongguo, w -> wo/women)
        val isIncompleteSingle = isSingleSyllable && syllables.first() !in PinyinSyllableTable.VALID_SYLLABLES
        val needsPrefix = exactMatches.size < 30 || isIncompleteSingle || clean.length >= 2
        val prefixMatches = if (needsPrefix) {
            db.queryPinyinPrefix(
                expandedCompacts.take(6),
                includePersonal = includePersonal,
                limit = if (isSingleSyllable) 150 else 50
            )
        } else {
            emptyList()
        }

        // 3. Mixed Pinyin & Initials (简拼 & 混合拼音: nh, zg, zhg, zguo, zhongg, nhao, beij, rgzn)
        val initialsFromSegs = PinyinSyllableTable.extractInitialsFromSegments(syllables)
        val mixedMatches = if (syllables.size in 2..8) {
            val initVariants = expandInitialVariants(initialsFromSegs, fuzzyRules, maxVariants = 12)
            val patternVariants = buildMixedPatterns(syllables, fuzzyRules, maxVariants = 8)
            db.queryMixedPinyin(
                initialsSet = initVariants,
                pinyinPatterns = patternVariants,
                includePersonal = includePersonal,
                limit = 50
            )
        } else {
            emptyList()
        }

        // 4. Pure Initials exact match (纯首字母简拼: nh -> 你好, zg -> 中国, zgr -> 中国人, sh -> 什么/上海)
        val rawInitialKey = if (clean.length in 2..8 && clean.all { it in 'a'..'z' }) clean else ""
        val initialKeys = LinkedHashSet<String>()
        if (rawInitialKey.isNotEmpty()) {
            initialKeys.addAll(expandInitialVariants(rawInitialKey, fuzzyRules, maxVariants = 12))
        }
        if (initialsFromSegs.length in 2..8 && initialsFromSegs != rawInitialKey) {
            initialKeys.addAll(expandInitialVariants(initialsFromSegs, fuzzyRules, maxVariants = 8))
        }
        val initialMatches = if (initialKeys.isNotEmpty()) {
            db.queryByInitials(
                initialsSet = initialKeys.take(16),
                includePersonal = includePersonal,
                limit = 45
            )
        } else {
            emptyList()
        }

        // 5. Initials prefix completion (首字母前缀联想: zgr -> 中华人民共和国 / 中国人民)
        val initialPrefixMatches = if (rawInitialKey.length in 2..6 && exactMatches.isEmpty() && initialMatches.size < 15) {
            db.queryByInitialsPrefix(
                initialPrefixes = expandInitialVariants(rawInitialKey, fuzzyRules, maxVariants = 4),
                includePersonal = includePersonal,
                limit = 20
            )
        } else {
            emptyList()
        }

        // 6. Partial syllable fallback so user can commit character-by-character without losing remaining pinyin
        val partialCandidates = mutableListOf<Pair<WordEntry, Int>>()
        if (syllables.size > 1) {
            val maxPrefixSyls = minOf(syllables.size - 1, 3)
            for (k in maxPrefixSyls downTo 1) {
                val subSyls = syllables.take(k)
                val subLetters = subSyls.sumOf { it.length }
                val rawConsumed = PinyinSyllableTable.rawLengthForLetters(rawInput, subLetters)
                val subExpanded = expandCompactQueries(subSyls, fuzzyRules, maxVariants = 8)
                val subMatches = db.queryPinyinExact(
                    subExpanded,
                    includePersonal = includePersonal,
                    limit = when (k) {
                        1 -> 50
                        2 -> 30
                        else -> 15
                    }
                )
                for (entry in subMatches) {
                    partialCandidates.add(entry to rawConsumed)
                }
            }
        }

        // 7. Bigram boost map from previous committed word
        val bigramBoosts = if (allowPredictions && includePersonal && prevWord.isNotBlank()) {
            db.getNextWordPredictions(prevWord, limit = 20).associate { it.text to it.score }
        } else {
            emptyMap()
        }

        val scoredMap = LinkedHashMap<String, CandidateItem>()

        fun consider(entry: WordEntry, tierBonus: Double, consumedLen: Int, allowSingleCharBonus: Boolean) {
            val isExactInput = entry.pinyinCompact == clean
            val exactBonus = if (isExactInput) 5000.0 else 0.0
            val userBonus = when (entry.source) {
                WordEntry.SOURCE_USER -> 15000.0
                WordEntry.SOURCE_IMPORTED -> 800.0
                WordEntry.SOURCE_BASE -> 0.0
                else -> 350.0
            }
            val bigramBonus = (bigramBoosts[entry.word] ?: 0.0) * 200.0
            val lengthMatchBonus = if (entry.pinyinCompact.length == clean.length) 500.0 else 0.0
            val singleCharBonus = if (allowSingleCharBonus && entry.word.length == 1) 8000.0 else 0.0
            val totalScore = tierBonus + exactBonus + userBonus + bigramBonus + lengthMatchBonus + singleCharBonus + entry.freq

            val existing = scoredMap[entry.word]
            if (existing == null || totalScore > existing.score) {
                scoredMap[entry.word] = CandidateItem(
                    text = entry.word,
                    pinyin = entry.pinyin,
                    score = totalScore,
                    source = entry.source,
                    consumedLength = consumedLen
                )
            }
        }

        // Ranking hierarchy:
        // 1. Exact full pinyin (120k) — single chars prioritized on single-syllable input (wo/ni/shi)
        exactMatches.forEach { consider(it, 120000.0, fullRawLen, allowSingleCharBonus = isSingleSyllable) }

        // 2. Mixed pinyin matches (e.g. zhongg -> 中国, zguo -> 中国, nhao -> 你好, zhg -> 中国)
        mixedMatches.forEach { consider(it, 75000.0, fullRawLen, allowSingleCharBonus = false) }

        // 3. Exact initials (简拼: nh -> 你好, zg -> 中国, wm -> 我们, zgr -> 中国人)
        // Rank above partial single-char fallback so 简拼 immediately surfaces multi-char words!
        val initialsTier = if (clean !in PinyinSyllableTable.VALID_SYLLABLES) 65000.0 else 35000.0
        initialMatches.forEach { consider(it, initialsTier, fullRawLen, allowSingleCharBonus = false) }

        // 4. Compact pinyin prefix completion (e.g. beij -> beijing, zhongg -> zhongguo, w -> wo/women)
        val prefixTier = if (isSingleSyllable && isIncompleteSingle) 55000.0 else 50000.0
        prefixMatches.forEach { entry ->
            // For incomplete single-syllable like "z" or "sh", prefer high-freq single chars & short words
            val singleBonus = isSingleSyllable && isIncompleteSingle
            consider(entry, prefixTier, fullRawLen, allowSingleCharBonus = singleBonus)
        }

        // 5. Initials prefix completion (e.g. zgr -> 中国人民)
        initialPrefixMatches.forEach { consider(it, 32000.0, fullRawLen, allowSingleCharBonus = false) }

        // 6. Partial prefix-syllable fallback (e.g. zhongguo -> 中 consuming zhong)
        partialCandidates.forEach { (entry, consumedLen) ->
            val consumedSyls = PinyinSyllableTable.segment(entry.pinyin).size
            consider(entry, 10000.0 * consumedSyls, consumedLen, allowSingleCharBonus = false)
        }

        return scoredMap.values
            .sortedByDescending { it.score }
            .take(effectiveLimit)
    }

    /**
     * Feelime-style offline Chinese association:
     * Merges learned personal bigrams (highest priority) + 100k dictionary suffix completions.
     */
    private fun queryAssociations(
        prevWord: String,
        includePersonal: Boolean,
        limit: Int
    ): List<CandidateItem> {
        val merged = LinkedHashMap<String, CandidateItem>()
        if (includePersonal) {
            for (item in db.getNextWordPredictions(prevWord, limit = 10)) {
                merged[item.text] = item.copy(score = 50000.0 + item.score * 100.0)
            }
        }
        val dictAssocs = db.getOfflineWordAssociations(
            prevWord = prevWord,
            includePersonal = includePersonal,
            limit = limit
        )
        for (item in dictAssocs) {
            if (!merged.containsKey(item.text)) {
                merged[item.text] = item
            }
        }
        return merged.values.sortedByDescending { it.score }.take(limit)
    }

    private fun buildMixedPatterns(
        syllables: List<String>,
        rules: Set<String>,
        maxVariants: Int
    ): List<String> {
        val patterns = LinkedHashSet<String>()
        patterns.add(PinyinSyllableTable.buildMixedPinyinLikePattern(syllables))
        if (rules.isNotEmpty() && syllables.size <= 4) {
            val firstOpts = expandSingleSyllable(syllables.first(), rules).take(3)
            val tail = syllables.drop(1)
            for (opt in firstOpts) {
                if (patterns.size >= maxVariants) break
                patterns.add(PinyinSyllableTable.buildMixedPinyinLikePattern(listOf(opt) + tail))
            }
        }
        return patterns.toList()
    }

    fun expandSingleSyllable(syllable: String, rules: Set<String>): List<String> {
        if (rules.isEmpty()) return listOf(syllable)
        val cacheKey = "$syllable|${rules.sorted().joinToString(",")}"
        expandCache.get(cacheKey)?.let { return it }

        val initialVariants = LinkedHashSet<String>()
        initialVariants.add(syllable)

        fun swapInitial(a: String, b: String) {
            for (cur in initialVariants.toList()) {
                if (cur.startsWith(b)) {
                    val candidate = a + cur.removePrefix(b)
                    if (candidate.isNotEmpty()) initialVariants.add(candidate)
                } else if (cur.startsWith(a) && !(a.length == 1 && cur.startsWith(b))) {
                    val candidate = b + cur.removePrefix(a)
                    if (candidate.isNotEmpty()) initialVariants.add(candidate)
                }
            }
        }

        if ("z_zh" in rules) swapInitial("z", "zh")
        if ("c_ch" in rules) swapInitial("c", "ch")
        if ("s_sh" in rules) swapInitial("s", "sh")
        if ("l_n" in rules) swapInitial("l", "n")
        if ("f_h" in rules) swapInitial("f", "h")
        if ("r_l" in rules) swapInitial("r", "l")
        if ("k_g" in rules) swapInitial("k", "g")

        val finalVariants = LinkedHashSet<String>(initialVariants)

        fun swapFinal(a: String, b: String) {
            for (cur in finalVariants.toList()) {
                if (cur.endsWith(b)) {
                    finalVariants.add(cur.removeSuffix(b) + a)
                } else if (cur.endsWith(a) && !cur.endsWith(b)) {
                    finalVariants.add(cur.removeSuffix(a) + b)
                }
            }
        }

        if ("ian_iang" in rules) swapFinal("ian", "iang")
        if ("uan_uang" in rules) swapFinal("uan", "uang")
        if ("an_ang" in rules) swapFinal("an", "ang")
        if ("en_eng" in rules) swapFinal("en", "eng")
        if ("in_ing" in rules) swapFinal("in", "ing")

        return finalVariants.toList().also { expandCache.put(cacheKey, it) }
    }

    private fun expandCompactQueries(
        syllables: List<String>,
        rules: Set<String>,
        maxVariants: Int
    ): List<String> {
        if (syllables.isEmpty()) return emptyList()
        var current = listOf("")
        for (syl in syllables) {
            val options = expandSingleSyllable(syl, rules).take(4)
            val next = LinkedHashSet<String>()
            for (prefix in current) {
                for (opt in options) {
                    next.add(prefix + opt)
                    if (next.size >= maxVariants) break
                }
                if (next.size >= maxVariants) break
            }
            current = next.toList()
        }
        return current
    }

    private fun expandInitialVariants(
        initials: String,
        rules: Set<String>,
        maxVariants: Int
    ): List<String> {
        var current = listOf("")
        for (ch in initials) {
            val opts = mutableListOf(ch.toString())
            if ("l_n" in rules) {
                if (ch == 'l') opts.add("n") else if (ch == 'n') opts.add("l")
            }
            if ("f_h" in rules) {
                if (ch == 'f') opts.add("h") else if (ch == 'h') opts.add("f")
            }
            if ("r_l" in rules) {
                if (ch == 'r') opts.add("l") else if (ch == 'l') opts.add("r")
            }
            if ("k_g" in rules) {
                if (ch == 'k') opts.add("g") else if (ch == 'g') opts.add("k")
            }
            val next = LinkedHashSet<String>()
            for (p in current) {
                for (o in opts) {
                    next.add(p + o)
                    if (next.size >= maxVariants) break
                }
                if (next.size >= maxVariants) break
            }
            current = next.toList()
        }
        return current
    }
}
