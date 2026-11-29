package com.ime.keyboard.prefs

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate

class ImePreferences(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var themeMode: Int
        get() = prefs.getInt(KEY_THEME_MODE, THEME_SYSTEM)
        set(value) {
            prefs.edit().putInt(KEY_THEME_MODE, value).apply()
            applyThemeMode(value)
        }

    fun applyThemeMode(mode: Int = themeMode) {
        val nightMode = when (mode) {
            THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(nightMode)
    }

    fun isDarkKeyboardActive(): Boolean {
        return when (themeMode) {
            THEME_DARK -> true
            THEME_LIGHT -> false
            else -> {
                val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                uiMode == Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    // Anti-mistouch & layout settings (dp)
    var keyHorizontalGapDp: Int
        get() = prefs.getInt(KEY_H_GAP_DP, 7)
        set(value) = prefs.edit().putInt(KEY_H_GAP_DP, value.coerceIn(3, 12)).apply()

    var keyVerticalGapDp: Int
        get() = prefs.getInt(KEY_V_GAP_DP, 10)
        set(value) = prefs.edit().putInt(KEY_V_GAP_DP, value.coerceIn(5, 16)).apply()

    var keyboardHeightDp: Int
        get() = prefs.getInt(KEY_KB_HEIGHT_DP, 264)
        set(value) = prefs.edit().putInt(KEY_KB_HEIGHT_DP, value.coerceIn(210, 320)).apply()

    var debounceMs: Int
        get() = prefs.getInt(KEY_DEBOUNCE_MS, 35)
        set(value) = prefs.edit().putInt(KEY_DEBOUNCE_MS, value.coerceIn(0, 120)).apply()

    var hapticFeedback: Boolean
        get() = prefs.getBoolean(KEY_HAPTIC, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTIC, value).apply()

    /** Vibration strength percentage (10..100). */
    var hapticStrength: Int
        get() = prefs.getInt(KEY_HAPTIC_STRENGTH, 45)
        set(value) = prefs.edit().putInt(KEY_HAPTIC_STRENGTH, value.coerceIn(10, 100)).apply()

    var keyPreviewPopup: Boolean
        get() = prefs.getBoolean(KEY_PREVIEW_POPUP, true)
        set(value) = prefs.edit().putBoolean(KEY_PREVIEW_POPUP, value).apply()

    // English intelligence settings
    var englishAutoCorrect: Boolean
        get() = prefs.getBoolean(KEY_EN_AUTOCORRECT, true)
        set(value) = prefs.edit().putBoolean(KEY_EN_AUTOCORRECT, value).apply()

    var englishSmartCompletion: Boolean
        get() = prefs.getBoolean(KEY_EN_COMPLETION, true)
        set(value) = prefs.edit().putBoolean(KEY_EN_COMPLETION, value).apply()

    var englishAutoCapitalize: Boolean
        get() = prefs.getBoolean(KEY_EN_AUTOCAP, true)
        set(value) = prefs.edit().putBoolean(KEY_EN_AUTOCAP, value).apply()

    // Fuzzy Pinyin master + individual rules
    var fuzzyEnabled: Boolean
        get() = prefs.getBoolean(KEY_FUZZY_MASTER, true)
        set(value) = prefs.edit().putBoolean(KEY_FUZZY_MASTER, value).apply()

    fun isFuzzyRuleEnabled(ruleKey: String): Boolean {
        val defaultOn = ruleKey in DEFAULT_ENABLED_FUZZY_RULES
        return prefs.getBoolean("fuzzy_$ruleKey", defaultOn)
    }

    fun setFuzzyRuleEnabled(ruleKey: String, enabled: Boolean) {
        prefs.edit().putBoolean("fuzzy_$ruleKey", enabled).apply()
    }

    fun getEnabledFuzzyRules(): Set<String> {
        if (!fuzzyEnabled) return emptySet()
        return ALL_FUZZY_RULES.filter { isFuzzyRuleEnabled(it.key) }.map { it.key }.toSet()
    }

    fun setAllFuzzyRules(enabled: Boolean) {
        val editor = prefs.edit().putBoolean(KEY_FUZZY_MASTER, enabled)
        for (rule in ALL_FUZZY_RULES) {
            editor.putBoolean("fuzzy_${rule.key}", enabled)
        }
        editor.apply()
    }

    data class FuzzyRule(
        val key: String,
        val label: String,
        val group: String,
        val left: String,
        val right: String
    )

    companion object {
        const val PREFS_NAME = "ime_settings_prefs"
        const val THEME_SYSTEM = 0
        const val THEME_LIGHT = 1
        const val THEME_DARK = 2

        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_H_GAP_DP = "key_h_gap_dp"
        private const val KEY_V_GAP_DP = "key_v_gap_dp"
        private const val KEY_KB_HEIGHT_DP = "kb_height_dp"
        private const val KEY_DEBOUNCE_MS = "debounce_ms"
        private const val KEY_HAPTIC = "haptic_feedback"
        private const val KEY_HAPTIC_STRENGTH = "haptic_strength"
        private const val KEY_PREVIEW_POPUP = "key_preview_popup"
        private const val KEY_EN_AUTOCORRECT = "en_autocorrect"
        private const val KEY_EN_COMPLETION = "en_completion"
        private const val KEY_EN_AUTOCAP = "en_autocap"
        private const val KEY_FUZZY_MASTER = "fuzzy_master"

        val ALL_FUZZY_RULES = listOf(
            FuzzyRule("z_zh", "z ↔ zh", "声母模糊音", "z", "zh"),
            FuzzyRule("c_ch", "c ↔ ch", "声母模糊音", "c", "ch"),
            FuzzyRule("s_sh", "s ↔ sh", "声母模糊音", "s", "sh"),
            FuzzyRule("l_n", "l ↔ n", "声母模糊音", "l", "n"),
            FuzzyRule("f_h", "f ↔ h", "声母模糊音", "f", "h"),
            FuzzyRule("r_l", "r ↔ l", "声母模糊音", "r", "l"),
            FuzzyRule("k_g", "k ↔ g", "声母模糊音", "k", "g"),
            FuzzyRule("an_ang", "an ↔ ang", "韵母模糊音", "an", "ang"),
            FuzzyRule("en_eng", "en ↔ eng", "韵母模糊音", "en", "eng"),
            FuzzyRule("in_ing", "in ↔ ing", "韵母模糊音", "in", "ing"),
            FuzzyRule("ian_iang", "ian ↔ iang", "韵母模糊音", "ian", "iang"),
            FuzzyRule("uan_uang", "uan ↔ uang", "韵母模糊音", "uan", "uang")
        )

        private val DEFAULT_ENABLED_FUZZY_RULES = setOf(
            "z_zh", "c_ch", "s_sh", "l_n", "an_ang", "en_eng", "in_ing"
        )
    }
}
