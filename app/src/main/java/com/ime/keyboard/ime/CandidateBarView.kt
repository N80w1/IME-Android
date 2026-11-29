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

    enum class EditAction { LEFT, RIGHT, UP, DOWN, TOP, BOTTOM, SELECT_ALL, COPY, PASTE }

    interface CandidateListener {
        fun onCandidateSelected(item: CandidateItem)
        fun onOpenSettings()
        fun onQuickToggleTheme()
        fun onDismissKeyboard()
        fun onEditAction(action: EditAction)
        fun onClipboardRequested()
        fun onClipboardInsert(text: String)
    }

    var listener: CandidateListener? = null
    private val prefs = ImePreferences(context)

    private val composingView: TextView
    private val scrollView: HorizontalScrollView
    private val candidateContainer: LinearLayout
    private val toolbarContainer: LinearLayout
    private val editBtn: TextView
    private val settingsBtn: TextView
    private val themeBtn: TextView
    private val hideBtn: TextView
    private val editPanel: HorizontalScrollView
    private val editChipContainer: LinearLayout
    private val clipboardView: TextView
    private val editChips = ArrayList<TextView>()
    private var clipboardText: String = ""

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
        editBtn = makeToolbarChip("编辑") { toggleEditPanel() }
        settingsBtn = makeToolbarChip("设置") { listener?.onOpenSettings() }
        themeBtn = makeToolbarChip("深/浅") { listener?.onQuickToggleTheme() }
        hideBtn = makeToolbarChip("收起") { listener?.onDismissKeyboard() }

        toolbarContainer.addView(editBtn)
        toolbarContainer.addView(themeBtn)
        toolbarContainer.addView(settingsBtn)
        toolbarContainer.addView(hideBtn)
        bottomRow.addView(toolbarContainer)

        addView(bottomRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        editChipContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(2))
        }
        addEditChip("←") { listener?.onEditAction(EditAction.LEFT) }
        addEditChip("→") { listener?.onEditAction(EditAction.RIGHT) }
        addEditChip("↑") { listener?.onEditAction(EditAction.UP) }
        addEditChip("↓") { listener?.onEditAction(EditAction.DOWN) }
        addEditChip("到顶") { listener?.onEditAction(EditAction.TOP) }
        addEditChip("到尾") { listener?.onEditAction(EditAction.BOTTOM) }
        addEditChip("全选") { listener?.onEditAction(EditAction.SELECT_ALL) }
        addEditChip("复制") { listener?.onEditAction(EditAction.COPY) }
        addEditChip("粘贴") { listener?.onEditAction(EditAction.PASTE) }
        addEditChip("剪切板") {
            clipboardView.visibility = View.VISIBLE
            listener?.onClipboardRequested()
        }
        addEditChip("关闭") { hideEditPanel() }

        editPanel = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            addView(editChipContainer)
        }
        addView(editPanel)

        clipboardView = TextView(context).apply {
            visibility = View.GONE
            textSize = 13f
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(12), dp(8), dp(12), dp(8))
            val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(4)
            layoutParams = lp
            setOnClickListener {
                if (clipboardText.isNotBlank()) {
                    listener?.onClipboardInsert(clipboardText)
                }
            }
        }
        addView(clipboardView)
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

    private fun addEditChip(label: String, onClick: () -> Unit) {
        val chip = makeToolbarChip(label, onClick)
        chip.textSize = 13f
        editChips.add(chip)
        editChipContainer.addView(chip)
    }

    private fun toggleEditPanel() {
        if (editPanel.visibility == View.VISIBLE) {
            hideEditPanel()
        } else {
            editPanel.visibility = View.VISIBLE
            refreshTheme()
        }
    }

    fun hideEditPanel() {
        editPanel.visibility = View.GONE
        clipboardView.visibility = View.GONE
        clipboardText = ""
    }

    fun setClipboardPreview(text: String, enabled: Boolean) {
        clipboardText = if (enabled) text else ""
        clipboardView.text = when {
            !enabled -> "密码框不显示剪切板"
            text.isBlank() -> "剪切板为空"
            else -> "剪切板：$text"
        }
        clipboardView.isEnabled = enabled && text.isNotBlank()
        clipboardView.visibility = View.VISIBLE
        refreshTheme()
    }

    fun refreshTheme() {
        isDark = prefs.isDarkKeyboardActive()
        setBackgroundColor(if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#D1D5DB"))
        composingView.setTextColor(if (isDark) Color.parseColor("#0A84FF") else Color.parseColor("#007AFF"))

        val chipBg = if (isDark) Color.parseColor("#3A3A3C") else Color.parseColor("#FFFFFF")
        val chipText = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#1C1C1E")
        listOf(editBtn, settingsBtn, themeBtn, hideBtn).forEach { btn ->
            btn.background = roundedPill(chipBg, dp(8))
            btn.setTextColor(chipText)
        }
        editChips.forEach { chip ->
            chip.background = roundedPill(chipBg, dp(8))
            chip.setTextColor(chipText)
        }
        clipboardView.background = roundedPill(chipBg, dp(10))
        clipboardView.setTextColor(chipText)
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
            return
        }

        toolbarContainer.visibility = if (composingView.visibility == View.VISIBLE) View.GONE else View.VISIBLE

        val primaryText = if (isDark) Color.parseColor("#FFFFFF") else Color.parseColor("#111111")
        val accentText = if (isDark) Color.parseColor("#0A84FF") else Color.parseColor("#007AFF")
        val pillBg = if (isDark) Color.parseColor("#3A3A3C") else Color.parseColor("#FFFFFF")
        val topPillBg = if (isDark) Color.parseColor("#1E3A5F") else Color.parseColor("#E8F2FF")

        while (pillPool.size < items.size) {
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
            if (i < items.size) {
                val item = items[i]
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
