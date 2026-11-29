package com.ime.keyboard.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ime.keyboard.R
import com.ime.keyboard.data.DictionaryDbHelper
import com.ime.keyboard.databinding.ActivityMainBinding
import com.ime.keyboard.ime.HapticHelper
import com.ime.keyboard.prefs.ImePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: ImePreferences
    private lateinit var db: DictionaryDbHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = ImePreferences(this)
        prefs.applyThemeMode()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = DictionaryDbHelper.getInstance(this)
        setupImeActivationButtons()
        setupThemeSegmentedControl()
        setupKeyboardLayoutSliders()
        setupFeatureSwitches()
        setupNavigationRows()
    }

    override fun onResume() {
        super.onResume()
        refreshImeStatus()
        refreshWordCountSummary()
    }

    private fun setupImeActivationButtons() {
        binding.btnEnableIme.setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        binding.btnSwitchIme.setOnClickListener {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
    }

    private fun refreshImeStatus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val defaultIme = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        val active = defaultIme.contains(packageName)

        binding.tvImeStatus.text = when {
            active -> "状态：已启用并设为当前输入法"
            enabled -> "状态：已启用，点击下方「切换输入法」即可使用"
            else -> "状态：尚未启用，请先在系统设置中开启 IME"
        }
        binding.tvImeStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (active) R.color.ios_green else R.color.ios_blue
            )
        )
    }

    private fun refreshWordCountSummary() {
        lifecycleScope.launch(Dispatchers.IO) {
            db.ensureBaseDictionariesLoaded()
            val userCount = db.getUserWordCount()
            val totalCount = db.getTotalWordCount()
            withContext(Dispatchers.Main) {
                binding.tvDictCountBadge.text = "个人 $userCount / 总计 $totalCount 词"
            }
        }
    }

    private fun setupThemeSegmentedControl() {
        fun renderSegments(selected: Int) {
            val map = listOf(
                ImePreferences.THEME_SYSTEM to binding.segThemeSystem,
                ImePreferences.THEME_LIGHT to binding.segThemeLight,
                ImePreferences.THEME_DARK to binding.segThemeDark
            )
            for ((mode, tv) in map) {
                val isSelected = (mode == selected)
                tv.setBackgroundResource(
                    if (isSelected) R.drawable.ios_segment_selected else android.R.color.transparent
                )
                tv.setTextColor(
                    ContextCompat.getColor(
                        this,
                        if (isSelected) R.color.ios_text_primary else R.color.ios_text_secondary
                    )
                )
            }
        }

        renderSegments(prefs.themeMode)

        fun selectTheme(mode: Int) {
            if (prefs.themeMode != mode) {
                prefs.themeMode = mode
                renderSegments(mode)
                recreate()
            }
        }

        binding.segThemeSystem.setOnClickListener { selectTheme(ImePreferences.THEME_SYSTEM) }
        binding.segThemeLight.setOnClickListener { selectTheme(ImePreferences.THEME_LIGHT) }
        binding.segThemeDark.setOnClickListener { selectTheme(ImePreferences.THEME_DARK) }
    }

    private fun setupKeyboardLayoutSliders() {
        bindSlider(
            seekBar = binding.seekHGap,
            label = binding.tvHGapValue,
            min = 3,
            max = 12,
            initial = prefs.keyHorizontalGapDp,
            unit = "dp"
        ) { prefs.keyHorizontalGapDp = it }

        bindSlider(
            seekBar = binding.seekVGap,
            label = binding.tvVGapValue,
            min = 5,
            max = 16,
            initial = prefs.keyVerticalGapDp,
            unit = "dp"
        ) { prefs.keyVerticalGapDp = it }

        bindSlider(
            seekBar = binding.seekKbHeight,
            label = binding.tvKbHeightValue,
            min = 210,
            max = 320,
            initial = prefs.keyboardHeightDp,
            unit = "dp"
        ) { prefs.keyboardHeightDp = it }
    }

    private fun bindSlider(
        seekBar: SeekBar,
        label: TextView,
        min: Int,
        max: Int,
        initial: Int,
        unit: String,
        onSave: (Int) -> Unit
    ) {
        seekBar.max = max - min
        seekBar.progress = (initial - min).coerceIn(0, max - min)
        label.text = "$initial $unit"
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val value = min + progress
                label.text = "$value $unit"
                if (fromUser) onSave(value)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun setupFeatureSwitches() {
        binding.switchKeyPreview.isChecked = prefs.keyPreviewPopup
        binding.switchKeyPreview.setOnCheckedChangeListener { _, isChecked ->
            prefs.keyPreviewPopup = isChecked
        }

        binding.switchHaptic.isChecked = prefs.hapticFeedback
        updateHapticStrengthRowState(prefs.hapticFeedback)
        binding.switchHaptic.setOnCheckedChangeListener { _, isChecked ->
            prefs.hapticFeedback = isChecked
            updateHapticStrengthRowState(isChecked)
            if (isChecked) {
                HapticHelper.vibrateKey(this, prefs.hapticStrength)
            }
        }

        // Vibration strength: 10..100% with tactile preview on release
        binding.seekHapticStrength.max = 90
        binding.seekHapticStrength.progress = (prefs.hapticStrength - 10).coerceIn(0, 90)
        binding.tvHapticStrengthValue.text = "${prefs.hapticStrength}%"
        binding.seekHapticStrength.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = 10 + progress
                binding.tvHapticStrengthValue.text = "$pct%"
                if (fromUser) prefs.hapticStrength = pct
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                if (prefs.hapticFeedback) {
                    HapticHelper.vibrateKey(this@MainActivity, prefs.hapticStrength)
                }
            }
        })

        binding.switchEnAutoCorrect.isChecked = prefs.englishAutoCorrect
        binding.switchEnAutoCorrect.setOnCheckedChangeListener { _, isChecked ->
            prefs.englishAutoCorrect = isChecked
        }

        binding.switchEnCompletion.isChecked = prefs.englishSmartCompletion
        binding.switchEnCompletion.setOnCheckedChangeListener { _, isChecked ->
            prefs.englishSmartCompletion = isChecked
        }
    }

    private fun updateHapticStrengthRowState(enabled: Boolean) {
        binding.rowHapticStrength.alpha = if (enabled) 1.0f else 0.45f
        binding.seekHapticStrength.isEnabled = enabled
    }

    private fun setupNavigationRows() {
        binding.rowFuzzySettings.setOnClickListener {
            startActivity(Intent(this, FuzzySettingsActivity::class.java))
        }
        binding.rowDictManager.setOnClickListener {
            startActivity(Intent(this, DictionaryManagerActivity::class.java))
        }
        binding.rowLexiconDownload.setOnClickListener {
            startActivity(Intent(this, LexiconDownloadActivity::class.java))
        }
    }
}
