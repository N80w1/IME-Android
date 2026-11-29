package com.ime.keyboard.engine

import com.ime.keyboard.data.CandidateItem
import com.ime.keyboard.data.DictionaryDbHelper
import com.ime.keyboard.prefs.ImePreferences
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.min

class EnglishSpellEngine(
    private val db: DictionaryDbHelper,
    private val prefs: ImePreferences
) {

    fun suggest(rawInput: String, includePersonal: Boolean = true, limit: Int = 12): List<CandidateItem> {
        val clean = rawInput.trim()
        if (clean.isEmpty()) return emptyList()
        val lower = clean.lowercase(Locale.US)
        val preserveUpper = clean.first().isUpperCase()
        val allCaps = clean.length > 1 && clean.all { it.isUpperCase() }

        fun applyCase(word: String): String {
            return when {
                allCaps -> word.uppercase(Locale.US)
                preserveUpper -> word.replaceFirstChar { it.uppercaseChar() }
                else -> word
            }
        }

        val candidates = LinkedHashMap<String, CandidateItem>()

        if (prefs.englishSmartCompletion) {
            val completions = db.queryEnglishPrefix(lower, includePersonal = includePersonal, limit = 20)
            for ((word, freq) in completions) {
                val formatted = applyCase(word)
                val isExact = word.equals(lower, ignoreCase = true)
                val score = (if (isExact) 5000.0 else 2500.0) + freq
                candidates[formatted.lowercase(Locale.US)] = CandidateItem(
                    text = formatted,
                    score = score,
                    isCorrection = false
                )
            }
        }

        val hasExactMatch = candidates.containsKey(lower)
        if (prefs.englishAutoCorrect && lower.length >= 2 && !hasExactMatch) {
            val pool = db.queryEnglishCandidatesForCorrection(lower, includePersonal = includePersonal, limit = 900)
            val maxDist = if (lower.length <= 4) 1.5 else 2.2
            for ((word, freq) in pool) {
                val wLower = word.lowercase(Locale.US)
                if (candidates.containsKey(wLower)) continue
                val dist = weightedDamerauLevenshtein(lower, wLower)
                if (dist <= maxDist) {
                    val formatted = applyCase(word)
                    val score = 3800.0 - dist * 1200.0 + min(freq.toDouble(), 1000.0) * 0.5
                    candidates[wLower] = CandidateItem(
                        text = formatted,
                        score = score,
                        isCorrection = true
                    )
                }
            }
        }

        val sorted = candidates.values.sortedByDescending { it.score }.toMutableList()
        if (sorted.none { it.text.equals(clean, ignoreCase = true) }) {
            sorted.add(minOf(1, sorted.size), CandidateItem(text = clean, score = 2600.0))
        }
        return sorted.take(limit)
    }

    fun recordCommittedWord(word: String) {
        db.recordEnglishWord(word)
    }

    internal fun weightedDamerauLevenshtein(a: String, b: String): Double {
        val m = a.length
        val n = b.length
        val dp = Array(m + 1) { DoubleArray(n + 1) }

        for (i in 0..m) dp[i][0] = i.toDouble()
        for (j in 0..n) dp[0][j] = j.toDouble()

        for (i in 1..m) {
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0.0 else keySubstitutionCost(a[i - 1], b[j - 1])
                var best = min(
                    min(dp[i - 1][j] + 1.0, dp[i][j - 1] + 1.0),
                    dp[i - 1][j - 1] + cost
                )
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = min(best, dp[i - 2][j - 2] + 0.65)
                }
                dp[i][j] = best
            }
        }
        return dp[m][n]
    }

    private fun keySubstitutionCost(c1: Char, c2: Char): Double {
        val p1 = QWERTY_COORDS[c1] ?: return 1.0
        val p2 = QWERTY_COORDS[c2] ?: return 1.0
        val dist = hypot(p1.first - p2.first, p1.second - p2.second)
        return when {
            dist <= 1.25 -> 0.45
            dist <= 2.1 -> 0.75
            else -> 1.0
        }
    }

    companion object {
        private val QWERTY_COORDS: Map<Char, Pair<Double, Double>> = mapOf(
            'q' to (0.0 to 0.0), 'w' to (1.0 to 0.0), 'e' to (2.0 to 0.0), 'r' to (3.0 to 0.0),
            't' to (4.0 to 0.0), 'y' to (5.0 to 0.0), 'u' to (6.0 to 0.0), 'i' to (7.0 to 0.0),
            'o' to (8.0 to 0.0), 'p' to (9.0 to 0.0),
            'a' to (0.5 to 1.0), 's' to (1.5 to 1.0), 'd' to (2.5 to 1.0), 'f' to (3.5 to 1.0),
            'g' to (4.5 to 1.0), 'h' to (5.5 to 1.0), 'j' to (6.5 to 1.0), 'k' to (7.5 to 1.0),
            'l' to (8.5 to 1.0),
            'z' to (1.5 to 2.0), 'x' to (2.5 to 2.0), 'c' to (3.5 to 2.0), 'v' to (4.5 to 2.0),
            'b' to (5.5 to 2.0), 'n' to (6.5 to 2.0), 'm' to (7.5 to 2.0)
        )
    }
}
