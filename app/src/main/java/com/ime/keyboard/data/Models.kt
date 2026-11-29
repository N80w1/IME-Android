package com.ime.keyboard.data

data class WordEntry(
    val id: Long = 0L,
    val word: String,
    val pinyin: String,
    val pinyinCompact: String,
    val initials: String,
    val freq: Int = 100,
    val source: String = SOURCE_USER,
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val SOURCE_USER = "user"
        const val SOURCE_BASE = "base"
        const val SOURCE_IMPORTED = "imported"
        const val SOURCE_POETRY = "poetry"
        const val SOURCE_INTERNET = "internet"
        const val SOURCE_STOCK = "stock"
        const val SOURCE_IDIOM = "idiom"
    }
}

data class CandidateItem(
    val text: String,
    val pinyin: String = "",
    val score: Double = 0.0,
    val isCorrection: Boolean = false,
    val isPrediction: Boolean = false,
    val source: String = "",
    /** Number of raw characters in the composing buffer consumed when selecting this candidate. */
    val consumedLength: Int = 0
)

data class LexiconPackInfo(
    val packId: String,
    val name: String,
    val category: String,
    val description: String,
    val assetFile: String,
    val remoteUrl: String,
    val wordCount: Int = 0,
    val installed: Boolean = false,
    val enabled: Boolean = true,
    val isCustom: Boolean = false
)

data class ExportResult(
    val content: String,
    val exportedCount: Int,
    val totalCount: Int,
    val truncated: Boolean
)
