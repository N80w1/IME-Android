package com.ime.keyboard.ui

import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.ime.keyboard.R
import com.ime.keyboard.data.DictionaryDbHelper
import com.ime.keyboard.data.WordEntry
import com.ime.keyboard.databinding.ActivityDictionaryManagerBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DictionaryManagerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDictionaryManagerBinding
    private lateinit var db: DictionaryDbHelper
    private lateinit var adapter: WordAdapter

    private var currentFilter = "USER"
    private var currentQuery = ""
    private var loadJob: Job? = null

    private val exportJsonLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) exportToUri(uri, asJson = true)
        }

    private val exportTxtLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) exportToUri(uri, asJson = false)
        }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importFromUri(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDictionaryManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        db = DictionaryDbHelper.getInstance(this)
        adapter = WordAdapter(
            onEdit = { showWordEditorDialog(it) },
            onDelete = { confirmDelete(it) }
        )

        binding.recyclerWords.layoutManager = LinearLayoutManager(this)
        binding.recyclerWords.adapter = adapter

        binding.btnBack.setOnClickListener { finish() }
        binding.btnAddWord.setOnClickListener { showWordEditorDialog(null) }
        binding.btnImportDict.setOnClickListener {
            importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
        binding.btnExportDict.setOnClickListener { showExportFormatDialog() }
        binding.btnClearLearned.setOnClickListener { confirmClearLearned() }

        setupFilterSegments()
        setupSearchBox()
        reloadWords()
    }

    private fun setupFilterSegments() {
        fun render(selected: String) {
            val map = listOf(
                "USER" to binding.segFilterUser,
                "PACKS" to binding.segFilterPacks,
                "ALL" to binding.segFilterAll
            )
            for ((key, tv) in map) {
                val active = key == selected
                tv.setBackgroundResource(
                    if (active) R.drawable.ios_segment_selected else android.R.color.transparent
                )
                tv.setTextColor(
                    ContextCompat.getColor(
                        this,
                        if (active) R.color.ios_text_primary else R.color.ios_text_secondary
                    )
                )
            }
        }
        render(currentFilter)
        binding.segFilterUser.setOnClickListener { currentFilter = "USER"; render(currentFilter); reloadWords() }
        binding.segFilterPacks.setOnClickListener { currentFilter = "PACKS"; render(currentFilter); reloadWords() }
        binding.segFilterAll.setOnClickListener { currentFilter = "ALL"; render(currentFilter); reloadWords() }
    }

    private fun setupSearchBox() {
        binding.etSearchWord.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                currentQuery = s?.toString().orEmpty()
                reloadWords()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun reloadWords() {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch(Dispatchers.IO) {
            val list = db.listEditableWords(query = currentQuery, sourceFilter = currentFilter, limit = 400)
            withContext(Dispatchers.Main) {
                adapter.submitList(list)
                binding.tvEmptyState.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                binding.tvSummaryCount.text = "当前显示 ${list.size} 条词汇（点击可修改，长按或点右侧删除）"
            }
        }
    }

    private fun confirmClearLearned() {
        AlertDialog.Builder(this)
            .setTitle("清空学习词与联想记录")
            .setMessage("确定清空所有自动学习的中英文个人词汇及 Bigram 词组联想吗？（不影响内置基础词库和内置专题词库）")
            .setPositiveButton("确认清空") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val (words, bigrams) = db.clearAllLearnedData()
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@DictionaryManagerActivity,
                            "已清空 $words 条学习词与 $bigrams 条联想组合",
                            Toast.LENGTH_SHORT
                        ).show()
                        reloadWords()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showWordEditorDialog(existing: WordEntry?) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 32, 56, 16)
        }
        val etWord = EditText(this).apply {
            hint = "中文词汇或组合（1-16字，如：量化共振）"
            setText(existing?.word.orEmpty())
        }
        val etPinyin = EditText(this).apply {
            hint = "拼音（空格分隔，如：liang hua gong zhen）"
            setText(existing?.pinyin.orEmpty())
        }
        val etFreq = EditText(this).apply {
            hint = "权重词频（1-10000，默认 600）"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText((existing?.freq ?: 600).toString())
        }
        container.addView(etWord)
        container.addView(etPinyin)
        container.addView(etFreq)

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "新增本地词汇" else "编辑词汇")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                val word = etWord.text.toString().trim()
                val pinyin = etPinyin.text.toString().trim()
                val freq = etFreq.text.toString().toIntOrNull() ?: 600
                if (word.isEmpty() || pinyin.isEmpty()) {
                    Toast.makeText(this, "词汇和拼音不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                lifecycleScope.launch(Dispatchers.IO) {
                    val saved = if (existing == null) {
                        db.insertManualUserWord(word, pinyin, exactFreq = freq)
                    } else {
                        db.updateWordEntry(existing.id, word, pinyin, freq)
                    }
                    withContext(Dispatchers.Main) {
                        if (saved) {
                            Toast.makeText(this@DictionaryManagerActivity, "已保存", Toast.LENGTH_SHORT).show()
                            reloadWords()
                        } else {
                            Toast.makeText(
                                this@DictionaryManagerActivity,
                                "保存失败：可能存在相同词汇与拼音冲突，或词长超出限制",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDelete(entry: WordEntry) {
        AlertDialog.Builder(this)
            .setTitle("删除词汇")
            .setMessage("确定删除「${entry.word}」（${entry.pinyin}）吗？")
            .setPositiveButton("删除") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val ok = db.deleteWordEntry(entry.id)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@DictionaryManagerActivity,
                            if (ok) "已删除" else "删除失败",
                            Toast.LENGTH_SHORT
                        ).show()
                        reloadWords()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showExportFormatDialog() {
        val options = arrayOf(
            "导出个人词典为 JSON (.json)",
            "导出个人词典为纯文本 (.txt)"
        )
        AlertDialog.Builder(this)
            .setTitle("选择导出格式")
            .setItems(options) { _, which ->
                if (which == 0) {
                    exportJsonLauncher.launch("IME_user_dict.json")
                } else {
                    exportTxtLauncher.launch("IME_user_dict.txt")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun exportToUri(uri: Uri, asJson: Boolean) {
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val export = if (asJson) {
                    db.exportUserDictionaryJson(includeAll = false)
                } else {
                    db.exportUserDictionaryTxt(includeAll = false)
                }
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(export.content.toByteArray(Charsets.UTF_8))
                } ?: error("无法写入目标文件")
                export
            }
            withContext(Dispatchers.Main) {
                if (result.isSuccess) {
                    val exp = result.getOrThrow()
                    val msg = if (exp.truncated) {
                        "已导出 ${exp.exportedCount} 条（共 ${exp.totalCount} 条，已按上限截断）"
                    } else {
                        "词典导出成功，共 ${exp.exportedCount} 条"
                    }
                    Toast.makeText(this@DictionaryManagerActivity, msg, Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(
                        this@DictionaryManagerActivity,
                        "导出失败：${result.exceptionOrNull()?.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun importFromUri(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                contentResolver.openInputStream(uri)?.use { input ->
                    db.importDictionaryStream(input, WordEntry.SOURCE_IMPORTED)
                } ?: error("无法读取文件")
            }
            withContext(Dispatchers.Main) {
                if (result.isSuccess) {
                    val count = result.getOrDefault(0)
                    if (count <= 0) {
                        Toast.makeText(
                            this@DictionaryManagerActivity,
                            "导入失败：未解析出有效词条，请检查文件格式（JSON 或 词条\\t拼音\\t词频）",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        Toast.makeText(
                            this@DictionaryManagerActivity,
                            "成功安全合并导入 $count 条词汇（不覆盖个人高频词）",
                            Toast.LENGTH_SHORT
                        ).show()
                        reloadWords()
                    }
                } else {
                    Toast.makeText(
                        this@DictionaryManagerActivity,
                        "导入失败：${result.exceptionOrNull()?.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private class WordAdapter(
        private val onEdit: (WordEntry) -> Unit,
        private val onDelete: (WordEntry) -> Unit
    ) : RecyclerView.Adapter<WordAdapter.VH>() {

        private val items = mutableListOf<WordEntry>()

        fun submitList(newItems: List<WordEntry>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvWord: TextView = view.findViewById(R.id.tvWordText)
            val tvMeta: TextView = view.findViewById(R.id.tvWordMeta)
            val tvDelete: TextView = view.findViewById(R.id.btnDeleteWord)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_word_entry, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.tvWord.text = item.word
            val sourceLabel = when (item.source) {
                WordEntry.SOURCE_USER -> "个人记录"
                WordEntry.SOURCE_IMPORTED -> "已导入"
                WordEntry.SOURCE_POETRY -> "古诗词"
                WordEntry.SOURCE_INTERNET -> "互联网"
                WordEntry.SOURCE_STOCK -> "股票财经"
                WordEntry.SOURCE_IDIOM -> "成语职场"
                else -> "基础词库"
            }
            holder.tvMeta.text = "${item.pinyin}  ·  $sourceLabel  ·  词频 ${item.freq}"
            holder.itemView.setOnClickListener { onEdit(item) }
            holder.itemView.setOnLongClickListener { onDelete(item); true }
            holder.tvDelete.setOnClickListener { onDelete(item) }
        }

        override fun getItemCount(): Int = items.size
    }
}
