package com.ime.keyboard.ime

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import com.ime.keyboard.data.CandidateItem
import com.ime.keyboard.data.DictionaryDbHelper
import com.ime.keyboard.engine.EnglishSpellEngine
import com.ime.keyboard.engine.FuzzyPinyinEngine
import com.ime.keyboard.engine.PinyinSyllableTable
import com.ime.keyboard.prefs.ImePreferences
import com.ime.keyboard.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Core Android InputMethodService for IME:
 * - Strict privacy isolation: disables key preview popups on password fields,
 *   blocks learning AND filters out personal dictionary sources on password,
 *   incognito (IME_FLAG_NO_PERSONALIZED_LEARNING), email, URI, and no-suggestion fields.
 */
class SmartInputMethodService : InputMethodService(),
    AntiMistouchKeyboardView.KeyListener,
    CandidateBarView.CandidateListener,
    EditPanelView.Listener,
    CandidateGridView.Listener,
    ClipboardHistoryView.Listener {

    private lateinit var prefs: ImePreferences
    private lateinit var db: DictionaryDbHelper
    private lateinit var pinyinEngine: FuzzyPinyinEngine
    private lateinit var englishEngine: EnglishSpellEngine

    private var candidateBar: CandidateBarView? = null
    private var keyboardView: AntiMistouchKeyboardView? = null
    private var editPanel: EditPanelView? = null
    private var editMode: Boolean = false
    private var candidateGrid: CandidateGridView? = null
    private var gridExpanded: Boolean = false
    private var clipboardHistoryView: ClipboardHistoryView? = null
    private val clipboardPrefsName = "ime_clipboard_history"
    private val clipboardItemsKey = "items"
    private var clipboardManager: ClipboardManager? = null
    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener {
        captureClipboard()
    }

    private val composingBuffer = StringBuilder()
    private var currentCandidates: List<CandidateItem> = emptyList()
    private var candidatesForInput: String = ""
    private var candidatesGeneration: Long = -1L
    @Volatile
    private var queryGeneration: Long = 0L

    private var lastCommittedChineseWord: String = ""
    private var lastCommittedChinesePinyin: String = ""
    private var lastNonSymbolMode = AntiMistouchKeyboardView.KeyboardMode.PINYIN

    private var isPasswordField: Boolean = false
    private var hasNoSuggestionsFlag: Boolean = false
    private var suppressSuggestions: Boolean = false
    private var allowPersonalizedLearning: Boolean = true

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var queryJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        prefs = ImePreferences(this)
        db = DictionaryDbHelper.getInstance(this)
        pinyinEngine = FuzzyPinyinEngine(db, prefs)
        englishEngine = EnglishSpellEngine(db, prefs)

        serviceScope.launch(Dispatchers.IO) {
            db.ensureBaseDictionariesLoaded()
        }
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        runCatching { clipboardManager?.addPrimaryClipChangedListener(clipboardListener) }
    }

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val bar = CandidateBarView(this).apply {
            listener = this@SmartInputMethodService
        }
        val kb = AntiMistouchKeyboardView(this).apply {
            listener = this@SmartInputMethodService
        }
        val edit = EditPanelView(this).apply {
            listener = this@SmartInputMethodService
            visibility = View.GONE
        }
        val grid = CandidateGridView(this).apply {
            listener = this@SmartInputMethodService
            visibility = View.GONE
        }
        val history = ClipboardHistoryView(this).apply {
            listener = this@SmartInputMethodService
            visibility = View.GONE
        }
        candidateBar = bar
        keyboardView = kb
        editPanel = edit
        candidateGrid = grid
        clipboardHistoryView = history
        editMode = false
        gridExpanded = false
        root.addView(bar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(kb, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(edit, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(grid, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(history, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        return root
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        queryJob?.cancel()
        queryGeneration++
        composingBuffer.clear()
        clearCandidates()
        resetChineseContext()

        evaluateEditorPrivacyAndType(info)

        exitEditMode()
        candidateBar?.refreshTheme()
        keyboardView?.refreshThemeAndLayout()
        editPanel?.refreshTheme()
        candidateGrid?.refreshTheme()
        // Never magnify/show key preview popups on password fields
        keyboardView?.setForceDisableKeyPreview(isPasswordField)
        candidateBar?.setComposingText("")

        if (info != null) {
            val inputClass = info.inputType and InputType.TYPE_MASK_CLASS
            when {
                inputClass == InputType.TYPE_CLASS_NUMBER || inputClass == InputType.TYPE_CLASS_PHONE -> {
                    keyboardView?.setKeyboardMode(AntiMistouchKeyboardView.KeyboardMode.SYMBOLS)
                }
                isPasswordField || suppressSuggestions -> {
                    keyboardView?.setKeyboardMode(AntiMistouchKeyboardView.KeyboardMode.ENGLISH)
                }
                else -> {
                    keyboardView?.setKeyboardMode(lastNonSymbolMode)
                }
            }
        }

        val enterLabel = when (info?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)) {
            EditorInfo.IME_ACTION_SEARCH -> "搜索"
            EditorInfo.IME_ACTION_SEND -> "发送"
            EditorInfo.IME_ACTION_GO -> "前往"
            EditorInfo.IME_ACTION_NEXT -> "下一项"
            EditorInfo.IME_ACTION_DONE -> "完成"
            else -> "换行"
        }
        keyboardView?.setEnterLabel(enterLabel)
        updateAutoCapitalizeIfNeeded()
    }

    private fun evaluateEditorPrivacyAndType(info: EditorInfo?) {
        if (info == null) {
            isPasswordField = false
            hasNoSuggestionsFlag = false
            suppressSuggestions = false
            allowPersonalizedLearning = true
            return
        }
        val inputType = info.inputType
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION

        isPasswordField = when (inputClass) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }

        val noSuggestionsFlag = (inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0
        hasNoSuggestionsFlag = noSuggestionsFlag
        val sensitiveTextVariation = inputClass == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_URI ||
                variation == InputType.TYPE_TEXT_VARIATION_FILTER
            )
        suppressSuggestions = isPasswordField || noSuggestionsFlag || sensitiveTextVariation

        val incognitoFlag = (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        // Learning stays on for ordinary fields (including email/uri/filter); only password and
        // incognito (IME_FLAG_NO_PERSONALIZED_LEARNING) fields disable it.
        allowPersonalizedLearning = !isPasswordField && !incognitoFlag
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        commitRawBufferIfAny()
        resetChineseContext()
    }

    override fun onDestroy() {
        runCatching { clipboardManager?.removePrimaryClipChangedListener(clipboardListener) }
        serviceScope.cancel()
        super.onDestroy()
    }

    // --- AntiMistouchKeyboardView.KeyListener ---

    override fun onCharInput(ch: String) {
        val kb = keyboardView ?: return
        val ic = currentInputConnection ?: return
        if (ch.isEmpty()) return

        if (isPasswordField || hasNoSuggestionsFlag) {
            ic.commitText(ch, 1)
            return
        }

        when (kb.getKeyboardMode()) {
            AntiMistouchKeyboardView.KeyboardMode.PINYIN -> {
                if (ch.length == 1 && (ch[0] in 'a'..'z' || ch[0] == '\'')) {
                    composingBuffer.append(ch[0])
                    ic.setComposingText(PinyinSyllableTable.formatDisplay(composingBuffer.toString()), 1)
                    refreshCandidatesAsync()
                } else {
                    commitTopOrRaw()
                    ic.commitText(ch, 1)
                    resetChineseContext()
                }
            }

            AntiMistouchKeyboardView.KeyboardMode.ENGLISH -> {
                if (!suppressSuggestions && ch.length == 1 && (ch[0].isLetter() || ch[0] == '\'')) {
                    composingBuffer.append(ch[0])
                    ic.setComposingText(composingBuffer.toString(), 1)
                    refreshCandidatesAsync()
                } else {
                    commitEnglishWordWithAutoCorrect(appendAfter = ch)
                }
            }

            AntiMistouchKeyboardView.KeyboardMode.SYMBOLS -> {
                commitRawBufferIfAny()
                ic.commitText(ch, 1)
                resetChineseContext()
            }
        }
    }

    override fun onBackspace() {
        val ic = currentInputConnection ?: return
        if (composingBuffer.isNotEmpty()) {
            composingBuffer.deleteCharAt(composingBuffer.length - 1)
            if (composingBuffer.isEmpty()) {
                ic.finishComposingText()
                candidateBar?.setComposingText("")
                refreshCandidatesAsync()
            } else {
                val display = if (keyboardView?.getKeyboardMode() == AntiMistouchKeyboardView.KeyboardMode.PINYIN) {
                    PinyinSyllableTable.formatDisplay(composingBuffer.toString())
                } else {
                    composingBuffer.toString()
                }
                ic.setComposingText(display, 1)
                refreshCandidatesAsync()
            }
        } else {
            ic.deleteSurroundingText(1, 0)
            resetChineseContext()
            clearCandidates()
        }
    }

    override fun onSpace() {
        val ic = currentInputConnection ?: return
        val mode = keyboardView?.getKeyboardMode() ?: AntiMistouchKeyboardView.KeyboardMode.PINYIN

        if (composingBuffer.isNotEmpty()) {
            if (mode == AntiMistouchKeyboardView.KeyboardMode.PINYIN) {
                val first = getVerifiedTopCandidate()
                if (first != null) {
                    onCandidateSelected(first)
                } else {
                    commitRawBufferIfAny()
                }
            } else {
                commitEnglishWordWithAutoCorrect(appendAfter = " ")
            }
        } else {
            ic.commitText(" ", 1)
            updateAutoCapitalizeIfNeeded()
        }
    }

    override fun onEnter() {
        val ic = currentInputConnection ?: return
        if (composingBuffer.isNotEmpty()) {
            commitRawBufferIfAny()
            return
        }
        val action = currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
        if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
        resetChineseContext()
    }

    override fun onToggleLanguage() {
        if (isPasswordField) return // Keep ASCII/English locked in password fields
        val kb = keyboardView ?: return
        commitRawBufferIfAny()
        val next = if (kb.getKeyboardMode() == AntiMistouchKeyboardView.KeyboardMode.PINYIN) {
            AntiMistouchKeyboardView.KeyboardMode.ENGLISH
        } else {
            AntiMistouchKeyboardView.KeyboardMode.PINYIN
        }
        lastNonSymbolMode = next
        kb.setKeyboardMode(next)
        candidateBar?.setComposingText("")
        clearCandidates()
        updateAutoCapitalizeIfNeeded()
    }

    override fun onToggleSymbols() {
        val kb = keyboardView ?: return
        commitRawBufferIfAny()
        if (kb.getKeyboardMode() == AntiMistouchKeyboardView.KeyboardMode.SYMBOLS) {
            val restore = if (isPasswordField) AntiMistouchKeyboardView.KeyboardMode.ENGLISH else lastNonSymbolMode
            kb.setKeyboardMode(restore)
        } else {
            lastNonSymbolMode = kb.getKeyboardMode()
            kb.setKeyboardMode(AntiMistouchKeyboardView.KeyboardMode.SYMBOLS)
        }
        candidateBar?.setComposingText("")
        clearCandidates()
    }

    override fun onShiftChanged(shifted: Boolean, capsLock: Boolean) {}

    // --- CandidateBarView.CandidateListener ---

    override fun onCandidateSelected(item: CandidateItem) {
        val ic = currentInputConnection ?: return
        val mode = keyboardView?.getKeyboardMode() ?: AntiMistouchKeyboardView.KeyboardMode.PINYIN

        if (mode == AntiMistouchKeyboardView.KeyboardMode.PINYIN) {
            ic.commitText(item.text, 1)

            val rawBefore = composingBuffer.toString()
            val consumed = when {
                item.isPrediction -> 0
                item.consumedLength in 1..rawBefore.length -> item.consumedLength
                else -> rawBefore.length
            }
            val remaining = if (consumed < rawBefore.length) {
                rawBefore.substring(consumed).trimStart('\'')
            } else {
                ""
            }

            val committedPinyin = item.pinyin.ifBlank {
                PinyinSyllableTable.segment(rawBefore.take(consumed)).joinToString(" ")
            }
            val prevWord = lastCommittedChineseWord
            val prevPinyin = lastCommittedChinesePinyin

            composingBuffer.clear()
            if (remaining.isNotEmpty()) {
                composingBuffer.append(remaining)
                ic.setComposingText(PinyinSyllableTable.formatDisplay(remaining), 1)
            } else {
                candidateBar?.setComposingText("")
            }

            if (allowPersonalizedLearning) {
                lastCommittedChineseWord = item.text
                lastCommittedChinesePinyin = committedPinyin
                serviceScope.launch(Dispatchers.IO) {
                    if (committedPinyin.isNotBlank()) {
                        db.recordUserWord(item.text, committedPinyin, boost = 40)
                    }
                    if (prevWord.isNotBlank()) {
                        db.recordWordCombination(prevWord, prevPinyin, item.text, committedPinyin)
                    }
                }
            } else {
                resetChineseContext()
            }

            if (remaining.isNotEmpty()) {
                refreshCandidatesAsync()
            } else if (allowPersonalizedLearning) {
                refreshCandidatesAsync()
            } else {
                clearCandidates()
            }
        } else {
            ic.commitText(item.text + " ", 1)
            composingBuffer.clear()
            candidateBar?.setComposingText("")
            clearCandidates()
            if (allowPersonalizedLearning) {
                serviceScope.launch(Dispatchers.IO) {
                    englishEngine.recordCommittedWord(item.text)
                }
            }
            updateAutoCapitalizeIfNeeded()
        }
    }

    override fun onOpenSettings() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    override fun onToggleEditMode() {
        if (editMode) {
            exitEditMode()
        } else {
            enterEditMode()
        }
    }

    override fun onCloseEditMode() {
        exitEditMode()
    }

    override fun onToggleCandidateExpand() {
        if (gridExpanded) {
            closeCandidateGrid()
        } else if (currentCandidates.isNotEmpty()) {
            gridExpanded = true
            editMode = false
            editPanel?.visibility = View.GONE
            keyboardView?.visibility = View.GONE
            candidateGrid?.visibility = View.VISIBLE
            candidateGrid?.setCandidates(currentCandidates)
            candidateGrid?.refreshTheme()
        }
    }

    override fun onGridCandidateSelected(item: CandidateItem) {
        onCandidateSelected(item)
    }

    override fun onCloseCandidateGrid() {
        closeCandidateGrid()
    }

    private fun closeCandidateGrid() {
        gridExpanded = false
        candidateGrid?.visibility = View.GONE
        if (!editMode) {
            keyboardView?.visibility = View.VISIBLE
        }
    }

    private fun enterEditMode() {
        prepareForEditAction()
        closeCandidateGrid()
        editMode = true
        keyboardView?.visibility = View.GONE
        editPanel?.visibility = View.VISIBLE
        editPanel?.resetClipboardPreview()
        editPanel?.refreshTheme()
    }

    private fun exitEditMode() {
        editMode = false
        editPanel?.visibility = View.GONE
        clipboardHistoryView?.visibility = View.GONE
        keyboardView?.visibility = View.VISIBLE
    }

    override fun onDismissKeyboard() {
        requestHideSelf(0)
    }

    override fun onEditAction(action: EditPanelView.EditAction) {
        val ic = currentInputConnection ?: return
        runCatching {
            prepareForEditAction()
            when (action) {
                EditPanelView.EditAction.LEFT -> moveCursor(Direction.LEFT, selecting = false)
                EditPanelView.EditAction.RIGHT -> moveCursor(Direction.RIGHT, selecting = false)
                EditPanelView.EditAction.UP -> moveCursor(Direction.UP, selecting = false)
                EditPanelView.EditAction.DOWN -> moveCursor(Direction.DOWN, selecting = false)
                EditPanelView.EditAction.TOP -> moveCursorToDocumentEdge(toStart = true)
                EditPanelView.EditAction.BOTTOM -> moveCursorToDocumentEdge(toStart = false)
                EditPanelView.EditAction.SELECT_ALL -> ic.performContextMenuAction(android.R.id.selectAll)
                EditPanelView.EditAction.COPY -> {
                    ic.performContextMenuAction(android.R.id.copy)
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ captureClipboard() }, 200L)
                }
                EditPanelView.EditAction.PASTE -> {
                    if (!isPasswordField) {
                        ic.performContextMenuAction(android.R.id.paste)
                    }
                }
                EditPanelView.EditAction.SEL_LEFT -> moveCursor(Direction.LEFT, selecting = true)
                EditPanelView.EditAction.SEL_RIGHT -> moveCursor(Direction.RIGHT, selecting = true)
                EditPanelView.EditAction.SEL_UP -> moveCursor(Direction.UP, selecting = true)
                EditPanelView.EditAction.SEL_DOWN -> moveCursor(Direction.DOWN, selecting = true)
                EditPanelView.EditAction.DELETE -> sendCursorKey(KeyEvent.KEYCODE_DEL)
                EditPanelView.EditAction.ENTER -> sendCursorKey(KeyEvent.KEYCODE_ENTER)
            }
            resetChineseContext()
            updateAutoCapitalizeIfNeeded()
        }
    }

    private enum class Direction { LEFT, RIGHT, UP, DOWN }

    private fun moveCursor(direction: Direction, selecting: Boolean) {
        val ic = currentInputConnection ?: return
        val extracted = runCatching {
            ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        }.getOrNull()
        val text = extracted?.text?.toString()
        if (extracted == null || text == null) {
            val keyCode = when (direction) {
                Direction.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
                Direction.RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
                Direction.UP -> KeyEvent.KEYCODE_DPAD_UP
                Direction.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
            }
            sendCursorKey(keyCode, shift = selecting)
            return
        }
        val offset = extracted.startOffset
        val selStart = extracted.selectionStart.coerceIn(0, text.length)
        val selEnd = extracted.selectionEnd.coerceIn(0, text.length)
        val caret = when (direction) {
            Direction.LEFT, Direction.UP -> selStart
            Direction.RIGHT, Direction.DOWN -> selEnd
        }
        val target = when (direction) {
            Direction.LEFT -> (caret - 1).coerceAtLeast(0)
            Direction.RIGHT -> (caret + 1).coerceAtMost(text.length)
            Direction.UP -> {
                val lineStart = text.lastIndexOf('\n', (caret - 1).coerceAtLeast(0)) + 1
                if (lineStart == 0) {
                    0
                } else {
                    val column = caret - lineStart
                    val prevLineEnd = lineStart - 1
                    val prevLineStart = text.lastIndexOf('\n', (prevLineEnd - 1).coerceAtLeast(0)) + 1
                    minOf(prevLineStart + column, prevLineEnd)
                }
            }
            Direction.DOWN -> {
                val lineStart = text.lastIndexOf('\n', (caret - 1).coerceAtLeast(0)) + 1
                val column = caret - lineStart
                val nextNewline = text.indexOf('\n', caret)
                if (nextNewline < 0) {
                    text.length
                } else {
                    val nextLineStart = nextNewline + 1
                    val nextLineEnd = text.indexOf('\n', nextLineStart).let { if (it < 0) text.length else it }
                    minOf(nextLineStart + column, nextLineEnd)
                }
            }
        }
        if (selecting) {
            val anchor = selStart
            ic.setSelection(offset + minOf(anchor, target), offset + maxOf(anchor, target))
        } else {
            ic.setSelection(offset + target, offset + target)
        }
    }

    override fun onClipboardRequested() {
        if (isPasswordField) {
            editPanel?.setClipboardPreview("", enabled = false)
            return
        }
        captureClipboard()
        showClipboardHistory()
    }

    override fun onHistoryItemSelected(text: String) {
        closeClipboardHistory()
        onClipboardInsert(text)
    }

    override fun onClearHistory() {
        saveClipboardHistory(emptyList())
        clipboardHistoryView?.setItems(emptyList())
    }

    override fun onCloseHistory() {
        closeClipboardHistory()
    }

    private fun showClipboardHistory() {
        closeCandidateGrid()
        editPanel?.visibility = View.GONE
        keyboardView?.visibility = View.GONE
        clipboardHistoryView?.visibility = View.VISIBLE
        clipboardHistoryView?.setItems(loadClipboardHistory())
        clipboardHistoryView?.refreshTheme()
    }

    private fun closeClipboardHistory() {
        clipboardHistoryView?.visibility = View.GONE
        if (editMode) {
            editPanel?.visibility = View.VISIBLE
        } else if (!gridExpanded) {
            keyboardView?.visibility = View.VISIBLE
        }
    }

    private fun captureClipboard() {
        if (isPasswordField) return
        val text = runCatching {
            clipboardManager?.primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.coerceToText(this)
                ?.toString()
                .orEmpty()
        }.getOrDefault("")
        val clean = text.trim()
        if (clean.isEmpty()) return
        val capped = clean.take(10000)
        val history = loadClipboardHistory().toMutableList()
        history.remove(capped)
        history.add(0, capped)
        saveClipboardHistory(history.take(30))
    }

    private fun loadClipboardHistory(): List<String> {
        val raw = getSharedPreferences(clipboardPrefsName, Context.MODE_PRIVATE)
            .getString(clipboardItemsKey, null) ?: return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    private fun saveClipboardHistory(items: List<String>) {
        val arr = org.json.JSONArray()
        items.forEach { arr.put(it) }
        getSharedPreferences(clipboardPrefsName, Context.MODE_PRIVATE)
            .edit()
            .putString(clipboardItemsKey, arr.toString())
            .apply()
    }

    override fun onClipboardInsert(text: String) {
        if (isPasswordField || text.isBlank()) return
        val ic = currentInputConnection ?: return
        prepareForEditAction()
        ic.commitText(text, 1)
        resetChineseContext()
        updateAutoCapitalizeIfNeeded()
    }

    private fun prepareForEditAction() {
        if (composingBuffer.isNotEmpty()) {
            commitTopOrRaw()
        }
        clearCandidates()
    }

    private fun sendCursorKey(keyCode: Int, shift: Boolean = false) {
        val ic = currentInputConnection ?: return
        if (shift) {
            val meta = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
            ic.sendKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, keyCode, 0, meta))
            ic.sendKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, keyCode, 0, meta))
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }

    private fun moveCursorToDocumentEdge(toStart: Boolean) {
        val ic = currentInputConnection ?: return
        val moved = if (toStart) {
            ic.setSelection(0, 0)
        } else {
            val beforeLength = ic.getTextBeforeCursor(100000, 0)?.length ?: 0
            val afterLength = ic.getTextAfterCursor(100000, 0)?.length ?: 0
            val end = beforeLength + afterLength
            ic.setSelection(end, end)
        }
        if (!moved) {
            val keyCode = if (toStart) KeyEvent.KEYCODE_MOVE_HOME else KeyEvent.KEYCODE_MOVE_END
            val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            ic.sendKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, keyCode, 0, meta))
            ic.sendKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, keyCode, 0, meta))
            sendCursorKey(keyCode)
        }
    }

    // --- Helpers ---

    private fun refreshCandidatesAsync() {
        if (isPasswordField || hasNoSuggestionsFlag) {
            clearCandidates()
            return
        }
        val snapshot = composingBuffer.toString()
        val mode = keyboardView?.getKeyboardMode() ?: AntiMistouchKeyboardView.KeyboardMode.PINYIN

        if (mode == AntiMistouchKeyboardView.KeyboardMode.PINYIN) {
            candidateBar?.setComposingText(if (snapshot.isEmpty()) "" else PinyinSyllableTable.formatDisplay(snapshot))
        } else {
            candidateBar?.setComposingText(snapshot)
        }

        val gen = ++queryGeneration
        val prevWordSnapshot = if (allowPersonalizedLearning) lastCommittedChineseWord else ""
        val includePersonal = allowPersonalizedLearning

        queryJob?.cancel()
        queryJob = serviceScope.launch {
            val results = runCatching {
                withContext(Dispatchers.IO) {
                when (mode) {
                    AntiMistouchKeyboardView.KeyboardMode.PINYIN ->
                        pinyinEngine.queryCandidates(
                            rawInput = snapshot,
                            prevWord = prevWordSnapshot,
                            allowPredictions = includePersonal,
                            includePersonal = includePersonal
                        )
                    AntiMistouchKeyboardView.KeyboardMode.ENGLISH ->
                        if (suppressSuggestions) emptyList() else englishEngine.suggest(
                            rawInput = snapshot,
                            includePersonal = includePersonal
                        )
                    AntiMistouchKeyboardView.KeyboardMode.SYMBOLS ->
                        emptyList()
                }
                }
            }.getOrDefault(emptyList())
            if (gen == queryGeneration && composingBuffer.toString() == snapshot) {
                currentCandidates = results
                candidatesForInput = snapshot
                candidatesGeneration = gen
                candidateBar?.setCandidates(results)
                if (gridExpanded) {
                    if (results.isEmpty()) {
                        closeCandidateGrid()
                    } else {
                        candidateGrid?.setCandidates(results)
                    }
                }
            }
        }
    }

    private fun getVerifiedTopCandidate(): CandidateItem? {
        val cur = composingBuffer.toString()
        if (cur.isEmpty()) return null
        if (candidatesGeneration == queryGeneration && candidatesForInput == cur) {
            return currentCandidates.firstOrNull()
        }
        return null
    }

    private fun commitEnglishWordWithAutoCorrect(appendAfter: String) {
        val ic = currentInputConnection ?: return
        val raw = composingBuffer.toString()
        if (raw.isEmpty()) {
            ic.commitText(appendAfter, 1)
            return
        }
        val top = getVerifiedTopCandidate()
        val finalWord = if (!suppressSuggestions && prefs.englishAutoCorrect && top != null && top.isCorrection) {
            top.text
        } else {
            raw
        }
        ic.commitText(finalWord + appendAfter, 1)
        composingBuffer.clear()
        candidateBar?.setComposingText("")
        clearCandidates()
        if (allowPersonalizedLearning) {
            serviceScope.launch(Dispatchers.IO) {
                englishEngine.recordCommittedWord(finalWord)
            }
        }
        updateAutoCapitalizeIfNeeded()
    }

    private fun commitTopOrRaw() {
        if (composingBuffer.isEmpty()) return
        val top = getVerifiedTopCandidate()
        if (top != null && keyboardView?.getKeyboardMode() == AntiMistouchKeyboardView.KeyboardMode.PINYIN) {
            onCandidateSelected(top)
            if (composingBuffer.isNotEmpty()) {
                commitRawBufferIfAny()
            }
        } else {
            commitRawBufferIfAny()
        }
    }

    private fun commitRawBufferIfAny() {
        if (composingBuffer.isNotEmpty()) {
            currentInputConnection?.commitText(composingBuffer.toString(), 1)
            composingBuffer.clear()
            candidateBar?.setComposingText("")
            clearCandidates()
        }
    }

    private fun clearCandidates() {
        closeCandidateGrid()
        currentCandidates = emptyList()
        candidatesForInput = ""
        candidatesGeneration = -1L
        candidateBar?.setCandidates(emptyList())
    }

    private fun resetChineseContext() {
        lastCommittedChineseWord = ""
        lastCommittedChinesePinyin = ""
    }

    private fun updateAutoCapitalizeIfNeeded() {
        val kb = keyboardView ?: return
        if (kb.getKeyboardMode() != AntiMistouchKeyboardView.KeyboardMode.ENGLISH) return
        if (isPasswordField || !prefs.englishAutoCapitalize) return
        if (kb.isCapsLock()) return
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(3, 0)?.toString().orEmpty()
        val shouldCap = before.isEmpty() ||
            before.endsWith(". ") ||
            before.endsWith("! ") ||
            before.endsWith("? ") ||
            before.endsWith("\n")
        kb.setShiftState(shouldCap, newCapsLock = false)
    }
}
