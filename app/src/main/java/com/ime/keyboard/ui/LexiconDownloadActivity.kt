package com.ime.keyboard.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.ime.keyboard.R
import com.ime.keyboard.data.LexiconPackInfo
import com.ime.keyboard.databinding.ActivityLexiconDownloadBinding
import com.ime.keyboard.lexicon.LexiconPackRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure offline manager for bundled Chinese thematic lexicon packs
 * (Poetry, Internet Slang, Stock/Finance, Idioms/Workplace).
 */
class LexiconDownloadActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLexiconDownloadBinding
    private lateinit var repo: LexiconPackRepository
    private lateinit var adapter: PackAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLexiconDownloadBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repo = LexiconPackRepository(this)
        adapter = PackAdapter(
            onInstall = { installPack(it) },
            onToggleEnabled = { pack, enabled ->
                lifecycleScope.launch(Dispatchers.IO) {
                    repo.setPackEnabled(pack.packId, enabled)
                    val updated = repo.getCatalog()
                    withContext(Dispatchers.Main) {
                        adapter.submitList(updated)
                    }
                }
            },
            onUninstall = { confirmUninstall(it) }
        )

        binding.recyclerPacks.layoutManager = LinearLayoutManager(this)
        binding.recyclerPacks.adapter = adapter
        binding.btnBack.setOnClickListener { finish() }

        refreshPacks()
    }

    private fun refreshPacks() {
        lifecycleScope.launch(Dispatchers.IO) {
            val catalog = repo.getCatalog()
            withContext(Dispatchers.Main) {
                adapter.submitList(catalog)
            }
        }
    }

    private fun installPack(pack: LexiconPackInfo) {
        lifecycleScope.launch {
            val res = repo.installBundledPack(pack)
            if (res.isSuccess) {
                Toast.makeText(
                    this@LexiconDownloadActivity,
                    "「${pack.name}」已启用，共 ${res.getOrDefault(0)} 条词汇",
                    Toast.LENGTH_SHORT
                ).show()
                refreshPacks()
            } else {
                Toast.makeText(
                    this@LexiconDownloadActivity,
                    "加载失败：${res.exceptionOrNull()?.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun confirmUninstall(pack: LexiconPackInfo) {
        AlertDialog.Builder(this)
            .setTitle("移除词库")
            .setMessage("确定从本地词库移除「${pack.name}」吗？（不影响您个人记录的词汇，后续可随时重新加载）")
            .setPositiveButton("移除") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    repo.uninstallPack(pack.packId)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@LexiconDownloadActivity, "已移除", Toast.LENGTH_SHORT).show()
                        refreshPacks()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private class PackAdapter(
        private val onInstall: (LexiconPackInfo) -> Unit,
        private val onToggleEnabled: (LexiconPackInfo, Boolean) -> Unit,
        private val onUninstall: (LexiconPackInfo) -> Unit
    ) : RecyclerView.Adapter<PackAdapter.VH>() {

        private val items = mutableListOf<LexiconPackInfo>()

        fun submitList(newItems: List<LexiconPackInfo>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvCategory: TextView = view.findViewById(R.id.tvPackCategory)
            val tvName: TextView = view.findViewById(R.id.tvPackName)
            val tvDesc: TextView = view.findViewById(R.id.tvPackDesc)
            val tvCount: TextView = view.findViewById(R.id.tvPackCount)
            val btnInstall: TextView = view.findViewById(R.id.btnPackInstall)
            val btnUninstall: TextView = view.findViewById(R.id.btnPackUninstall)
            val switchEnable: SwitchCompat = view.findViewById(R.id.switchPackEnable)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_lexicon_pack, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.tvCategory.text = item.category
            holder.tvName.text = item.name
            holder.tvDesc.text = item.description
            holder.tvCount.text = if (item.installed) "已加载 · ${item.wordCount} 词" else "已内置 · ${item.wordCount} 词"

            holder.switchEnable.setOnCheckedChangeListener(null)
            if (item.installed) {
                holder.btnInstall.visibility = View.GONE
                holder.switchEnable.visibility = View.VISIBLE
                holder.btnUninstall.visibility = View.VISIBLE
                holder.switchEnable.isChecked = item.enabled
                holder.switchEnable.setOnCheckedChangeListener { _, isChecked ->
                    onToggleEnabled(item, isChecked)
                }
                holder.btnUninstall.setOnClickListener { onUninstall(item) }
            } else {
                holder.btnInstall.visibility = View.VISIBLE
                holder.btnInstall.text = "加载启用"
                holder.switchEnable.visibility = View.GONE
                holder.btnUninstall.visibility = View.GONE
                holder.btnInstall.setOnClickListener { onInstall(item) }
            }
        }

        override fun getItemCount(): Int = items.size
    }
}
