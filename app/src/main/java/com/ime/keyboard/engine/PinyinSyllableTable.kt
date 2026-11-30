package com.ime.keyboard.engine

import java.util.Locale

/**
 * Standard Mandarin Pinyin syllable set and DP segmentation helper.
 * Supports:
 * - Full pinyin ("zhongguo" -> ["zhong", "guo"])
 * - Pure initials / 简拼 ("nh" -> ["n", "h"], "zg" -> ["z", "g"], "zhg" -> ["zh", "g"])
 * - Mixed pinyin ("zguo" -> ["z", "guo"], "zhongg" -> ["zhong", "g"], "nhao" -> ["n", "hao"])
 * - Manual apostrophe separators ("xi'an" -> ["xi", "an"])
 * - lue/nue -> lve/nve normalization
 */
object PinyinSyllableTable {

    val VALID_SYLLABLES: Set<String> = setOf(
        "a", "ai", "an", "ang", "ao",
        "ba", "bai", "ban", "bang", "bao", "bei", "ben", "beng", "bi", "bian", "biao", "bie", "bin", "bing", "bo", "bu",
        "ca", "cai", "can", "cang", "cao", "ce", "cen", "ceng", "cha", "chai", "chan", "chang", "chao", "che", "chen", "cheng", "chi", "chong", "chou", "chu", "chua", "chuai", "chuan", "chuang", "chui", "chun", "chuo", "ci", "cong", "cou", "cu", "cuan", "cui", "cun", "cuo",
        "da", "dai", "dan", "dang", "dao", "de", "dei", "den", "deng", "di", "dia", "dian", "diao", "die", "ding", "diu", "dong", "dou", "du", "duan", "dui", "dun", "duo",
        "e", "ei", "en", "eng", "er",
        "fa", "fan", "fang", "fei", "fen", "feng", "fo", "fou", "fu",
        "ga", "gai", "gan", "gang", "gao", "ge", "gei", "gen", "geng", "gong", "gou", "gu", "gua", "guai", "guan", "guang", "gui", "gun", "guo",
        "ha", "hai", "han", "hang", "hao", "he", "hei", "hen", "heng", "hong", "hou", "hu", "hua", "huai", "huan", "huang", "hui", "hun", "huo",
        "ji", "jia", "jian", "jiang", "jiao", "jie", "jin", "jing", "jiong", "jiu", "ju", "juan", "jue", "jun",
        "ka", "kai", "kan", "kang", "kao", "ke", "kei", "ken", "keng", "kong", "kou", "ku", "kua", "kuai", "kuan", "kuang", "kui", "kun", "kuo",
        "la", "lai", "lan", "lang", "lao", "le", "lei", "leng", "li", "lia", "lian", "liang", "liao", "lie", "lin", "ling", "liu", "lo", "long", "lou", "lu", "lv", "luan", "lve", "lun", "luo",
        "ma", "mai", "man", "mang", "mao", "me", "mei", "men", "meng", "mi", "mian", "miao", "mie", "min", "ming", "miu", "mo", "mou", "mu",
        "na", "nai", "nan", "nang", "nao", "ne", "nei", "nen", "neng", "ni", "nian", "niang", "niao", "nie", "nin", "ning", "niu", "nong", "nou", "nu", "nv", "nuan", "nve", "nuo",
        "o", "ou",
        "pa", "pai", "pan", "pang", "pao", "pei", "pen", "peng", "pi", "pian", "piao", "pie", "pin", "ping", "po", "pou", "pu",
        "qi", "qia", "qian", "qiang", "qiao", "qie", "qin", "qing", "qiong", "qiu", "qu", "quan", "que", "qun",
        "ran", "rang", "rao", "re", "ren", "reng", "ri", "rong", "rou", "ru", "rua", "ruan", "rui", "run", "ruo",
        "sa", "sai", "san", "sang", "sao", "se", "sen", "seng", "sha", "shai", "shan", "shang", "shao", "she", "shei", "shen", "sheng", "shi", "shou", "shu", "shua", "shuai", "shuan", "shuang", "shui", "shun", "shuo", "si", "song", "sou", "su", "suan", "sui", "sun", "suo",
        "ta", "tai", "tan", "tang", "tao", "te", "teng", "ti", "tian", "tiao", "tie", "ting", "tong", "tou", "tu", "tuan", "tui", "tun", "tuo",
        "wa", "wai", "wan", "wang", "wei", "wen", "weng", "wo", "wu",
        "xi", "xia", "xian", "xiang", "xiao", "xie", "xin", "xing", "xiong", "xiu", "xu", "xuan", "xue", "xun",
        "ya", "yan", "yang", "yao", "ye", "yi", "yin", "ying", "yo", "yong", "you", "yu", "yuan", "yue", "yun",
        "za", "zai", "zan", "zang", "zao", "ze", "zei", "zen", "zeng", "zha", "zhai", "zhan", "zhang", "zhao", "zhe", "zhei", "zhen", "zheng", "zhi", "zhong", "zhou", "zhu", "zhua", "zhuai", "zhuan", "zhuang", "zhui", "zhun", "zhuo", "zi", "zong", "zou", "zu", "zuan", "zui", "zun", "zuo"
    )

    private val VALID_PREFIXES: Set<String> by lazy {
        val set = HashSet<String>()
        for (syl in VALID_SYLLABLES) {
            for (i in 1..syl.length) {
                set.add(syl.substring(0, i))
            }
        }
        set
    }

    private val TWO_CHAR_INITIALS = setOf("zh", "ch", "sh")

    fun normalizeToken(token: String): String = when (token) {
        "lue" -> "lve"
        "nue" -> "nve"
        else -> token
    }

    /**
     * Segments raw pinyin input into syllables.
     * Explicit apostrophes (') are treated as hard syllable boundaries.
     */
    fun segment(rawInput: String): List<String> {
        val lower = rawInput.lowercase(Locale.US)
        val chunks = lower.split('\'')
        val all = mutableListOf<String>()
        for (chunk in chunks) {
            val clean = chunk.filter { it in 'a'..'z' }
            if (clean.isNotEmpty()) {
                all.addAll(segmentContinuousDp(clean).map(::normalizeToken))
            }
        }
        return all
    }

    /**
     * Dynamic programming segmentation minimizing cost:
     * - Full valid syllable: cost 10
     * - Two-char initial (zh/ch/sh) or valid 2-char prefix: cost 22
     * - Single valid consonant/vowel initial: cost 24
     * - Valid 3-char incomplete prefix at end of string (e.g. "zho", "chu"): cost 26
     * - Single unknown char fallback: cost 40
     */
    private fun segmentContinuousDp(s: String): List<String> {
        val n = s.length
        if (n == 0) return emptyList()
        val dp = IntArray(n + 1) { Int.MAX_VALUE / 2 }
        val prev = IntArray(n + 1) { -1 }
        dp[0] = 0

        for (i in 0 until n) {
            if (dp[i] >= Int.MAX_VALUE / 4) continue
            val maxLen = minOf(6, n - i)
            for (len in 1..maxLen) {
                val sub = s.substring(i, i + len)
                val normalized = normalizeToken(sub)
                val isAtEnd = (i + len == n)
                val stepCost = when {
                    normalized in VALID_SYLLABLES -> 10
                    sub in TWO_CHAR_INITIALS -> 22
                    len <= 2 && sub in VALID_PREFIXES -> 24
                    isAtEnd && len in 3..5 && sub in VALID_PREFIXES -> 26
                    len == 1 -> 40
                    else -> continue
                }
                val candidateCost = dp[i] + stepCost
                if (candidateCost < dp[i + len]) {
                    dp[i + len] = candidateCost
                    prev[i + len] = i
                }
            }
        }

        val res = ArrayList<String>()
        var cur = n
        while (cur > 0) {
            val p = prev[cur]
            if (p < 0) break
            res.add(s.substring(p, cur))
            cur = p
        }
        res.reverse()
        return res
    }

    /**
     * Extracts the 1-letter-per-syllable initials key from segmented tokens.
     * E.g. ["zh", "g"] -> "zg", ["zhong", "g"] -> "zg", ["z", "guo"] -> "zg", ["n", "hao"] -> "nh".
     */
    fun extractInitialsFromSegments(segments: List<String>): String {
        return segments.filter { it.isNotEmpty() }.joinToString("") { it.first().toString() }
    }

    /**
     * Builds a SQL LIKE pattern against space-separated `pinyin` column for mixed full+initial input.
     * E.g.:
     * - ["zhong", "g"] -> "zhong g%"
     * - ["z", "guo"] -> "z% guo%"
     * - ["zh", "g"] -> "zh% g%"
     * - ["n", "hao"] -> "n% hao%"
     * - ["bei", "j"] -> "bei j%"
     */
    fun buildMixedPinyinLikePattern(segments: List<String>): String {
        if (segments.isEmpty()) return ""
        return segments.mapIndexed { idx, seg ->
            val isLast = idx == segments.lastIndex
            if (isLast) {
                "$seg%"
            } else if (seg in VALID_SYLLABLES && seg.length > 1) {
                seg
            } else {
                "$seg%"
            }
        }.joinToString(" ")
    }

    fun rawLengthForLetters(rawInput: String, letterCount: Int): Int {
        if (letterCount <= 0) return 0
        var lettersSeen = 0
        var idx = 0
        while (idx < rawInput.length && lettersSeen < letterCount) {
            if (rawInput[idx].lowercaseChar() in 'a'..'z') {
                lettersSeen++
            }
            idx++
        }
        while (idx < rawInput.length && rawInput[idx] == '\'') {
            idx++
        }
        return idx
    }

    fun formatDisplay(rawInput: String): String {
        val segs = segment(rawInput)
        return if (segs.isEmpty()) rawInput else segs.joinToString("'")
    }
}
