package com.ime.keyboard.ime

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.ime.keyboard.prefs.ImePreferences

/**
 * Full keyboard-area edit panel. Directional controls are arranged as a cross:
 * up on top, left/right in the middle, down at the bottom.
 */
class EditPanelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    enum class EditAction { LEFT, RIGHT, UP, DOWN, TOP, BOTTOM, SELECT_ALL, COPY, PASTE }

    interface Listener {
        fun onEditAction(action: EditAction)
        fun onClipboardRequested()
        fun onClipboardInsert(text: String)
        fun onCloseEditMode()
    }

    var listener: Listener? = null
    private val prefs = ImePreferences(context)
    private val buttons = ArrayList<TextView>()
    private val clipboardView: TextView
    private var clipboardText: String = ""
    private var isDark = prefs.isDarkKeyboardActive()

    init {
        orientation = VERTICAL
        setPadding(dp(6), dp(6), dp(6), dp(6))

        clipboardView = TextView(context).apply {
            text = "点“剪切板”查看当前内容"
            textSize = 13f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(36))
            setOnClickListener {
                if (clipboardText.isNotBlank()) {
                    listener?.onClipboardInsert(clipboardText)
                }
            }
        }
        addView(clipboardView)

        val mainRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }

        val leftColumn = verticalColumn()
        leftColumn.addView(actionButton("到顶") { listener?.onEditAction(EditAction.TOP) })
        leftColumn.addView(actionButton("到尾") { listener?.onEditAction(EditAction.BOTTOM) })
        leftColumn.addView(actionButton("全选") { listener?.onEditAction(EditAction.SELECT_ALL) })
        mainRow.addView(leftColumn)

        val dpad = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1.25f)
        }
        dpad.addView(dpadRow(null, actionButton("↑", large = true) { listener?.onEditAction(EditAction.UP) }, null))
        dpad.addView(
            dpadRow(
                actionButton("←", large = true) { listener?.onEditAction(EditAction.LEFT) },
                actionButton("键盘", large = false) { listener?.onCloseEditMode() },
                actionButton("→", large = true) { listener?.onEditAction(EditAction.RIGHT) }
            )
        )
        dpad.addView(dpadRow(null, actionButton("↓", large = true) { listener?.onEditAction(EditAction.DOWN) }, null))
        mainRow.addView(dpad)

        val rightColumn = verticalColumn()
        rightColumn.addView(actionButton("复制") { listener?.onEditAction(EditAction.COPY) })
        rightColumn.addView(actionButton("粘贴") { listener?.onEditAction(EditAction.PASTE) })
        rightColumn.addView(actionButton("剪切板") { listener?.onClipboardRequested() })
        mainRow.addView(rightColumn)

        addView(mainRow)

        val closeButton = actionButton("返回键盘") { listener?.onCloseEditMode() }.apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(52))
        }
        addView(closeButton)

        refreshTheme()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val desiredHeight = dp(prefs.keyboardHeightDp)
        setMeasuredDimension(w, desiredHeight)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(desiredHeight, MeasureSpec.EXACTLY)
        )
    }

    fun setClipboardPreview(text: String, enabled: Boolean) {
        clipboardText = if (enabled) text else ""
        clipboardView.text = when {
            !enabled -> "密码框不显示剪切板"
            text.isBlank() -> "剪切板为空"
            else -> "剪切板：$text"
        }
        clipboardView.isEnabled = enabled && text.isNotBlank()
        refreshTheme()
    }

    fun resetClipboardPreview() {
        clipboardText = ""
        clipboardView.text = "点“剪切板”查看当前内容"
        clipboardView.isEnabled = false
        refreshTheme()
    }

    fun refreshTheme() {
        isDark = prefs.isDarkKeyboardActive()
        setBackgroundColor(if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#D1D5DB"))
        val bg = if (isDark) Color.parseColor("#48484A") else Color.parseColor("#FFFFFF")
        val specialBg = if (isDark) Color.parseColor("#1C1C1E") else Color.parseColor("#ACB3BF")
        val text = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#1C1C1E")
        buttons.forEach { btn ->
            val isSpecial = btn.text.toString() in setOf("到顶", "到尾", "全选", "复制", "粘贴", "剪切板", "返回键盘", "键盘")
            btn.background = rounded(if (isSpecial) specialBg else bg, dp(8))
            btn.setTextColor(text)
        }
        clipboardView.background = rounded(bg, dp(10))
        clipboardView.setTextColor(text)
    }

    private fun verticalColumn(): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
    }

    private fun dpadRow(left: View?, center: View?, right: View?): LinearLayout {
        return LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            addView(left ?: spacer())
            addView(center ?: spacer())
            addView(right ?: spacer())
        }
    }

    private fun spacer(): View = View(context).apply {
        layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
    }

    private fun actionButton(label: String, large: Boolean = false, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            contentDescription = label
            textSize = if (large) 30f else 17f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
            val lp = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            lp.setMargins(dp(2), dp(2), dp(2), dp(2))
            layoutParams = lp
            if (large) {
                // Direction keys repeat while held, like a real cursor pad.
                val handler = Handler(Looper.getMainLooper())
                var repeatRunnable: Runnable? = null
                setOnTouchListener { _, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            onClick()
                            repeatRunnable = object : Runnable {
                                override fun run() {
                                    onClick()
                                    handler.postDelayed(this, 110L)
                                }
                            }
                            handler.postDelayed(repeatRunnable!!, 380L)
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            repeatRunnable?.let { handler.removeCallbacks(it) }
                            repeatRunnable = null
                            true
                        }
                        else -> true
                    }
                }
            } else {
                setOnClickListener { onClick() }
            }
            buttons.add(this)
        }
    }

    private fun rounded(color: Int, radiusPx: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            setColor(color)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
