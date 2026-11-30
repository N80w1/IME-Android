package com.ime.keyboard.engine

import android.util.LruCache
import com.ime.keyboard.data.CandidateItem
import com.ime.keyboard.data.DictionaryDbHelper
import com.ime.keyboard.data.WordEntry
import com.ime.keyboard.prefs.ImePreferences
import java.util.Locale

class FuzzyPinyinEngine(
    private val db: DictionaryDbHelper,
    private val prefs: ImePreferences
) {
    private val segmentCache = LruCache<String, List<String>>(128)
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
            return if (allowPredictions && includePersonal && prevWord.isNotBlank()) {
                db.getNextWordPredictions(prevWord, limit = 10)
            } else {
                emptyList()
            }
        }

        val syllables = segmentCache.get(rawInput) ?: PinyinSyllableTable.segment(rawInput).also {
            segmentCache.put(rawInput, it)
        }
        val fuzzyRules = prefs.getEnabledFuzzyRules()
        val fullRawLen = rawInput.length

        val isSingleSyllable = syllables.size == 1
        val effectiveLimit = if (isSingleSyllable) maxOf(limit, 300) else maxOf(limit, 60)
        val expandedCompacts = expandCompactQueries(syllables, fuzzyRules, maxVariants = 24)
        val exactMatches = db.queryPinyinExact(
            expandedCompacts,
            includePersonal = includePersonal,
            limit = if (isSingleSyllable) 700 else 60
        )

        val needsPrefix = exactMatches.size < effectiveLimit ||
            (isSingleSyllable && syllables.first() !in PinyinSyllableTable.VALID_SYLLABLES)
        val prefixMatches = if (needsPrefix) {
            db.queryPinyinPrefix(
                expandedCompacts.take(8),
                includePersonal = includePersonal,
                limit = if (isSingleSyllable) 200 else 40
            )
        } else {
            emptyList()
        }

        val initialMatches = if (clean.length in 2..6 && syllables.all { it.length <= 2 }) {
            val initVariants = expandInitialVariants(clean, fuzzyRules, maxVariants = 12)
            db.queryByInitials(initVariants, includePersonal = includePersonal, limit = 18)
        } else {
            emptyList()
        }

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
                    limit = when (k) { 1 -> 80; 2 -> 40; else -> 20 }
                )
                for (entry in subMatches) {
                    partialCandidates.add(entry to rawConsumed)
                }
                // Longer consumed prefixes rank above shorter ones via tier below.
            }
        }

        val bigramBoosts = if (allowPredictions && includePersonal && prevWord.isNotBlank()) {
            db.getNextWordPredictions(prevWord, limit = 20).associate { it.text to it.score }
        } else {
            emptyMap()
        }

        val scoredMap = LinkedHashMap<String, CandidateItem>()

        fun consider(entry: WordEntry, tierBonus: Double, consumedLen: Int) {
            val isExactInput = entry.pinyinCompact == clean
            val exactBonus = if (isExactInput) 1200.0 else 0.0
            val userBonus = when (entry.source) {
                WordEntry.SOURCE_USER -> 20000.0
                WordEntry.SOURCE_IMPORTED -> 500.0
                WordEntry.SOURCE_BASE -> 0.0
                else -> 250.0
            }
            val bigramBonus = (bigramBoosts[entry.word] ?: 0.0) * 180.0
            val lengthMatchBonus = if (entry.pinyinCompact.length == clean.length) 200.0 else 0.0
            val singleCharBonus = if (entry.word.length == 1 && (syllables.size == 1 || entry.pinyinCompact == syllables.firstOrNull())) 5000.0 else 0.0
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

        // Exact full-syllable matches must always outrank prefix matches (e.g. dan vs dang).
        exactMatches.forEach { consider(it, 100000.0, fullRawLen) }
        prefixMatches.forEach { consider(it, 2000.0, fullRawLen) }
        initialMatches.forEach { consider(it, 1000.0, fullRawLen) }
        partialCandidates.forEach { (entry, consumedLen) ->
            val consumedSyls = PinyinSyllableTable.segment(entry.pinyin).size
            consider(entry, 10000.0 * consumedSyls, consumedLen)
        }

        return scoredMap.values
            .sortedByDescending { it.score }
            .take(effectiveLimit)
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
