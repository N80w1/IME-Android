package com.ime.keyboard.ime

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.ime.keyboard.prefs.ImePreferences

/**
 * Full keyboard-area edit panel modeled on mainstream IME text-editing panels:
 * a circular directional pad on the left (center toggles selection mode),
 * document start/end below it, and a large action grid on the right.
 */
class EditPanelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    enum class EditAction {
        LEFT, RIGHT, UP, DOWN,
        SEL_LEFT, SEL_RIGHT, SEL_UP, SEL_DOWN,
        TOP, BOTTOM, SELECT_ALL, COPY, PASTE, DELETE, ENTER
    }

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
    private var selectionMode = false
    private lateinit var selectCenter: TextView
    private lateinit var circlePad: FrameLayout

    init {
        orientation = VERTICAL
        setPadding(dp(8), dp(6), dp(8), dp(8))

        clipboardView = TextView(context).apply {
            text = "点“剪贴板”查看当前内容"
            textSize = 13f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(34))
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

        // Left: circular pad + start/end
        val leftArea = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1.05f)
        }
        circlePad = FrameLayout(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        circlePad.addView(arrowButton("∧", Gravity.TOP or Gravity.CENTER_HORIZONTAL) { fireDirection(EditAction.UP, EditAction.SEL_UP) })
        circlePad.addView(arrowButton("∨", Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL) { fireDirection(EditAction.DOWN, EditAction.SEL_DOWN) })
        circlePad.addView(arrowButton("〈", Gravity.CENTER_VERTICAL or Gravity.START) { fireDirection(EditAction.LEFT, EditAction.SEL_LEFT) })
        circlePad.addView(arrowButton("〉", Gravity.CENTER_VERTICAL or Gravity.END) { fireDirection(EditAction.RIGHT, EditAction.SEL_RIGHT) })
        selectCenter = TextView(context).apply {
            text = "选择"
            contentDescription = "选择"
            textSize = 16f
            gravity = Gravity.CENTER
            val size = dp(76)
            layoutParams = FrameLayout.LayoutParams(size, size, Gravity.CENTER)
            setOnClickListener {
                selectionMode = !selectionMode
                refreshTheme()
            }
            buttons.add(this)
        }
        circlePad.addView(selectCenter)
        leftArea.addView(circlePad)

        val edgeRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(58))
        }
        edgeRow.addView(roundButton("⇤") { listener?.onEditAction(EditAction.TOP) })
        edgeRow.addView(roundButton("⇥") { listener?.onEditAction(EditAction.BOTTOM) })
        leftArea.addView(edgeRow)
        mainRow.addView(leftArea)

        // Right: action grid 3x2
        val grid = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        }
        grid.addView(gridRow(
            gridButton("全选") { listener?.onEditAction(EditAction.SELECT_ALL) },
            gridButton("⌫") { listener?.onEditAction(EditAction.DELETE) }
        ))
        grid.addView(gridRow(
            gridButton("复制") { listener?.onEditAction(EditAction.COPY) },
            gridButton("⏎") { listener?.onEditAction(EditAction.ENTER) }
        ))
        grid.addView(gridRow(
            gridButton("粘贴") { listener?.onEditAction(EditAction.PASTE) },
            gridButton("剪贴板") { listener?.onClipboardRequested() }
        ))
        mainRow.addView(grid)

        addView(mainRow)
        refreshTheme()
    }

    private fun fireDirection(normal: EditAction, selection: EditAction) {
        listener?.onEditAction(if (selectionMode) selection else normal)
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
            !enabled -> "密码框不显示剪贴板"
            text.isBlank() -> "剪贴板为空"
            else -> "剪贴板：$text"
        }
        clipboardView.isEnabled = enabled && text.isNotBlank()
        refreshTheme()
    }

    fun resetClipboardPreview() {
        clipboardText = ""
        selectionMode = false
        clipboardView.text = "点“剪贴板”查看当前内容"
        clipboardView.isEnabled = false
        refreshTheme()
    }

    fun refreshTheme() {
        isDark = prefs.isDarkKeyboardActive()
        setBackgroundColor(if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#D1D5DB"))
        val bg = if (isDark) Color.parseColor("#48484A") else Color.parseColor("#FFFFFF")
        val text = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#1C1C1E")
        val stroke = if (isDark) Color.parseColor("#8E8E93") else Color.parseColor("#8A94A6")
        val accent = if (isDark) Color.parseColor("#0A84FF") else Color.parseColor("#007AFF")

        circlePad.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setStroke(dp(1), stroke)
            setColor(Color.TRANSPARENT)
        }
        buttons.forEach { btn ->
            when (btn.text.toString()) {
                "∧", "∨", "〈", "〉" -> {
                    btn.background = null
                    btn.setTextColor(text)
                }
                "选择" -> {
                    btn.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setStroke(dp(1), if (selectionMode) accent else stroke)
                        setColor(if (selectionMode) accent else Color.TRANSPARENT)
                    }
                    btn.setTextColor(if (selectionMode) Color.WHITE else text)
                }
                "⇤", "⇥" -> {
                    btn.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setStroke(dp(1), stroke)
                        setColor(bg)
                    }
                    btn.setTextColor(text)
                }
                else -> {
                    btn.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(10).toFloat()
                        setStroke(dp(1), stroke)
                        setColor(bg)
                    }
                    btn.setTextColor(text)
                }
            }
        }
        clipboardView.background = rounded(bg, dp(10))
        clipboardView.setTextColor(text)
    }

    private fun gridRow(left: View, right: View): LinearLayout {
        return LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            addView(left)
            addView(right)
        }
    }

    private fun gridButton(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            contentDescription = label
            textSize = 17f
            gravity = Gravity.CENTER
            val lp = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            lp.setMargins(dp(4), dp(4), dp(4), dp(4))
            layoutParams = lp
            setOnClickListener { onClick() }
            buttons.add(this)
        }
    }

    private fun roundButton(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            contentDescription = label
            textSize = 22f
            gravity = Gravity.CENTER
            val size = dp(52)
            val lp = LayoutParams(size, size)
            lp.setMargins(dp(14), dp(2), dp(14), dp(2))
            layoutParams = lp
            setOnClickListener { onClick() }
            buttons.add(this)
        }
    }

    private fun arrowButton(label: String, layoutGravity: Int, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            contentDescription = label
            textSize = 26f
            gravity = Gravity.CENTER
            val size = dp(64)
            layoutParams = FrameLayout.LayoutParams(size, size, layoutGravity)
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
