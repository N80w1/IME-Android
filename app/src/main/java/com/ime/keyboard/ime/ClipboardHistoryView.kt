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
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.ime.keyboard.prefs.ImePreferences

/**
 * Clipboard history list shown over the keyboard area. Tapping an item inserts it.
 */
class ClipboardHistoryView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    interface Listener {
        fun onHistoryItemSelected(text: String)
        fun onClearHistory()
        fun onCloseHistory()
    }

    var listener: Listener? = null
    private val prefs = ImePreferences(context)
    private val listView: ListView
    private val emptyView: TextView
    private val clearBtn: TextView
    private val closeBtn: TextView
    private var items: List<String> = emptyList()
    private var isDark = prefs.isDarkKeyboardActive()

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): String = items[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val tv = (convertView as? TextView) ?: TextView(context).apply {
                textSize = 15f
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            tv.text = items[position]
            tv.contentDescription = items[position]
            tv.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(if (isDark) Color.parseColor("#3A3A3C") else Color.parseColor("#FFFFFF"))
            }
            tv.setTextColor(if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#1C1C1E"))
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
            text = "剪贴板历史"
            textSize = 14f
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        clearBtn = headerButton("清空") { listener?.onClearHistory() }
        closeBtn = headerButton("返回") { listener?.onCloseHistory() }
        header.addView(title)
        header.addView(clearBtn)
        header.addView(closeBtn)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        emptyView = TextView(context).apply {
            text = "暂无剪贴板历史"
            textSize = 14f
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        addView(emptyView)

        listView = ListView(context).apply {
            divider = null
            dividerHeight = dp(6)
            adapter = this@ClipboardHistoryView.adapter
            setOnItemClickListener { _, _, position, _ ->
                items.getOrNull(position)?.let { listener?.onHistoryItemSelected(it) }
            }
        }
        addView(listView, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        refreshTheme()
    }

    private fun headerButton(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            contentDescription = label
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(6), dp(14), dp(6))
            val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            lp.marginStart = dp(6)
            layoutParams = lp
            setOnClickListener { onClick() }
        }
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

    fun setItems(newItems: List<String>) {
        items = newItems
        adapter.notifyDataSetChanged()
        emptyView.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        listView.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
    }

    fun refreshTheme() {
        isDark = prefs.isDarkKeyboardActive()
        setBackgroundColor(if (isDark) Color.parseColor("#2C2C2E") else Color.parseColor("#D1D5DB"))
        val btnBg = if (isDark) Color.parseColor("#3A3A3C") else Color.parseColor("#FFFFFF")
        val btnText = if (isDark) Color.parseColor("#F5F5F7") else Color.parseColor("#1C1C1E")
        listOf(clearBtn, closeBtn).forEach { btn ->
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(btnBg)
            }
            btn.setTextColor(btnText)
        }
        emptyView.setTextColor(btnText)
        adapter.notifyDataSetChanged()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
