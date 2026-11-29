package com.ime.keyboard.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.ime.keyboard.prefs.ImePreferences
import kotlin.math.hypot

/**
 * Apple iOS-styled QWERTY & Symbol keyboard with generous configurable key spacing,
 * center-weighted anti-mistouch hit detection, swipe cancellation, debounce filtering,
 * decoupled display label vs. emitted output, forced preview suppression for password fields,
 * zero-allocation drawing loop, and per-key ExploreByTouchHelper accessibility nodes.
 */
class AntiMistouchKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class KeyboardMode { PINYIN, ENGLISH, SYMBOLS }

    interface KeyListener {
        fun onCharInput(ch: String)
        fun onBackspace()
        fun onSpace()
        fun onEnter()
        fun onToggleLanguage()
        fun onToggleSymbols()
        fun onShiftChanged(shifted: Boolean, capsLock: Boolean)
    }

    private data class KeyModel(
        val code: Int,
        val label: String,
        val output: String = label,
        val weight: Float = 1.0f,
        val isSpecial: Boolean = false,
        val isAccent: Boolean = false,
        val rect: RectF = RectF()
    )

    var listener: KeyListener? = null
    private val prefs = ImePreferences(context)

    private var mode: KeyboardMode = KeyboardMode.PINYIN
    private var shifted: Boolean = false
    private var capsLock: Boolean = false
    private var lastShiftTapMs: Long = 0L
    private var enterLabel: String = "换行"
    private var isDark: Boolean = prefs.isDarkKeyboardActive()
    private var forceDisableKeyPreview: Boolean = false

    private val rows = mutableListOf<List<KeyModel>>()
    private val flatKeys = mutableListOf<KeyModel>()
    private var activeKey: KeyModel? = null
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var lastCommitMs: Long = 0L
    private var lastCommittedCode: Int = Int.MIN_VALUE

    // Reusable drawing rects (avoid per-frame allocations in onDraw)
    private val shadowRect = RectF()
    private val popupRect = RectF()

    private val touchHelper = KeyboardAccessibilityHelper(this)

    private val handler = Handler(Looper.getMainLooper())
    private var isRepeatingBackspace = false
    private val backspaceRepeater = object : Runnable {
        override fun run() {
            if (isRepeatingBackspace && activeKey?.code == CODE_BACKSPACE) {
                listener?.onBackspace()
                handler.postDelayed(this, 65L)
            }
        }
    }

    // Paints
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val popupPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val popupBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val popupTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    // iOS Palette
    private var colorTrayBg = Color.parseColor("#D1D5DB")
    private var colorKeyNormal = Color.parseColor("#FFFFFF")
    private var colorKeyPressed = Color.parseColor("#E5E7EB")
    private var colorKeySpecial = Color.parseColor("#ACB3BF")
    private var colorKeySpecialPressed = Color.parseColor("#949CA9")
    private var colorKeyAccent = Color.parseColor("#007AFF")
    private var colorKeyAccentPressed = Color.parseColor("#0062CC")
    private var colorKeyShadow = Color.parseColor("#8C929C")
    private var colorTextPrimary = Color.parseColor("#111111")
    private var colorTextAccent = Color.WHITE
    private var colorPopupBg = Color.WHITE
    private var colorPopupBorder = Color.parseColor("#D1D5DB")

    init {
        isClickable = true
        contentDescription = "IME 全键盘"
        ViewCompat.setAccessibilityDelegate(this, touchHelper)
        refreshThemeAndLayout()
    }

    fun setForceDisableKeyPreview(disable: Boolean) {
        if (forceDisableKeyPreview != disable) {
            forceDisableKeyPreview = disable
            invalidate()
        }
    }

    fun refreshThemeAndLayout() {
        isDark = prefs.isDarkKeyboardActive()
        applyPalette()
        rebuildKeyRows()
        requestLayout()
        invalidate()
    }

    fun setKeyboardMode(newMode: KeyboardMode) {
        mode = newMode
        if (mode != KeyboardMode.ENGLISH) {
            shifted = false
            capsLock = false
        }
        rebuildKeyRows()
        computeKeyRects(width, height)
        invalidate()
    }

    fun getKeyboardMode(): KeyboardMode = mode

    fun isCapsLock(): Boolean = capsLock

    fun setShiftState(newShifted: Boolean, newCapsLock: Boolean = capsLock) {
        shifted = if (newCapsLock) true else newShifted
        capsLock = newCapsLock
        if (mode == KeyboardMode.ENGLISH) {
            rebuildKeyRows()
            computeKeyRects(width, height)
            invalidate()
        }
    }

    fun setEnterLabel(label: String) {
        if (enterLabel != label) {
            enterLabel = label
            rebuildKeyRows()
            computeKeyRects(width, height)
            invalidate()
        }
    }

    private fun applyPalette() {
        if (isDark) {
            colorTrayBg = Color.parseColor("#1C1C1E")
            colorKeyNormal = Color.parseColor("#48484A")
            colorKeyPressed = Color.parseColor("#636366")
            colorKeySpecial = Color.parseColor("#2C2C2E")
            colorKeySpecialPressed = Color.parseColor("#3A3A3C")
            colorKeyAccent = Color.parseColor("#0A84FF")
            colorKeyAccentPressed = Color.parseColor("#0066D6")
            colorKeyShadow = Color.parseColor("#0D0D0F")
            colorTextPrimary = Color.parseColor("#F5F5F7")
            colorTextAccent = Color.WHITE
            colorPopupBg = Color.parseColor("#545458")
            colorPopupBorder = Color.parseColor("#636366")
        } else {
            colorTrayBg = Color.parseColor("#D2D5DB")
            colorKeyNormal = Color.parseColor("#FFFFFF")
            colorKeyPressed = Color.parseColor("#E5E7EB")
            colorKeySpecial = Color.parseColor("#AEB4BE")
            colorKeySpecialPressed = Color.parseColor("#969DA8")
            colorKeyAccent = Color.parseColor("#007AFF")
            colorKeyAccentPressed = Color.parseColor("#0062CC")
            colorKeyShadow = Color.parseColor("#8A8F99")
            colorTextPrimary = Color.parseColor("#111111")
            colorTextAccent = Color.WHITE
            colorPopupBg = Color.parseColor("#FFFFFF")
            colorPopupBorder = Color.parseColor("#C7C7CC")
        }
        bgPaint.color = colorTrayBg
        shadowPaint.color = colorKeyShadow
        popupPaint.color = colorPopupBg
        popupBorderPaint.color = colorPopupBorder
    }

    private fun rebuildKeyRows() {
        rows.clear()
        if (mode == KeyboardMode.SYMBOLS) {
            val row1 = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
                .map { KeyModel(it[0].code, it) }
            val row2 = listOf("，", "。", "？", "！", "：", "；", "、", "（", "）")
                .map { KeyModel(it[0].code, it) }
            val row3 = mutableListOf(
                KeyModel(CODE_CHAR_EXTRA, "@", output = "@", weight = 1.15f, isSpecial = true),
                KeyModel('/'.code, "/"),
                KeyModel('-'.code, "-"),
                KeyModel('_'.code, "_"),
                KeyModel('\"'.code, "\""),
                KeyModel('('.code, "("),
                KeyModel(')'.code, ")"),
                KeyModel('%'.code, "%"),
                KeyModel(CODE_BACKSPACE, "⌫", output = "", weight = 1.45f, isSpecial = true)
            )
            val row4 = listOf(
                KeyModel(CODE_SYMBOLS, "返回", output = "", weight = 1.5f, isSpecial = true),
                KeyModel(CODE_LANG, "中/En", output = "", weight = 1.4f, isSpecial = true),
                KeyModel(CODE_SPACE, "空格", output = " ", weight = 4.2f, isSpecial = false),
                KeyModel('￥'.code, "￥", weight = 1.0f, isSpecial = false),
                KeyModel(CODE_ENTER, enterLabel, output = "\n", weight = 1.9f, isSpecial = true, isAccent = true)
            )
            rows.add(row1)
            rows.add(row2)
            rows.add(row3)
            rows.add(row4)
            rebuildFlatKeys()
            return
        }

        val upper = mode == KeyboardMode.ENGLISH && (shifted || capsLock)
        fun letter(ch: String): KeyModel {
            val label = if (upper) ch.uppercase() else ch.lowercase()
            return KeyModel(label[0].code, label, output = label)
        }

        val row1 = listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p").map(::letter)
        val row2 = listOf("a", "s", "d", "f", "g", "h", "j", "k", "l").map(::letter)
        val shiftLabel = if (capsLock) "⇪" else "⇧"

        val row3 = mutableListOf<KeyModel>()
        if (mode == KeyboardMode.ENGLISH) {
            row3.add(
                KeyModel(
                    CODE_SHIFT,
                    shiftLabel,
                    output = "",
                    weight = 1.45f,
                    isSpecial = true,
                    isAccent = shifted || capsLock
                )
            )
        } else {
            row3.add(
                KeyModel(
                    '\''.code,
                    label = "分词",
                    output = "'",
                    weight = 1.45f,
                    isSpecial = true
                )
            )
        }
        listOf("z", "x", "c", "v", "b", "n", "m").forEach { row3.add(letter(it)) }
        row3.add(KeyModel(CODE_BACKSPACE, "⌫", output = "", weight = 1.45f, isSpecial = true))

        val langLabel = if (mode == KeyboardMode.PINYIN) "中/En" else "En/中"
        val spaceLabel = if (mode == KeyboardMode.PINYIN) "IME · 拼音" else "IME · English"
        val punctLeft = if (mode == KeyboardMode.PINYIN) "，" else ","
        val punctRight = if (mode == KeyboardMode.PINYIN) "。" else "."

        val row4 = listOf(
            KeyModel(CODE_SYMBOLS, "123", output = "", weight = 1.35f, isSpecial = true),
            KeyModel(CODE_LANG, langLabel, output = "", weight = 1.45f, isSpecial = true),
            KeyModel(punctLeft[0].code, punctLeft, output = punctLeft, weight = 0.9f, isSpecial = false),
            KeyModel(CODE_SPACE, spaceLabel, output = " ", weight = 3.5f, isSpecial = false),
            KeyModel(punctRight[0].code, punctRight, output = punctRight, weight = 0.9f, isSpecial = false),
            KeyModel(CODE_ENTER, enterLabel, output = "\n", weight = 1.9f, isSpecial = true, isAccent = true)
        )

        rows.add(row1)
        rows.add(row2)
        rows.add(row3)
        rows.add(row4)
        rebuildFlatKeys()
    }

    private fun rebuildFlatKeys() {
        flatKeys.clear()
        for (row in rows) flatKeys.addAll(row)
        touchHelper.invalidateRoot()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val desiredHeight = dp(prefs.keyboardHeightDp.toFloat()).toInt()
        setMeasuredDimension(w, desiredHeight)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        computeKeyRects(w, h)
    }

    private fun computeKeyRects(viewW: Int, viewH: Int) {
        if (viewW <= 0 || viewH <= 0 || rows.isEmpty()) return

        val hGap = dp(prefs.keyHorizontalGapDp.toFloat())
        val vGap = dp(prefs.keyVerticalGapDp.toFloat())
        val sidePad = dp(6f)
        val topPad = dp(8f)
        val bottomPad = dp(10f)

        val rowCount = rows.size
        val usableH = (viewH - topPad - bottomPad - vGap * (rowCount - 1)).coerceAtLeast(1f)
        val rowH = usableH / rowCount

        for (r in rows.indices) {
            val row = rows[r]
            val top = topPad + r * (rowH + vGap)
            val bottom = top + rowH

            val rowInset = if (r == 1 && row.size == 9) dp(14f) else 0f
            val totalWeight = row.sumOf { it.weight.toDouble() }.toFloat()
            val usableW = (viewW - sidePad * 2 - rowInset * 2 - hGap * (row.size - 1)).coerceAtLeast(1f)

            var curX = sidePad + rowInset
            for (key in row) {
                val kw = usableW * (key.weight / totalWeight)
                key.rect.set(curX, top, curX + kw, bottom)
                curX += kw + hGap
            }
        }
        touchHelper.invalidateRoot()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val cornerRadius = dp(7.5f)
        val shadowOffset = dp(1.2f)

        for (row in rows) {
            for (key in row) {
                val isPressed = (key === activeKey)
                shadowRect.set(
                    key.rect.left,
                    key.rect.top + shadowOffset,
                    key.rect.right,
                    key.rect.bottom + shadowOffset
                )
                canvas.drawRoundRect(shadowRect, cornerRadius, cornerRadius, shadowPaint)

                keyPaint.color = when {
                    key.isAccent && isPressed -> colorKeyAccentPressed
                    key.isAccent -> colorKeyAccent
                    key.isSpecial && isPressed -> colorKeySpecialPressed
                    key.isSpecial -> colorKeySpecial
                    isPressed -> colorKeyPressed
                    else -> colorKeyNormal
                }
                canvas.drawRoundRect(key.rect, cornerRadius, cornerRadius, keyPaint)

                val isShortLabel = key.label.length == 1
                textPaint.textSize = when {
                    key.code == CODE_SPACE -> sp(14f)
                    isShortLabel -> sp(20f)
                    else -> sp(14f)
                }
                textPaint.color = if (key.isAccent) colorTextAccent else colorTextPrimary
                val fm = textPaint.fontMetrics
                val textY = key.rect.centerY() - (fm.ascent + fm.descent) / 2f
                canvas.drawText(key.label, key.rect.centerX(), textY, textPaint)
            }
        }

        // Suppress key preview bubble completely on password/sensitive fields
        val pressed = activeKey
        if (!forceDisableKeyPreview &&
            prefs.keyPreviewPopup &&
            pressed != null &&
            !pressed.isSpecial &&
            pressed.code != CODE_SPACE
        ) {
            drawKeyPreview(canvas, pressed)
        }
    }

    private fun drawKeyPreview(canvas: Canvas, key: KeyModel) {
        val popW = (key.rect.width() * 1.48f).coerceAtLeast(dp(44f))
        val popH = key.rect.height() * 1.18f
        val left = (key.rect.centerX() - popW / 2f).coerceIn(dp(4f), width - popW - dp(4f))
        val bottom = (key.rect.top - dp(4f)).coerceAtLeast(popH + dp(2f))
        val top = bottom - popH
        popupRect.set(left, top, left + popW, bottom)
        val radius = dp(10f)

        canvas.drawRoundRect(popupRect, radius, radius, popupPaint)
        canvas.drawRoundRect(popupRect, radius, radius, popupBorderPaint)

        popupTextPaint.textSize = sp(28f)
        popupTextPaint.color = colorTextPrimary
        val fm = popupTextPaint.fontMetrics
        val textY = popupRect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(key.label, popupRect.centerX(), textY, popupTextPaint)
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        if (touchHelper.dispatchHoverEvent(event)) return true
        return super.dispatchHoverEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (touchHelper.dispatchKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        touchHelper.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                val hit = findKeyAntiMistouch(event.x, event.y)
                activeKey = hit
                if (hit != null) {
                    if (prefs.hapticFeedback) {
                        HapticHelper.vibrateKey(context, prefs.hapticStrength)
                    }
                    if (hit.code == CODE_BACKSPACE) {
                        isRepeatingBackspace = true
                        handler.postDelayed(backspaceRepeater, 380L)
                    }
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val moved = hypot(event.x - downX, event.y - downY)
                if (moved > dp(42f)) {
                    stopBackspaceRepeat()
                    if (activeKey != null) {
                        activeKey = null
                        invalidate()
                    }
                } else {
                    val hovered = findKeyAntiMistouch(event.x, event.y)
                    if (hovered != null && hovered !== activeKey) {
                        stopBackspaceRepeat()
                        activeKey = hovered
                        invalidate()
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                stopBackspaceRepeat()
                val committed = activeKey
                activeKey = null
                invalidate()
                if (committed != null) {
                    dispatchKeyWithDebounce(committed)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                stopBackspaceRepeat()
                activeKey = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun stopBackspaceRepeat() {
        isRepeatingBackspace = false
        handler.removeCallbacks(backspaceRepeater)
    }

    private fun findKeyAntiMistouch(x: Float, y: Float): KeyModel? {
        for (row in rows) {
            for (key in row) {
                if (key.rect.contains(x, y)) return key
            }
        }
        var bestKey: KeyModel? = null
        var bestDist = Float.MAX_VALUE
        val maxGapReach = dp(prefs.keyHorizontalGapDp.toFloat()) * 0.65f + dp(4f)
        for (row in rows) {
            for (key in row) {
                val clampedX = x.coerceIn(key.rect.left, key.rect.right)
                val clampedY = y.coerceIn(key.rect.top, key.rect.bottom)
                val edgeDist = hypot(x - clampedX, y - clampedY)
                if (edgeDist <= maxGapReach) {
                    val centerDist = hypot(x - key.rect.centerX(), y - key.rect.centerY())
                    if (centerDist < bestDist) {
                        bestDist = centerDist
                        bestKey = key
                    }
                }
            }
        }
        return bestKey
    }

    private fun dispatchKeyWithDebounce(key: KeyModel) {
        val now = System.currentTimeMillis()
        val debounce = prefs.debounceMs.toLong()
        if (key.code != CODE_BACKSPACE &&
            key.code == lastCommittedCode &&
            (now - lastCommitMs) < debounce
        ) {
            return
        }
        lastCommitMs = now
        lastCommittedCode = key.code

        when (key.code) {
            CODE_BACKSPACE -> listener?.onBackspace()
            CODE_SPACE -> listener?.onSpace()
            CODE_ENTER -> listener?.onEnter()
            CODE_LANG -> listener?.onToggleLanguage()
            CODE_SYMBOLS -> listener?.onToggleSymbols()
            CODE_SHIFT -> {
                if (now - lastShiftTapMs < 350L && shifted && !capsLock) {
                    capsLock = true
                    shifted = true
                } else if (capsLock) {
                    capsLock = false
                    shifted = false
                } else {
                    shifted = !shifted
                }
                lastShiftTapMs = now
                rebuildKeyRows()
                computeKeyRects(width, height)
                invalidate()
                listener?.onShiftChanged(shifted, capsLock)
            }
            CODE_CHAR_EXTRA -> listener?.onCharInput(key.output)
            else -> {
                listener?.onCharInput(key.output)
                if (mode == KeyboardMode.ENGLISH && shifted && !capsLock) {
                    shifted = false
                    rebuildKeyRows()
                    computeKeyRects(width, height)
                    invalidate()
                }
            }
        }
    }

    private fun accessibleDescriptionForKey(key: KeyModel): String = when (key.code) {
        CODE_BACKSPACE -> "退格删除"
        CODE_SPACE -> "空格"
        CODE_ENTER -> enterLabel
        CODE_LANG -> "中英文切换"
        CODE_SYMBOLS -> if (mode == KeyboardMode.SYMBOLS) "返回字母键盘" else "数字符号"
        CODE_SHIFT -> when {
            capsLock -> "大写锁定已开启"
            shifted -> "大写已开启"
            else -> "切换大写"
        }
        '\''.code -> "拼音分词"
        else -> key.label
    }

    private inner class KeyboardAccessibilityHelper(host: View) : ExploreByTouchHelper(host) {
        private val tempBounds = Rect()

        override fun getVirtualViewAt(x: Float, y: Float): Int {
            for (i in flatKeys.indices) {
                if (flatKeys[i].rect.contains(x, y)) return i
            }
            return INVALID_ID
        }

        override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
            for (i in flatKeys.indices) virtualViewIds.add(i)
        }

        override fun onPopulateNodeForVirtualView(virtualViewId: Int, node: AccessibilityNodeInfoCompat) {
            val key = flatKeys.getOrNull(virtualViewId) ?: return
            node.contentDescription = accessibleDescriptionForKey(key)
            node.text = key.label
            key.rect.roundOut(tempBounds)
            node.setBoundsInParent(tempBounds)
            node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
        }

        override fun onPerformActionForVirtualView(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (action == AccessibilityNodeInfoCompat.ACTION_CLICK) {
                val key = flatKeys.getOrNull(virtualViewId) ?: return false
                dispatchKeyWithDebounce(key)
                return true
            }
            return false
        }
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    companion object {
        private const val CODE_BACKSPACE = -1
        private const val CODE_SPACE = -2
        private const val CODE_ENTER = -3
        private const val CODE_LANG = -4
        private const val CODE_SYMBOLS = -5
        private const val CODE_SHIFT = -6
        private const val CODE_CHAR_EXTRA = -7
    }
}
