package com.ime.keyboard.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale

class DictionaryDbHelper private constructor(private val appContext: Context) :
    SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION) {

    @Volatile
    private var seeded = false
    private val writeLock = Any()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS meta_state (
                meta_key TEXT PRIMARY KEY,
                meta_value TEXT NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS user_words (
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                word TEXT NOT NULL,
                pinyin TEXT NOT NULL,
                pinyin_compact TEXT NOT NULL,
                initials TEXT NOT NULL,
                freq INTEGER NOT NULL DEFAULT 100,
                source TEXT NOT NULL DEFAULT 'user',
                origin_source TEXT NOT NULL DEFAULT 'user',
                origin_freq INTEGER NOT NULL DEFAULT 100,
                updated_at INTEGER NOT NULL DEFAULT 0,
                UNIQUE(word, pinyin_compact)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_words_compact ON user_words(pinyin_compact, freq DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_words_initials ON user_words(initials, freq DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_words_source ON user_words(source)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_words_origin ON user_words(origin_source)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_words_word ON user_words(word, freq DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS user_bigrams (
                prev_word TEXT NOT NULL,
                next_word TEXT NOT NULL,
                freq INTEGER NOT NULL DEFAULT 1,
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (prev_word, next_word)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_bigrams_prev ON user_bigrams(prev_word, freq DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS english_words (
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                word TEXT NOT NULL UNIQUE,
                word_lower TEXT NOT NULL,
                freq INTEGER NOT NULL DEFAULT 100,
                source TEXT NOT NULL DEFAULT 'base',
                origin_source TEXT NOT NULL DEFAULT 'base',
                origin_freq INTEGER NOT NULL DEFAULT 100
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_en_lower ON english_words(word_lower, freq DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS lexicon_packs (
                pack_id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                category TEXT NOT NULL,
                description TEXT NOT NULL,
                word_count INTEGER NOT NULL DEFAULT 0,
                installed INTEGER NOT NULL DEFAULT 0,
                enabled INTEGER NOT NULL DEFAULT 1,
                is_custom INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching {
                db.execSQL("ALTER TABLE lexicon_packs ADD COLUMN is_custom INTEGER NOT NULL DEFAULT 0")
            }
        }
        if (oldVersion < 3) {
            runCatching { db.execSQL("ALTER TABLE user_words ADD COLUMN origin_source TEXT NOT NULL DEFAULT 'user'") }
            runCatching { db.execSQL("ALTER TABLE user_words ADD COLUMN origin_freq INTEGER NOT NULL DEFAULT 100") }
            runCatching { db.execSQL("UPDATE user_words SET origin_source = source, origin_freq = freq") }

            runCatching { db.execSQL("ALTER TABLE english_words ADD COLUMN origin_source TEXT NOT NULL DEFAULT 'base'") }
            runCatching { db.execSQL("ALTER TABLE english_words ADD COLUMN origin_freq INTEGER NOT NULL DEFAULT 100") }
            runCatching { db.execSQL("UPDATE english_words SET origin_source = source, origin_freq = freq") }
        }
        if (oldVersion < 4) {
            // Ensure meta_state exists and purge all legacy custom_* URL packs & orphaned custom rows
            onCreate(db)
            runCatching {
                db.execSQL("DELETE FROM user_words WHERE source LIKE 'custom_%' OR origin_source LIKE 'custom_%'")
                db.execSQL("DELETE FROM user_words WHERE source IN (SELECT pack_id FROM lexicon_packs WHERE is_custom = 1)")
                db.execSQL("DELETE FROM lexicon_packs WHERE is_custom = 1 OR pack_id LIKE 'custom_%'")
                // Force versioned base dictionary merge & origin_source backfill on next load
                db.execSQL("DELETE FROM meta_state WHERE meta_key = 'base_dict_version'")
            }
        }
        if (oldVersion < 5) {
            runCatching {
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_words_word ON user_words(word, freq DESC)")
            }
        }
        onCreate(db)
    }

    private fun getMetaInt(db: SQLiteDatabase, key: String, defaultVal: Int = 0): Int {
        return try {
            db.rawQuery("SELECT meta_value FROM meta_state WHERE meta_key = ?", arrayOf(key)).use { c ->
                if (c.moveToFirst()) c.getString(0).toIntOrNull() ?: defaultVal else defaultVal
            }
        } catch (_: Exception) {
            defaultVal
        }
    }

    private fun setMetaInt(db: SQLiteDatabase, key: String, value: Int) {
        val cv = ContentValues().apply {
            put("meta_key", key)
            put("meta_value", value.toString())
        }
        db.insertWithOnConflict("meta_state", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /**
     * Versioned base dictionary loader:
     * - Merges newly added base words whenever CURRENT_BASE_DICT_VERSION increases
     * - Backfills origin_source='base' & origin_freq on previously promoted base words
     * - Marks seeded=true ONLY after both Chinese & English base seeds succeed
     */
    @Volatile
    private var seedAttempted: Boolean = false

    fun ensureBaseDictionariesLoaded() {
        if (seeded || seedAttempted) return
        synchronized(writeLock) {
            if (seeded || seedAttempted) return
            seedAttempted = true
            val db = writableDatabase
            val storedVersion = getMetaInt(db, META_BASE_DICT_VERSION, 0)
            val zhBaseCount = countRows(db, "user_words", "origin_source = ?", arrayOf(WordEntry.SOURCE_BASE))
            val enBaseCount = countRows(db, "english_words", "origin_source = ?", arrayOf("base"))

            val needZh = storedVersion < CURRENT_BASE_DICT_VERSION || zhBaseCount == 0
            val needEn = storedVersion < CURRENT_BASE_DICT_VERSION || enBaseCount == 0

            val zhOk = if (needZh) seedAndBackfillPinyinAsset(db, "base_pinyin.txt", WordEntry.SOURCE_BASE) else true
            val enOk = if (needEn) seedAndBackfillEnglishAsset(db, "base_english.txt", "base") else true

            if (zhOk && enOk) {
                if (storedVersion < CURRENT_BASE_DICT_VERSION) {
                    setMetaInt(db, META_BASE_DICT_VERSION, CURRENT_BASE_DICT_VERSION)
                }
                seeded = true
            }
        }
    }

    private fun countRows(db: SQLiteDatabase, table: String, where: String?, args: Array<String>?): Int {
        val sql = if (where != null) "SELECT COUNT(*) FROM $table WHERE $where" else "SELECT COUNT(*) FROM $table"
        db.rawQuery(sql, args).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    private fun seedAndBackfillPinyinAsset(db: SQLiteDatabase, assetPath: String, source: String): Boolean {
        var processed = 0
        var committed = false
        try {
            appContext.assets.open(assetPath).use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
                    db.beginTransaction()
                    try {
                        val insertStmt = db.compileStatement(
                            """
                            INSERT OR IGNORE INTO user_words
                            (word, pinyin, pinyin_compact, initials, freq, source, origin_source, origin_freq, updated_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """.trimIndent()
                        )
                        val syncOriginStmt = db.compileStatement(
                            """
                            UPDATE user_words
                            SET origin_source = ?,
                                origin_freq = ?,
                                freq = CASE WHEN source = ? THEN ? ELSE MAX(freq, ?) END
                            WHERE word = ? AND pinyin_compact = ? AND origin_source IN ('user', ?)
                            """.trimIndent()
                        )
                        val now = System.currentTimeMillis()
                        reader.forEachLine { raw ->
                            val line = raw.trim()
                            if (line.isEmpty() || line.startsWith("#")) return@forEachLine
                            val parts = line.split('\t')
                            if (parts.size >= 2) {
                                val word = parts[0].trim()
                                val pinyin = normalizePinyinSpaced(parts[1])
                                val freq = clampFreq(parts.getOrNull(2)?.trim()?.toIntOrNull() ?: 100)
                                if (word.isNotEmpty() && pinyin.isNotEmpty()) {
                                    val compact = pinyin.replace(" ", "")
                                    val initials = extractInitials(pinyin)
                                    insertStmt.clearBindings()
                                    insertStmt.bindString(1, word)
                                    insertStmt.bindString(2, pinyin)
                                    insertStmt.bindString(3, compact)
                                    insertStmt.bindString(4, initials)
                                    insertStmt.bindLong(5, freq.toLong())
                                    insertStmt.bindString(6, source)
                                    insertStmt.bindString(7, source)
                                    insertStmt.bindLong(8, freq.toLong())
                                    insertStmt.bindLong(9, now)
                                    if (insertStmt.executeInsert() == -1L) {
                                        // Backfill legacy origin_source='user' AND refresh origin_freq for existing base rows
                                        syncOriginStmt.clearBindings()
                                        syncOriginStmt.bindString(1, source)
                                        syncOriginStmt.bindLong(2, freq.toLong())
                                        syncOriginStmt.bindString(3, source)
                                        syncOriginStmt.bindLong(4, freq.toLong())
                                        syncOriginStmt.bindLong(5, freq.toLong())
                                        syncOriginStmt.bindString(6, word)
                                        syncOriginStmt.bindString(7, compact)
                                        syncOriginStmt.bindString(8, source)
                                        syncOriginStmt.executeUpdateDelete()
                                    }
                                    processed++
                                }
                            }
                        }
                        if (processed > 0) {
                            db.setTransactionSuccessful()
                            committed = true
                        }
                    } finally {
                        db.endTransaction()
                    }
                }
            }
        } catch (_: Exception) {
            return false
        }
        return committed
    }

    private fun seedAndBackfillEnglishAsset(db: SQLiteDatabase, assetPath: String, source: String): Boolean {
        var processed = 0
        var committed = false
        try {
            appContext.assets.open(assetPath).use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
                    db.beginTransaction()
                    try {
                        val insertStmt = db.compileStatement(
                            """
                            INSERT OR IGNORE INTO english_words
                            (word, word_lower, freq, source, origin_source, origin_freq)
                            VALUES (?, ?, ?, ?, ?, ?)
                            """.trimIndent()
                        )
                        val syncOriginStmt = db.compileStatement(
                            """
                            UPDATE english_words
                            SET origin_source = ?,
                                origin_freq = ?,
                                freq = CASE WHEN source = ? THEN ? ELSE MAX(freq, ?) END
                            WHERE word = ? AND origin_source IN ('user', ?)
                            """.trimIndent()
                        )
                        reader.forEachLine { raw ->
                            val line = raw.trim()
                            if (line.isEmpty() || line.startsWith("#")) return@forEachLine
                            val parts = line.split('\t')
                            val word = parts[0].trim()
                            val freq = clampFreq(parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 100)
                            if (word.isNotEmpty()) {
                                insertStmt.clearBindings()
                                insertStmt.bindString(1, word)
                                insertStmt.bindString(2, word.lowercase(Locale.US))
                                insertStmt.bindLong(3, freq.toLong())
                                insertStmt.bindString(4, source)
                                insertStmt.bindString(5, source)
                                insertStmt.bindLong(6, freq.toLong())
                                if (insertStmt.executeInsert() == -1L) {
                                    syncOriginStmt.clearBindings()
                                    syncOriginStmt.bindString(1, source)
                                    syncOriginStmt.bindLong(2, freq.toLong())
                                    syncOriginStmt.bindString(3, source)
                                    syncOriginStmt.bindLong(4, freq.toLong())
                                    syncOriginStmt.bindLong(5, freq.toLong())
                                    syncOriginStmt.bindString(6, word)
                                    syncOriginStmt.bindString(7, source)
                                    syncOriginStmt.executeUpdateDelete()
                                }
                                processed++
                            }
                        }
                        if (processed > 0) {
                            db.setTransactionSuccessful()
                            committed = true
                        }
                    } finally {
                        db.endTransaction()
                    }
                }
            }
        } catch (_: Exception) {
            return false
        }
        return committed
    }

    fun getEnabledSources(includePersonal: Boolean = true): List<String> {
        val sources = mutableListOf(WordEntry.SOURCE_BASE)
        if (includePersonal) {
            sources.add(WordEntry.SOURCE_USER)
            sources.add(WordEntry.SOURCE_IMPORTED)
        }
        readableDatabase.rawQuery(
            "SELECT pack_id FROM lexicon_packs WHERE installed = 1 AND enabled = 1 AND is_custom = 0",
            null
        ).use { c ->
            while (c.moveToNext()) {
                sources.add(c.getString(0))
            }
        }
        return sources
    }

    /**
     * Consistent privacy semantics:
     * - includePersonal=true: matches current `source`, returns personal `freq`, prioritizes personal words.
     * - includePersonal=false: matches `origin_source` (so promoted base/pack words remain available while
     *   genuinely personal words are hidden), returns `origin_freq`, and sorts strictly by `origin_freq DESC`.
     */
    fun queryPinyinExact(
        compacts: Collection<String>,
        includePersonal: Boolean = true,
        limit: Int = 30
    ): List<WordEntry> {
        ensureBaseDictionariesLoaded()
        if (compacts.isEmpty()) return emptyList()
        val sources = getEnabledSources(includePersonal)
        val compactPlaceholders = compacts.joinToString(",") { "?" }
        val sourcePlaceholders = sources.joinToString(",") { "?" }
        val args = (compacts.toList() + sources + listOf(compacts.first()) + limit.toString()).toTypedArray()

        val sql = if (includePersonal) {
            """
            SELECT _id, word, pinyin, pinyin_compact, initials, freq, source, updated_at
            FROM user_words
            WHERE pinyin_compact IN ($compactPlaceholders)
              AND source IN ($sourcePlaceholders)
            ORDER BY
              CASE WHEN pinyin_compact = ? THEN 0 ELSE 1 END,
              CASE source WHEN 'user' THEN 0 WHEN 'imported' THEN 1 ELSE 2 END,
              freq DESC
            LIMIT ?
            """.trimIndent()
        } else {
            """
            SELECT _id, word, pinyin, pinyin_compact, initials, origin_freq, origin_source, updated_at
            FROM user_words
            WHERE pinyin_compact IN ($compactPlaceholders)
              AND origin_source IN ($sourcePlaceholders)
            ORDER BY
              CASE WHEN pinyin_compact = ? THEN 0 ELSE 1 END,
              origin_freq DESC
            LIMIT ?
            """.trimIndent()
        }

        return readWordEntries(sql, args)
    }

    fun queryPinyinPrefix(
        prefixes: Collection<String>,
        includePersonal: Boolean = true,
        limit: Int = 25
    ): List<WordEntry> {
        ensureBaseDictionariesLoaded()
        if (prefixes.isEmpty()) return emptyList()
        val sources = getEnabledSources(includePersonal)
        val sourcePlaceholders = sources.joinToString(",") { "?" }
        val likeClauses = prefixes.joinToString(" OR ") { "pinyin_compact LIKE ? ESCAPE '\\'" }
        val args = (prefixes.map { "${escapeLike(it)}%" } + sources + limit.toString()).toTypedArray()

        val sql = if (includePersonal) {
            """
            SELECT _id, word, pinyin, pinyin_compact, initials, freq, source, updated_at
            FROM user_words
            WHERE ($likeClauses)
              AND source IN ($sourcePlaceholders)
            ORDER BY
              CASE source WHEN 'user' THEN 0 WHEN 'imported' THEN 1 ELSE 2 END,
              LENGTH(pinyin_compact) ASC,
              freq DESC
            LIMIT ?
            """.trimIndent()
        } else {
            """
            SELECT _id, word, pinyin, pinyin_compact, initials, origin_freq, origin_source, updated_at
            FROM user_words
            WHERE ($likeClauses)
              AND origin_source IN ($sourcePlaceholders)
            ORDER BY LENGTH(pinyin_compact) ASC, origin_freq DESC
            LIMIT ?
            """.trimIndent()
        }

        return readWordEntries(sql, args)
    }

    fun queryByInitials(
        initialsSet: Collection<String>,
        includePersonal: Boolean = true,
        limit: Int = 30
    ): List<WordEntry> {
        ensureBaseDictionariesLoaded()
        if (initialsSet.isEmpty()) return emptyList()
        val sources = getEnabledSources(includePersonal)
        val initPlaceholders = initialsSet.joinToString(",") { "?" }
        val sourcePlaceholders = sources.joinToString(",") { "?" }
        val args = (initialsSet.toList() + sources + limit.toString()).toTypedArray()

        val sql = if (includePersonal) {
            """
            SELECT _id, word, pinyin, pinyin_compact, initials, freq, source, updated_at
            FROM user_words
            WHERE initials IN ($initPlaceholders)
              AND source IN ($sourcePlaceholders)
            ORDER BY
              CASE source WHEN 'user' THEN 0 WHEN 'imported' THEN 1 ELSE 2 END,
              freq DESC
            LIMIT ?
            """.trimIndent()
        } else {
            """
            SELECT _id, word, pinyin, pinyin_compact, initials, origin_freq, origin_source, updated_at
            FROM user_words
            WHERE initials IN ($initPlaceholders)
              AND origin_source IN ($sourcePlaceholders)
            ORDER BY origin_freq DESC
            LIMIT ?
            """.trimIndent()
        }

        return readWordEntries(sql, args)
    }

    fun queryByInitialsPrefix(
        initialPrefixes: Collection<String>,
        includePersonal: Boolean = true,
        limit: Int = 20
    ): List<WordEntry> {
        ensureBaseDictionariesLoaded()
        if (initialPrefixes.isEmpty()) return emptyList()
        val sources = getEnabledSources(includePersonal)
        val sourcePlaceholders = sources.joinToString(",") { "?" }
        val likeClauses = initialPrefixes.joinToString(" OR ") { "initials LIKE ? ESCAPE '\\'" }
        val args = (initialPrefixes.map { "${escapeLike(it)}%" } + sources + limit.toString()).toTypedArray()

        val sql = if (includePersonal) {
            """
            SELECT _id, word, pinyin, pinyin_compact, initials, freq, source, updated_at
            FROM user_words
            WHERE ($likeClauses)
              AND source IN ($sourcePlaceholders)
            ORDER BY
              CASE source WHEN 'user' THEN 0 WHEN 'imported' THEN 1 ELSE 2 END,
              LENGTH(initials) ASC,
              freq DESC
            LIMIT ?
            """.trimIndent()
        } else {
            """
            SELECT _id, word, pinyin, pinyin_compact, initials, origin_freq, origin_source, updated_at
            FROM user_words
            WHERE ($likeClauses)
              AND origin_source IN ($sourcePlaceholders)
            ORDER BY LENGTH(initials) ASC, origin_freq DESC
            LIMIT ?
            """.trimIndent()
        }

        return readWordEntries(sql, args)
    }

    /**
     * Fast indexed mixed-pinyin query: uses idx_words_initials to narrow candidate set,
     * then matches space-separated `pinyin` column against LIKE patterns (e.g. "zhong g%", "z% guo%", "zh% g%").
     */
    fun queryMixedPinyin(
        initialsSet: Collection<String>,
        pinyinPatterns: Collection<String>,
        includePersonal: Boolean = true,
        limit: Int = 50
    ): List<WordEntry> {
        ensureBaseDictionariesLoaded()
        if (initialsSet.isEmpty() || pinyinPatterns.isEmpty()) return emptyList()
        val sources = getEnabledSources(includePersonal)
        val initPlaceholders = initialsSet.joinToString(",") { "?" }
        val sourcePlaceholders = sources.joinToString(",") { "?" }
        val patternClauses = pinyinPatterns.joinToString(" OR ") { "pinyin LIKE ?" }
        val args = (initialsSet.toList() + pinyinPatterns.toList() + sources + limit.toString()).toTypedArray()

        val sql = if (includePersonal) {
            """
            SELECT _id, word, pinyin, pinyin_compact, initials, freq, source, updated_at
            FROM user_words
            WHERE initials IN ($initPlaceholders)
              AND ($patternClauses)
              AND source IN ($sourcePlaceholders)
            ORDER BY
              CASE source WHEN 'user' THEN 0 WHEN 'imported' THEN 1 ELSE 2 END,
              freq DESC
            LIMIT ?
            """.trimIndent()
        } else {
            """
            SELECT _id, word, pinyin, pinyin_compact, initials, origin_freq, origin_source, updated_at
            FROM user_words
            WHERE initials IN ($initPlaceholders)
              AND ($patternClauses)
              AND origin_source IN ($sourcePlaceholders)
            ORDER BY origin_freq DESC
            LIMIT ?
            """.trimIndent()
        }

        return readWordEntries(sql, args)
    }

    private fun readWordEntries(sql: String, args: Array<String>): List<WordEntry> {
        val result = mutableListOf<WordEntry>()
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                result.add(
                    WordEntry(
                        id = c.getLong(0),
                        word = c.getString(1),
                        pinyin = c.getString(2),
                        pinyinCompact = c.getString(3),
                        initials = c.getString(4),
                        freq = c.getInt(5),
                        source = c.getString(6),
                        updatedAt = c.getLong(7)
                    )
                )
            }
        }
        return result
    }

    fun recordUserWord(word: String, pinyinSpaced: String, boost: Int = 50, source: String = WordEntry.SOURCE_USER) {
        val cleanWord = word.trim()
        val cleanPinyin = normalizePinyinSpaced(pinyinSpaced)
        if (cleanWord.isEmpty() || cleanWord.length > MAX_WORD_LENGTH || cleanPinyin.isEmpty()) return
        val compact = cleanPinyin.replace(" ", "")
        val initials = extractInitials(cleanPinyin)
        val now = System.currentTimeMillis()

        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.rawQuery(
                    "SELECT _id, freq, source FROM user_words WHERE word = ? AND pinyin_compact = ?",
                    arrayOf(cleanWord, compact)
                ).use { c ->
                    if (c.moveToFirst()) {
                        val id = c.getLong(0)
                        val curFreq = c.getInt(1)
                        val curSource = c.getString(2)
                        val newSource = if (source == WordEntry.SOURCE_USER) WordEntry.SOURCE_USER else curSource
                        val promotedFreq = if (source == WordEntry.SOURCE_USER) {
                            clampFreq(maxOf(curFreq, 9200) + boost)
                        } else {
                            clampFreq(curFreq + boost)
                        }
                        val cv = ContentValues().apply {
                            put("freq", promotedFreq)
                            put("source", newSource)
                            put("updated_at", now)
                        }
                        db.update("user_words", cv, "_id = ?", arrayOf(id.toString()))
                    } else {
                        val initFreq = clampFreq(9200 + boost)
                        val cv = ContentValues().apply {
                            put("word", cleanWord)
                            put("pinyin", cleanPinyin)
                            put("pinyin_compact", compact)
                            put("initials", initials)
                            put("freq", initFreq)
                            put("source", source)
                            put("origin_source", source)
                            put("origin_freq", initFreq)
                            put("updated_at", now)
                        }
                        db.insert("user_words", null, cv)
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun insertManualUserWord(word: String, pinyinSpaced: String, exactFreq: Int): Boolean {
        val cleanWord = word.trim()
        val cleanPinyin = normalizePinyinSpaced(pinyinSpaced)
        if (cleanWord.isEmpty() || cleanWord.length > MAX_WORD_LENGTH || cleanPinyin.isEmpty()) return false
        val compact = cleanPinyin.replace(" ", "")
        val initials = extractInitials(cleanPinyin)
        val freq = clampFreq(exactFreq)
        val now = System.currentTimeMillis()

        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                var existingId = -1L
                var existingOrigin = ""
                db.rawQuery(
                    "SELECT _id, origin_source FROM user_words WHERE word = ? AND pinyin_compact = ?",
                    arrayOf(cleanWord, compact)
                ).use { c ->
                    if (c.moveToFirst()) {
                        existingId = c.getLong(0)
                        existingOrigin = c.getString(1)
                    }
                }

                val ok = if (existingId >= 0) {
                    val cv = ContentValues().apply {
                        put("pinyin", cleanPinyin)
                        put("initials", initials)
                        put("freq", freq)
                        put("source", WordEntry.SOURCE_USER)
                        if (existingOrigin == WordEntry.SOURCE_USER) {
                            put("origin_freq", freq)
                        }
                        put("updated_at", now)
                    }
                    db.update("user_words", cv, "_id = ?", arrayOf(existingId.toString())) > 0
                } else {
                    val cv = ContentValues().apply {
                        put("word", cleanWord)
                        put("pinyin", cleanPinyin)
                        put("pinyin_compact", compact)
                        put("initials", initials)
                        put("freq", freq)
                        put("source", WordEntry.SOURCE_USER)
                        put("origin_source", WordEntry.SOURCE_USER)
                        put("origin_freq", freq)
                        put("updated_at", now)
                    }
                    db.insert("user_words", null, cv) != -1L
                }
                if (ok) db.setTransactionSuccessful()
                return ok
            } finally {
                db.endTransaction()
            }
        }
    }

    fun recordWordCombination(prevWord: String, prevPinyin: String, nextWord: String, nextPinyin: String) {
        if (prevWord.isBlank() || nextWord.isBlank()) return
        val now = System.currentTimeMillis()

        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                val existingFreq = db.rawQuery(
                    "SELECT freq FROM user_bigrams WHERE prev_word = ? AND next_word = ?",
                    arrayOf(prevWord, nextWord)
                ).use { c -> if (c.moveToFirst()) c.getInt(0) else -1 }

                if (existingFreq >= 0) {
                    val cv = ContentValues().apply {
                        put("freq", existingFreq + 1)
                        put("updated_at", now)
                    }
                    db.update("user_bigrams", cv, "prev_word = ? AND next_word = ?", arrayOf(prevWord, nextWord))
                } else {
                    val cv = ContentValues().apply {
                        put("prev_word", prevWord)
                        put("next_word", nextWord)
                        put("freq", 1)
                        put("updated_at", now)
                    }
                    db.insert("user_bigrams", null, cv)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

        val combined = prevWord + nextWord
        if (combined.length in 2..6 && prevPinyin.isNotBlank() && nextPinyin.isNotBlank()) {
            val combinedPinyin = "${normalizePinyinSpaced(prevPinyin)} ${normalizePinyinSpaced(nextPinyin)}".trim()
            recordUserWord(combined, combinedPinyin, boost = 30, source = WordEntry.SOURCE_USER)
        }
    }

    fun clearAllLearnedData(): Pair<Int, Int> {
        synchronized(writeLock) {
            val db = writableDatabase
            var affectedWords = 0
            var removedBigrams = 0
            db.beginTransaction()
            try {
                db.execSQL(
                    """
                    UPDATE user_words
                    SET source = origin_source, freq = origin_freq
                    WHERE source = 'user' AND origin_source != 'user'
                    """.trimIndent()
                )
                affectedWords += db.delete("user_words", "origin_source = ?", arrayOf(WordEntry.SOURCE_USER))

                db.execSQL(
                    """
                    UPDATE english_words
                    SET source = origin_source, freq = origin_freq
                    WHERE source = 'user' AND origin_source != 'user'
                    """.trimIndent()
                )
                affectedWords += db.delete("english_words", "origin_source = ?", arrayOf("user"))

                removedBigrams = db.delete("user_bigrams", null, null)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            return Pair(affectedWords, removedBigrams)
        }
    }

    fun getNextWordPredictions(prevWord: String, limit: Int = 10): List<CandidateItem> {
        if (prevWord.isBlank()) return emptyList()
        val result = mutableListOf<CandidateItem>()
        readableDatabase.rawQuery(
            """
            SELECT next_word, freq FROM user_bigrams
            WHERE prev_word = ?
            ORDER BY freq DESC, updated_at DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(prevWord, limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                result.add(
                    CandidateItem(
                        text = c.getString(0),
                        score = c.getInt(1).toDouble(),
                        isPrediction = true,
                        source = WordEntry.SOURCE_USER,
                        consumedLength = 0
                    )
                )
            }
        }
        return result
    }

    /**
     * Feelime-style offline Chinese association: queries 100k dictionary for words starting with
     * [prevWord] (using idx_words_word prefix scan) and returns the follow-up suffix candidates.
     */
    fun getOfflineWordAssociations(
        prevWord: String,
        includePersonal: Boolean = true,
        limit: Int = 18
    ): List<CandidateItem> {
        ensureBaseDictionariesLoaded()
        val cleanPrev = prevWord.trim()
        if (cleanPrev.isEmpty() || cleanPrev.length > 4) return emptyList()
        val sources = getEnabledSources(includePersonal)
        val sourcePlaceholders = sources.joinToString(",") { "?" }
        val fetchLimit = (limit * 2).coerceAtLeast(24)
        val args = (listOf("${escapeLike(cleanPrev)}%", cleanPrev) + sources + fetchLimit.toString()).toTypedArray()

        val sql = if (includePersonal) {
            """
            SELECT word, pinyin, freq, source FROM user_words
            WHERE word LIKE ? ESCAPE '\'
              AND LENGTH(word) > LENGTH(?)
              AND source IN ($sourcePlaceholders)
            ORDER BY
              CASE source WHEN 'user' THEN 0 WHEN 'imported' THEN 1 ELSE 2 END,
              LENGTH(word) ASC,
              freq DESC
            LIMIT ?
            """.trimIndent()
        } else {
            """
            SELECT word, pinyin, origin_freq, origin_source FROM user_words
            WHERE word LIKE ? ESCAPE '\'
              AND LENGTH(word) > LENGTH(?)
              AND origin_source IN ($sourcePlaceholders)
            ORDER BY LENGTH(word) ASC, origin_freq DESC
            LIMIT ?
            """.trimIndent()
        }

        val seen = LinkedHashSet<String>()
        val result = mutableListOf<CandidateItem>()
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext() && result.size < limit) {
                val fullWord = c.getString(0)
                if (!fullWord.startsWith(cleanPrev)) continue
                val suffix = fullWord.substring(cleanPrev.length)
                if (suffix.isEmpty() || !seen.add(suffix)) continue
                val fullPinyinParts = c.getString(1).split(" ").filter { it.isNotEmpty() }
                val suffixPinyin = if (fullPinyinParts.size == fullWord.length) {
                    fullPinyinParts.drop(cleanPrev.length).joinToString(" ")
                } else {
                    ""
                }
                val freq = c.getInt(2)
                val src = c.getString(3)
                result.add(
                    CandidateItem(
                        text = suffix,
                        pinyin = suffixPinyin,
                        score = freq.toDouble(),
                        isPrediction = true,
                        source = src,
                        consumedLength = 0
                    )
                )
            }
        }
        if (result.isEmpty() && cleanPrev.length > 1) {
            return getOfflineWordAssociations(cleanPrev.takeLast(1), includePersonal, limit)
        }
        return result
    }

    // --- Dictionary Manager CRUD ---

    fun listEditableWords(query: String = "", sourceFilter: String = "ALL", limit: Int = 300): List<WordEntry> {
        ensureBaseDictionariesLoaded()
        val whereParts = mutableListOf<String>()
        val args = mutableListOf<String>()

        when (sourceFilter) {
            "USER" -> whereParts.add("source IN ('user', 'imported')")
            "PACKS" -> whereParts.add("origin_source NOT IN ('user', 'imported', 'base')")
            "BASE" -> whereParts.add("origin_source = 'base'")
            else -> {}
        }

        val q = query.trim().lowercase(Locale.US)
        if (q.isNotEmpty()) {
            val escaped = "%${escapeLike(q)}%"
            whereParts.add("(word LIKE ? ESCAPE '\\' OR pinyin_compact LIKE ? ESCAPE '\\' OR pinyin LIKE ? ESCAPE '\\')")
            args.add(escaped)
            args.add(escaped)
            args.add(escaped)
        }

        val whereClause = if (whereParts.isEmpty()) "" else "WHERE ${whereParts.joinToString(" AND ")}"
        args.add(limit.toString())

        val sql = """
            SELECT _id, word, pinyin, pinyin_compact, initials, freq, source, updated_at
            FROM user_words
            $whereClause
            ORDER BY
              CASE source WHEN 'user' THEN 0 WHEN 'imported' THEN 1 ELSE 2 END,
              updated_at DESC,
              freq DESC
            LIMIT ?
        """.trimIndent()

        return readWordEntries(sql, args.toTypedArray())
    }

    fun getUserWordCount(): Int {
        return countRows(readableDatabase, "user_words", "source IN ('user', 'imported')", null)
    }

    fun getTotalWordCount(): Int {
        ensureBaseDictionariesLoaded()
        return countRows(readableDatabase, "user_words", null, null)
    }

    fun updateWordEntry(id: Long, newWord: String, newPinyin: String, newFreq: Int): Boolean {
        val cleanWord = newWord.trim()
        val cleanPinyin = normalizePinyinSpaced(newPinyin)
        if (cleanWord.isEmpty() || cleanWord.length > MAX_WORD_LENGTH || cleanPinyin.isEmpty()) return false
        val clamped = clampFreq(newFreq)

        synchronized(writeLock) {
            val db = writableDatabase
            val curOrigin = db.rawQuery("SELECT origin_source FROM user_words WHERE _id = ?", arrayOf(id.toString())).use { c ->
                if (c.moveToFirst()) c.getString(0) else WordEntry.SOURCE_USER
            }
            val cv = ContentValues().apply {
                put("word", cleanWord)
                put("pinyin", cleanPinyin)
                put("pinyin_compact", cleanPinyin.replace(" ", ""))
                put("initials", extractInitials(cleanPinyin))
                put("freq", clamped)
                if (curOrigin == WordEntry.SOURCE_USER || curOrigin == WordEntry.SOURCE_IMPORTED) {
                    put("origin_freq", clamped)
                }
                put("updated_at", System.currentTimeMillis())
            }
            return try {
                db.update("user_words", cv, "_id = ?", arrayOf(id.toString())) > 0
            } catch (_: Exception) {
                false
            }
        }
    }

    fun deleteWordEntry(id: Long): Boolean {
        synchronized(writeLock) {
            return writableDatabase.delete("user_words", "_id = ?", arrayOf(id.toString())) > 0
        }
    }

    // --- Export / Import ---

    fun exportUserDictionaryJson(includeAll: Boolean = false): ExportResult {
        val total = if (includeAll) getTotalWordCount() else getUserWordCount()
        val entries = listEditableWords(
            query = "",
            sourceFilter = if (includeAll) "ALL" else "USER",
            limit = MAX_EXPORT_ENTRIES
        )
        val root = JSONObject()
        root.put("app", "IME")
        root.put("version", 4)
        root.put("exportedAt", System.currentTimeMillis())
        val arr = JSONArray()
        for (e in entries) {
            arr.put(
                JSONObject().apply {
                    put("word", e.word)
                    put("pinyin", e.pinyin)
                    put("freq", e.freq)
                    put("source", e.source)
                }
            )
        }
        root.put("words", arr)
        return ExportResult(
            content = root.toString(2),
            exportedCount = entries.size,
            totalCount = total,
            truncated = total > entries.size
        )
    }

    fun exportUserDictionaryTxt(includeAll: Boolean = false): ExportResult {
        val total = if (includeAll) getTotalWordCount() else getUserWordCount()
        val entries = listEditableWords(
            query = "",
            sourceFilter = if (includeAll) "ALL" else "USER",
            limit = MAX_EXPORT_ENTRIES
        )
        val sb = StringBuilder()
        sb.append("# IME User Dictionary Export (word\\tpinyin\\tfreq)\n")
        for (e in entries) {
            sb.append(e.word).append('\t').append(e.pinyin).append('\t').append(e.freq).append('\n')
        }
        return ExportResult(
            content = sb.toString(),
            exportedCount = entries.size,
            totalCount = total,
            truncated = total > entries.size
        )
    }

    fun importDictionaryStream(
        input: InputStream,
        targetSource: String = WordEntry.SOURCE_IMPORTED,
        maxBytes: Int = MAX_IMPORT_BYTES,
        maxEntries: Int = MAX_IMPORT_ENTRIES
    ): Int {
        val bytes = readBoundedBytes(input, maxBytes)
        val content = bytes.toString(Charsets.UTF_8)
        return importDictionaryContent(content, targetSource, maxEntries)
    }

    fun importDictionaryContent(
        content: String,
        targetSource: String = WordEntry.SOURCE_IMPORTED,
        maxEntries: Int = MAX_IMPORT_ENTRIES
    ): Int {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return 0
        val parsed = ArrayList<Triple<String, String, Int>>()

        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val arr = if (trimmed.startsWith("{")) {
                JSONObject(trimmed).optJSONArray("words") ?: JSONArray()
            } else {
                JSONArray(trimmed)
            }
            val limit = minOf(arr.length(), maxEntries)
            for (i in 0 until limit) {
                val obj = arr.optJSONObject(i) ?: continue
                val word = obj.optString("word").trim()
                val pinyin = normalizePinyinSpaced(obj.optString("pinyin"))
                val freq = clampFreq(obj.optInt("freq", 300))
                if (isValidWordAndPinyin(word, pinyin)) {
                    parsed.add(Triple(word, pinyin, freq))
                }
            }
        } else {
            for (raw in trimmed.lineSequence()) {
                if (parsed.size >= maxEntries) break
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = if (line.contains('\t')) line.split('\t') else line.split(',')
                if (parts.size >= 2) {
                    val word = parts[0].trim()
                    val pinyin = normalizePinyinSpaced(parts[1])
                    val freq = clampFreq(parts.getOrNull(2)?.trim()?.toIntOrNull() ?: 300)
                    if (isValidWordAndPinyin(word, pinyin)) {
                        parsed.add(Triple(word, pinyin, freq))
                    }
                }
            }
        }

        if (parsed.isEmpty()) return 0
        return bulkMergeWords(parsed, targetSource)
    }

    /**
     * Maintains origin_source & origin_freq invariants strictly:
     * - Existing base/pack words keep their immutable origin_source & origin_freq.
     * - User-owned words never get downgraded by pack/import merges.
     */
    fun bulkMergeWords(entries: List<Triple<String, String, Int>>, source: String): Int {
        var count = 0
        val now = System.currentTimeMillis()
        val incomingPriority = sourcePriority(source)

        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                for ((rawWord, rawPinyin, rawFreq) in entries) {
                    val word = rawWord.trim()
                    val norm = normalizePinyinSpaced(rawPinyin)
                    if (!isValidWordAndPinyin(word, norm)) continue
                    val compact = norm.replace(" ", "")
                    val initials = extractInitials(norm)
                    val freq = clampFreq(rawFreq)

                    var existingId = -1L
                    var existingFreq = 0
                    var existingSource = ""
                    var existingOriginSource = ""
                    var existingOriginFreq = 0
                    db.rawQuery(
                        "SELECT _id, freq, source, origin_source, origin_freq FROM user_words WHERE word = ? AND pinyin_compact = ?",
                        arrayOf(word, compact)
                    ).use { c ->
                        if (c.moveToFirst()) {
                            existingId = c.getLong(0)
                            existingFreq = c.getInt(1)
                            existingSource = c.getString(2)
                            existingOriginSource = c.getString(3)
                            existingOriginFreq = c.getInt(4)
                        }
                    }

                    if (existingId >= 0) {
                        val isPersonalIncoming = source == WordEntry.SOURCE_USER || source == WordEntry.SOURCE_IMPORTED
                        val existingPriority = sourcePriority(existingSource)
                        // Only personal promotion ('user'/'imported') may elevate source above existing origin_source;
                        // built-in packs never steal source ownership from 'base' or another pack.
                        val keepSource = if (isPersonalIncoming && incomingPriority > existingPriority) {
                            source
                        } else {
                            existingSource
                        }
                        val keepFreq = maxOf(existingFreq, freq)
                        val cv = ContentValues().apply {
                            put("freq", keepFreq)
                            put("source", keepSource)
                            if (existingOriginSource == source) {
                                put("origin_freq", maxOf(existingOriginFreq, freq))
                            }
                            put("updated_at", now)
                        }
                        db.update("user_words", cv, "_id = ?", arrayOf(existingId.toString()))
                    } else {
                        val cv = ContentValues().apply {
                            put("word", word)
                            put("pinyin", norm)
                            put("pinyin_compact", compact)
                            put("initials", initials)
                            put("freq", freq)
                            put("source", source)
                            put("origin_source", source)
                            put("origin_freq", freq)
                            put("updated_at", now)
                        }
                        db.insert("user_words", null, cv)
                    }
                    count++
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        return count
    }

    // --- Lexicon Packs ---

    fun getPackState(packId: String): Pair<Boolean, Boolean> {
        readableDatabase.rawQuery(
            "SELECT installed, enabled FROM lexicon_packs WHERE pack_id = ?",
            arrayOf(packId)
        ).use { c ->
            return if (c.moveToFirst()) {
                Pair(c.getInt(0) == 1, c.getInt(1) == 1)
            } else {
                Pair(false, true)
            }
        }
    }

    fun getPackWordCount(packId: String): Int {
        return countRows(readableDatabase, "user_words", "origin_source = ?", arrayOf(packId))
    }

    fun savePackMetadata(pack: LexiconPackInfo, wordCount: Int, installed: Boolean, enabled: Boolean) {
        val cv = ContentValues().apply {
            put("pack_id", pack.packId)
            put("name", pack.name)
            put("category", pack.category)
            put("description", pack.description)
            put("word_count", wordCount)
            put("installed", if (installed) 1 else 0)
            put("enabled", if (enabled) 1 else 0)
            put("is_custom", 0)
            put("updated_at", System.currentTimeMillis())
        }
        synchronized(writeLock) {
            writableDatabase.insertWithOnConflict("lexicon_packs", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun setPackEnabled(packId: String, enabled: Boolean) {
        val cv = ContentValues().apply {
            put("enabled", if (enabled) 1 else 0)
            put("updated_at", System.currentTimeMillis())
        }
        synchronized(writeLock) {
            writableDatabase.update("lexicon_packs", cv, "pack_id = ?", arrayOf(packId))
        }
    }

    /**
     * Uninstalls a built-in pack cleanly without losing promoted personal words
     * or leaving dangling origin_source pointers.
     */
    fun uninstallPack(packId: String) {
        if (packId == WordEntry.SOURCE_USER || packId == WordEntry.SOURCE_BASE) return
        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                // 1. Delete un-promoted words owned by this pack
                db.delete("user_words", "origin_source = ? AND source = ?", arrayOf(packId, packId))
                // 2. Re-home promoted words that originated from this pack to pure 'user' words
                db.execSQL(
                    """
                    UPDATE user_words
                    SET origin_source = 'user', origin_freq = freq
                    WHERE origin_source = ? AND source != ?
                    """.trimIndent(),
                    arrayOf(packId, packId)
                )
                val cv = ContentValues().apply {
                    put("installed", 0)
                    put("word_count", 0)
                    put("updated_at", System.currentTimeMillis())
                }
                db.update("lexicon_packs", cv, "pack_id = ?", arrayOf(packId))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    // --- English Dictionary Queries (Consistent Privacy Semantics) ---

    fun queryEnglishPrefix(
        prefixLower: String,
        includePersonal: Boolean = true,
        limit: Int = 15
    ): List<Pair<String, Int>> {
        ensureBaseDictionariesLoaded()
        if (prefixLower.isEmpty()) return emptyList()
        val result = mutableListOf<Pair<String, Int>>()
        val sql = if (includePersonal) {
            """
            SELECT word, freq FROM english_words
            WHERE word_lower LIKE ? ESCAPE '\'
            ORDER BY
              CASE WHEN word_lower = ? THEN 0 ELSE 1 END,
              CASE source WHEN 'user' THEN 0 ELSE 1 END,
              freq DESC
            LIMIT ?
            """.trimIndent()
        } else {
            """
            SELECT word, origin_freq FROM english_words
            WHERE word_lower LIKE ? ESCAPE '\' AND origin_source = 'base'
            ORDER BY
              CASE WHEN word_lower = ? THEN 0 ELSE 1 END,
              origin_freq DESC
            LIMIT ?
            """.trimIndent()
        }
        readableDatabase.rawQuery(
            sql,
            arrayOf("${escapeLike(prefixLower)}%", prefixLower, limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                result.add(Pair(c.getString(0), c.getInt(1)))
            }
        }
        return result
    }

    fun queryEnglishCandidatesForCorrection(
        inputLower: String,
        includePersonal: Boolean = true,
        limit: Int = 250
    ): List<Pair<String, Int>> {
        ensureBaseDictionariesLoaded()
        if (inputLower.isEmpty()) return emptyList()
        val minLen = (inputLower.length - 2).coerceAtLeast(1)
        val maxLen = inputLower.length + 2
        val firstChar = inputLower.first().toString()
        val secondChar = inputLower.getOrNull(1)?.toString() ?: firstChar
        val result = mutableListOf<Pair<String, Int>>()
        val sql = if (includePersonal) {
            """
            SELECT word, freq FROM english_words
            WHERE LENGTH(word_lower) BETWEEN ? AND ?
              AND (SUBSTR(word_lower, 1, 1) = ? OR SUBSTR(word_lower, 1, 1) = ? OR word_lower LIKE ? ESCAPE '\')
            ORDER BY freq DESC
            LIMIT ?
            """.trimIndent()
        } else {
            """
            SELECT word, origin_freq FROM english_words
            WHERE LENGTH(word_lower) BETWEEN ? AND ?
              AND (SUBSTR(word_lower, 1, 1) = ? OR SUBSTR(word_lower, 1, 1) = ? OR word_lower LIKE ? ESCAPE '\')
              AND origin_source = 'base'
            ORDER BY origin_freq DESC
            LIMIT ?
            """.trimIndent()
        }
        readableDatabase.rawQuery(
            sql,
            arrayOf(
                minLen.toString(),
                maxLen.toString(),
                firstChar,
                secondChar,
                "%${escapeLike(secondChar)}%",
                limit.toString()
            )
        ).use { c ->
            while (c.moveToNext()) {
                result.add(Pair(c.getString(0), c.getInt(1)))
            }
        }
        return result
    }

    fun recordEnglishWord(word: String) {
        val clean = word.trim()
        if (clean.length !in 2..32 || !clean.all { it.isLetter() || it == '\'' || it == '-' }) return
        val lower = clean.lowercase(Locale.US)

        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                var existingId = -1L
                var existingFreq = 0
                db.rawQuery(
                    "SELECT _id, freq FROM english_words WHERE word = ?",
                    arrayOf(clean)
                ).use { c ->
                    if (c.moveToFirst()) {
                        existingId = c.getLong(0)
                        existingFreq = c.getInt(1)
                    }
                }
                if (existingId >= 0) {
                    val cv = ContentValues().apply {
                        put("freq", clampFreq(existingFreq + 25))
                        put("source", "user")
                    }
                    db.update("english_words", cv, "_id = ?", arrayOf(existingId.toString()))
                } else {
                    val cv = ContentValues().apply {
                        put("word", clean)
                        put("word_lower", lower)
                        put("freq", 400)
                        put("source", "user")
                        put("origin_source", "user")
                        put("origin_freq", 400)
                    }
                    db.insert("english_words", null, cv)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    companion object {
        private const val DB_NAME = "ime_local_dict.db"
        private const val DB_VERSION = 5
        private const val META_BASE_DICT_VERSION = "base_dict_version"
        private const val CURRENT_BASE_DICT_VERSION = 7

        const val MAX_IMPORT_BYTES = 5 * 1024 * 1024
        const val MAX_IMPORT_ENTRIES = 50_000
        const val MAX_EXPORT_ENTRIES = 50_000
        const val MAX_WORD_LENGTH = 16
        const val MAX_PINYIN_LENGTH = 80
        const val MIN_FREQ = 1
        const val MAX_FREQ = 10_000

        @Volatile
        private var instance: DictionaryDbHelper? = null

        fun getInstance(context: Context): DictionaryDbHelper {
            return instance ?: synchronized(this) {
                instance ?: DictionaryDbHelper(context.applicationContext).also { instance = it }
            }
        }

        fun clampFreq(freq: Int): Int = freq.coerceIn(MIN_FREQ, MAX_FREQ)

        fun escapeLike(input: String): String {
            return input
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_")
        }

        fun sourcePriority(source: String): Int = when (source) {
            WordEntry.SOURCE_USER -> 4
            WordEntry.SOURCE_IMPORTED -> 3
            WordEntry.SOURCE_BASE -> 1
            else -> 2
        }

        fun isValidWordAndPinyin(word: String, pinyinSpaced: String): Boolean {
            return word.isNotEmpty() &&
                word.length <= MAX_WORD_LENGTH &&
                pinyinSpaced.isNotEmpty() &&
                pinyinSpaced.length <= MAX_PINYIN_LENGTH
        }

        fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalArgumentException("词库文件超过大小限制（最大 ${maxBytes / (1024 * 1024)} MB）")
                }
                out.write(buf, 0, read)
            }
            return out.toByteArray()
        }

        fun normalizePinyinSpaced(raw: String): String {
            return raw.trim()
                .lowercase(Locale.US)
                .replace("'", " ")
                .replace(Regex("[^a-z\\s]"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        fun extractInitials(pinyinSpaced: String): String {
            return pinyinSpaced.split(" ")
                .filter { it.isNotEmpty() }
                .joinToString("") { it.first().toString() }
        }
    }
}
