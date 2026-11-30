package com.ime.keyboard.ime

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.ime.keyboard.data.CandidateItem
import com.ime.keyboard.prefs.ImePreferences

/**
 * Apple iOS-style candidate strip and quick toolbar above the keyboard.
 * Reuses a pool of candidate TextViews to avoid view allocation churn on each keystroke.
 */
class CandidateBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    interface CandidateListener {
        fun onCandidateSelected(item: CandidateItem)
        fun onOpenSettings()
        fun onDismissKeyboard()
        fun onToggleEditMode()
        fun onToggleCandidateExpand()
    }

    var listener: CandidateListener? = null
    private val prefs = ImePreferences(context)

    private val composingView: TextView
    private val scrollView: HorizontalScrollView
    private val candidateContainer: LinearLayout
    private val toolbarContainer: LinearLayout
    private val editBtn: TextView
    private val expandBtn: TextView
    private val settingsBtn: TextView
    private val hideBtn: TextView

    private val pillPool = ArrayList<TextView>(24)
    private var isDark = prefs.isDarkKeyboardActive()

    init {
        orientation = VERTICAL
        setPadding(dp(8), dp(4), dp(8), dp(4))

        composingView = TextView(context).apply {
            textSize = 13f
            visibility = View.GONE
            setPadding(dp(8), dp(1), dp(8), dp(2))
        }
        addView(composingView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val bottomRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        scrollView = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(0, dp(38), 1f)
        }
        candidateContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        scrollView.addView(candidateContainer)
        bottomRow.addView(scrollView)

        toolbarContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        editBtn = makeToolbarChip("编辑") { listener?.onToggleEditMode() }
        expandBtn = makeToolbarChip("候选") { listener?.onToggleCandidateExpand() }.apply {
            visibility = View.GONE
        }
        settingsBtn = makeToolbarChip("设置") { listener?.onOpenSettings() }
        hideBtn = makeToolbarChip("收起") { listener?.onDismissKeyboard() }

        toolbarContainer.addView(editBtn)
        toolbarContainer.addView(expandBtn)
        toolbarContainer.addView(settingsBtn)
        toolbarContainer.addView(hideBtn)
        bottomRow.addView(toolbarContainer)

        addView(bottomRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        refreshTheme()
    }

    private fun makeToolbarChip(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            contentDescription = label
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            lp.marginStart = dp(6)
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }

    fun refreshTheme() {
        isDark = prefs.isDarkKeyboardActive()
        setBackgroundColor(if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#D1D5DB"))
        composingView.setTextColor(if (isDark) Color.parseColor("#0A84FF") else Color.parseColor("#007AFF"))

        val chipBg = if (isDark) Color.parseColor("#3A3A3C") else Color.parseColor("#FFFFFF")
        val chipText = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#1C1C1E")
        listOf(editBtn, expandBtn, settingsBtn, hideBtn).forEach { btn ->
            btn.background = roundedPill(chipBg, dp(8))
            btn.setTextColor(chipText)
        }
    }

    fun setComposingText(text: String) {
        if (text.isBlank()) {
            composingView.visibility = View.GONE
            composingView.text = ""
        } else {
            composingView.visibility = View.VISIBLE
            composingView.text = text
        }
    }

    fun setCandidates(items: List<CandidateItem>) {
        scrollView.scrollTo(0, 0)

        if (items.isEmpty()) {
            for (tv in pillPool) tv.visibility = View.GONE
            toolbarContainer.visibility = View.VISIBLE
            editBtn.visibility = View.VISIBLE
            expandBtn.visibility = View.GONE
            settingsBtn.visibility = View.VISIBLE
            hideBtn.visibility = View.VISIBLE
            return
        }

        // With candidates on screen, collapse edit/settings/hide so the candidate strip gets the width.
        toolbarContainer.visibility = View.VISIBLE
        editBtn.visibility = View.GONE
        expandBtn.visibility = View.VISIBLE
        settingsBtn.visibility = View.GONE
        hideBtn.visibility = View.GONE

        val primaryText = if (isDark) Color.parseColor("#FFFFFF") else Color.parseColor("#111111")
        val accentText = if (isDark) Color.parseColor("#0A84FF") else Color.parseColor("#007AFF")
        val pillBg = if (isDark) Color.parseColor("#3A3A3C") else Color.parseColor("#FFFFFF")
        val topPillBg = if (isDark) Color.parseColor("#1E3A5F") else Color.parseColor("#E8F2FF")

        val stripItems = items.take(50)
        while (pillPool.size < stripItems.size) {
            val tv = TextView(context).apply {
                textSize = 16f
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(6), dp(14), dp(6))
                val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                lp.marginEnd = dp(8)
                layoutParams = lp
                background = roundedPill(pillBg, dp(10))
            }
            pillPool.add(tv)
            candidateContainer.addView(tv)
        }

        for (i in pillPool.indices) {
            val tv = pillPool[i]
            if (i < stripItems.size) {
                val item = stripItems[i]
                val isFirst = i == 0
                tv.visibility = View.VISIBLE
                tv.text = if (item.isCorrection) "${item.text}*" else item.text
                tv.contentDescription = item.text
                tv.setTextColor(if (isFirst || item.isCorrection) accentText else primaryText)
                (tv.background as? GradientDrawable)?.setColor(if (isFirst) topPillBg else pillBg)
                tv.setOnClickListener { listener?.onCandidateSelected(item) }
            } else {
                tv.visibility = View.GONE
            }
        }
    }

    private fun roundedPill(color: Int, radiusPx: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            setColor(color)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
