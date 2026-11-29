package com.ime.keyboard.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.ime.keyboard.R
import com.ime.keyboard.databinding.ActivityFuzzySettingsBinding
import com.ime.keyboard.prefs.ImePreferences

class FuzzySettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFuzzySettingsBinding
    private lateinit var prefs: ImePreferences
    private val ruleSwitches = mutableMapOf<String, SwitchCompat>()

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = ImePreferences(this)
        super.onCreate(savedInstanceState)
        binding = ActivityFuzzySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }

        binding.switchFuzzyMaster.isChecked = prefs.fuzzyEnabled
        binding.switchFuzzyMaster.setOnCheckedChangeListener { _, isChecked ->
            prefs.fuzzyEnabled = isChecked
            updateRuleSwitchesEnabled(isChecked)
        }

        binding.btnEnableAll.setOnClickListener {
            prefs.setAllFuzzyRules(true)
            binding.switchFuzzyMaster.isChecked = true
            ruleSwitches.values.forEach { it.isChecked = true }
            updateRuleSwitchesEnabled(true)
        }

        binding.btnDisableAll.setOnClickListener {
            prefs.setAllFuzzyRules(false)
            binding.switchFuzzyMaster.isChecked = false
            ruleSwitches.values.forEach { it.isChecked = false }
            updateRuleSwitchesEnabled(false)
        }

        populateRuleGroups()
        updateRuleSwitchesEnabled(prefs.fuzzyEnabled)
    }

    private fun populateRuleGroups() {
        val initials = ImePreferences.ALL_FUZZY_RULES.filter { it.group == "声母模糊音" }
        val finals = ImePreferences.ALL_FUZZY_RULES.filter { it.group == "韵母模糊音" }
        addRulesToContainer(binding.containerInitials, initials)
        addRulesToContainer(binding.containerFinals, finals)
    }

    private fun addRulesToContainer(container: LinearLayout, rules: List<ImePreferences.FuzzyRule>) {
        container.removeAllViews()
        val inflater = LayoutInflater.from(this)
        rules.forEachIndexed { idx, rule ->
            val row = inflater.inflate(R.layout.item_ios_switch_row, container, false)
            val tvTitle = row.findViewById<TextView>(R.id.tvRowTitle)
            val sw = row.findViewById<SwitchCompat>(R.id.switchRow)
            val divider = row.findViewById<View>(R.id.viewDivider)

            tvTitle.text = rule.label
            sw.isChecked = prefs.isFuzzyRuleEnabled(rule.key)
            sw.setOnCheckedChangeListener { _, isChecked ->
                prefs.setFuzzyRuleEnabled(rule.key, isChecked)
            }
            divider.visibility = if (idx == rules.lastIndex) View.GONE else View.VISIBLE

            ruleSwitches[rule.key] = sw
            container.addView(row)
        }
    }

    private fun updateRuleSwitchesEnabled(enabled: Boolean) {
        val alpha = if (enabled) 1.0f else 0.45f
        binding.containerInitials.alpha = alpha
        binding.containerFinals.alpha = alpha
        ruleSwitches.values.forEach { it.isEnabled = enabled }
    }
}
