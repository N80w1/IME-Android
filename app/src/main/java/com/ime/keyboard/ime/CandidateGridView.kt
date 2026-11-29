package com.ime.keyboard.ime

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.TextView
import com.ime.keyboard.data.CandidateItem
import com.ime.keyboard.prefs.ImePreferences

/**
 * Expanded candidate grid shown over the keyboard area, so long candidate
 * lists can be browsed by tapping instead of horizontal scrolling.
 */
class CandidateGridView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    interface Listener {
        fun onGridCandidateSelected(item: CandidateItem)
        fun onCloseCandidateGrid()
    }

    var listener: Listener? = null
    private val prefs = ImePreferences(context)
    private val gridView: GridView
    private val closeBtn: TextView
    private var items: List<CandidateItem> = emptyList()
    private var isDark = prefs.isDarkKeyboardActive()

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): CandidateItem = items[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val item = items[position]
            val tv = (convertView as? TextView) ?: TextView(context).apply {
                textSize = 17f
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(10), dp(6), dp(10))
            }
            tv.text = if (item.isCorrection) "${item.text}*" else item.text
            tv.contentDescription = item.text
            val pillBg = if (isDark) Color.parseColor("#3A3A3C") else Color.parseColor("#FFFFFF")
            val topBg = if (isDark) Color.parseColor("#1E3A5F") else Color.parseColor("#E8F2FF")
            tv.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(if (position == 0) topBg else pillBg)
            }
            tv.setTextColor(
                if (position == 0 || item.isCorrection) {
                    if (isDark) Color.parseColor("#0A84FF") else Color.parseColor("#007AFF")
                } else {
                    if (isDark) Color.parseColor("#FFFFFF") else Color.parseColor("#111111")
                }
            )
            return tv
        }
    }

    init {
        orientation = VERTICAL
        setPadding(dp(8), dp(6), dp(8), dp(8))

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(context).apply {
            text = "候选"
            textSize = 13f
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        closeBtn = TextView(context).apply {
            text = "收起"
            contentDescription = "收起候选"
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener { listener?.onCloseCandidateGrid() }
        }
        header.addView(title)
        header.addView(closeBtn)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        gridView = GridView(context).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(58)
            horizontalSpacing = dp(6)
            verticalSpacing = dp(6)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            adapter = this@CandidateGridView.adapter
            setOnItemClickListener { _, _, position, _ ->
                items.getOrNull(position)?.let { listener?.onGridCandidateSelected(it) }
            }
        }
        addView(gridView, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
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

    fun setCandidates(newItems: List<CandidateItem>) {
        items = newItems
        adapter.notifyDataSetChanged()
        gridView.setSelection(0)
    }

    fun refreshTheme() {
        isDark = prefs.isDarkKeyboardActive()
        setBackgroundColor(if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#D1D5DB"))
        closeBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(8).toFloat()
            setColor(if (isDark) Color.parseColor("#3A3A3C") else Color.parseColor("#FFFFFF"))
        }
        closeBtn.setTextColor(if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#1C1C1E"))
        adapter.notifyDataSetChanged()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
