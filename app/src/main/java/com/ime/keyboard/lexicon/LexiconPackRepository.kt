package com.ime.keyboard.lexicon

import android.content.Context
import com.ime.keyboard.data.DictionaryDbHelper
import com.ime.keyboard.data.LexiconPackInfo
import com.ime.keyboard.data.WordEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * 100% offline lexicon pack manager.
 * All Chinese thematic phrase packs (poetry, internet, stock, idiom) are bundled
 * inside APK assets at compile time — zero network access.
 */
class LexiconPackRepository(private val context: Context) {

    private val db = DictionaryDbHelper.getInstance(context)

    fun getCatalog(): List<LexiconPackInfo> {
        return BUILTIN_PACKS.map { base ->
            val (installed, enabled) = db.getPackState(base.packId)
            val count = if (installed) {
                db.getPackWordCount(base.packId)
            } else {
                countAssetWords(base.assetFile)
            }
            base.copy(installed = installed, enabled = enabled, wordCount = count)
        }
    }

    suspend fun installBundledPack(pack: LexiconPackInfo): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val bytes = context.assets.open(pack.assetFile).use { input ->
                DictionaryDbHelper.readBoundedBytes(input, DictionaryDbHelper.MAX_IMPORT_BYTES)
            }
            if (bytes.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("内置词库内容为空"))
            }
            val importedCount = db.importDictionaryContent(
                bytes.toString(Charsets.UTF_8),
                targetSource = pack.packId
            )
            db.savePackMetadata(pack, wordCount = importedCount, installed = true, enabled = true)
            Result.success(importedCount)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun setPackEnabled(packId: String, enabled: Boolean) {
        db.setPackEnabled(packId, enabled)
    }

    fun uninstallPack(packId: String) {
        db.uninstallPack(packId)
    }

    private fun countAssetWords(assetPath: String): Int {
        return try {
            var count = 0
            context.assets.open(assetPath).use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
                    reader.forEachLine { line ->
                        val t = line.trim()
                        if (t.isNotEmpty() && !t.startsWith("#")) count++
                    }
                }
            }
            count
        } catch (_: Exception) {
            0
        }
    }

    companion object {
        val BUILTIN_PACKS = listOf(
            LexiconPackInfo(
                packId = WordEntry.SOURCE_POETRY,
                name = "古诗词精选词库",
                category = "诗词文学",
                description = "编译内置唐诗宋词名句、经典诗眼与高频古风词汇组合，纯离线加载",
                assetFile = "packs/poetry.txt",
                remoteUrl = ""
            ),
            LexiconPackInfo(
                packId = WordEntry.SOURCE_INTERNET,
                name = "互联网与科技热词",
                category = "互联网常用语",
                description = "编译内置 AI 大模型、软件开发、数码产品与社交高频流行语组合",
                assetFile = "packs/internet.txt",
                remoteUrl = ""
            ),
            LexiconPackInfo(
                packId = WordEntry.SOURCE_STOCK,
                name = "股市与金融专业词库",
                category = "股票财经",
                description = "编译内置 A 股/港美股交易术语、量化指标、宏观政策与热门标的简称",
                assetFile = "packs/stock.txt",
                remoteUrl = ""
            ),
            LexiconPackInfo(
                packId = WordEntry.SOURCE_IDIOM,
                name = "常用成语与职场沟通",
                category = "成语办公",
                description = "编译内置高频四字成语与邮件、会议、项目协作常用书面表达组合",
                assetFile = "packs/idiom.txt",
                remoteUrl = ""
            )
        )
    }
}
