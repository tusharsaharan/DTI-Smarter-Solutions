package app.attune.attunenative.keyboard

import android.content.res.ColorStateList
import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.Button
import android.widget.LinearLayout

object KeyboardRuntime {
  @Volatile var selected: Boolean = false
  @Volatile var learningAllowed: Boolean = false
  @Volatile var learnedTokenCount: Int = 0
  @Volatile var clearRequested: Boolean = false
  @Volatile var wordsTyped: Int = 0
  @Volatile var suggestionsDisplayed: Int = 0
  @Volatile var suggestionsAccepted: Int = 0
  @Volatile var keystrokesSaved: Int = 0
  @Volatile var acceptanceRate: Double = 0.0
  @Volatile var languageEnglish: Int = 0
  @Volatile var languageHinglish: Int = 0
  @Volatile var languageOther: Int = 0
}

class AttuneInputMethodService : InputMethodService() {
  private val learner = HinglishTokenLearner()
  private lateinit var store: EncryptedTokenLearnerStore
  private var learningAllowed = false
  private var currentEditorInfo: EditorInfo? = null
  private val pendingToken = StringBuilder()
  private val pendingPhrase = StringBuilder()
  private lateinit var metricsStore: KeyboardMetricsStore

  override fun onCreate() {
    super.onCreate()
    store = EncryptedTokenLearnerStore(this)
    metricsStore = KeyboardMetricsStore(this)
    KeyboardRuntime.clearRequested = false
    store.load(learner)
    KeyboardRuntime.selected = true
    KeyboardRuntime.learnedTokenCount = learner.snapshot().size
    syncKeyboardRuntimeMetrics()
  }

  override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
    super.onStartInput(attribute, restarting)
    pendingToken.clear()
    pendingPhrase.clear()
    currentEditorInfo = attribute
    learningAllowed = SecureEditorPolicy.allowsLearning(attribute)
    KeyboardRuntime.learningAllowed = learningAllowed
  }

  override fun onFinishInput() {
    super.onFinishInput()
    learnPendingToken()
    pendingPhrase.clear()
    learningAllowed = false
    KeyboardRuntime.learningAllowed = false
  }

  override fun onEvaluateInputViewShown(): Boolean = true

  override fun onCreateInputView(): View = KeyboardLayout(this).also { layout ->
    layout.bind(
      { currentInputConnectionSafely() },
      { beforeCursor, prefix -> learner.contextualSuggestions(beforeCursor, prefix, 3) },
      { currentEditorInfo },
      { count -> if (::metricsStore.isInitialized) metricsStore.recordSuggestionsDisplayed(count) }
    ) { text ->
      if (learningAllowed) {
        if (text.any { it.isWhitespace() }) {
          if (text.trim().isNotEmpty()) {
            metricsStore.recordSuggestionAccepted()
            metricsStore.recordLanguage(text)
          } else {
            metricsStore.recordWordTyped()
            metricsStore.recordLanguage(pendingPhrase.toString())
          }
          learnPendingToken()
        } else {
          pendingToken.append(text)
          pendingPhrase.append(text)
              metricsStore.recordKeyCommit(text)
        }
      }
    }
  }

  override fun onDestroy() {
    learnPendingToken()
    pendingPhrase.clear()
    if (::store.isInitialized) store.save(learner)
    KeyboardRuntime.selected = false
    super.onDestroy()
  }

  private fun currentInputConnectionSafely(): InputConnection? =
    runCatching { currentInputConnection }.getOrNull()

  private fun learnPendingToken() {
    if (KeyboardRuntime.clearRequested) {
      learner.restore(emptyMap())
      pendingToken.clear()
      pendingPhrase.clear()
      store.clear()
      if (::metricsStore.isInitialized) metricsStore.clear()
      KeyboardRuntime.clearRequested = false
      KeyboardRuntime.learnedTokenCount = 0
      syncKeyboardRuntimeMetrics()
      return
    }
    if (!learningAllowed || pendingToken.isEmpty()) return
    val committed = pendingToken.toString()
    learner.learn(committed)
    learner.learnPhrase(pendingPhrase.toString())
    pendingToken.clear()
    store.save(learner)
    KeyboardRuntime.learnedTokenCount = learner.snapshot().size
    syncKeyboardRuntimeMetrics()
  }

  private fun syncKeyboardRuntimeMetrics() {
    if (!::metricsStore.isInitialized) return
    val metrics = metricsStore.read(learner.snapshot().size)
    KeyboardRuntime.wordsTyped = metrics.wordsTyped
    KeyboardRuntime.suggestionsDisplayed = metrics.suggestionsDisplayed
    KeyboardRuntime.suggestionsAccepted = metrics.suggestionsAccepted
    KeyboardRuntime.keystrokesSaved = metrics.keystrokesSaved
    KeyboardRuntime.acceptanceRate = metrics.acceptanceRate
    KeyboardRuntime.languageEnglish = metrics.languageEnglish
    KeyboardRuntime.languageHinglish = metrics.languageHinglish
    KeyboardRuntime.languageOther = metrics.languageOther
  }
}

/** InputConnection can disappear between a key press and an editor lifecycle callback. */
object InputConnectionSafety {
  fun commitText(connection: InputConnection?, text: CharSequence, cursorPosition: Int = 1): Boolean =
    connection?.let { runCatching { it.commitText(text, cursorPosition) }.getOrDefault(false) } ?: false

  fun deleteSurroundingText(connection: InputConnection?, beforeLength: Int, afterLength: Int): Boolean =
    connection?.let { runCatching { it.deleteSurroundingText(beforeLength, afterLength) }.getOrDefault(false) } ?: false

  fun sendEnter(connection: InputConnection?): Boolean {
    if (connection == null) return false
    return runCatching {
      val down = connection.sendKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER))
      val up = connection.sendKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER))
      down && up
    }.getOrDefault(false)
  }
}

private class KeyboardLayout(context: android.content.Context) : LinearLayout(context) {
  private var inputConnectionProvider: (() -> InputConnection?)? = null
  private var suggestionProvider: ((String, String) -> List<LearnedToken>)? = null
  private var onTextCommitted: ((String) -> Unit)? = null
  private var onSuggestionsViewed: ((Int) -> Unit)? = null
  private var editorInfoProvider: (() -> EditorInfo?)? = null
  private lateinit var suggestionRow: LinearLayout
  private var upperCase = false
  private var symbols = false
  private var shiftOnce = false

  init {
    orientation = VERTICAL
    setBackgroundColor(Color.rgb(20, 20, 22))
    setPadding(dp(8), dp(8), dp(8), dp(8))
  }

  fun bind(
    connectionProvider: () -> InputConnection?,
    suggestionProvider: (String, String) -> List<LearnedToken>,
    editorInfoProvider: () -> EditorInfo?,
    onSuggestionsViewed: (Int) -> Unit,
    onTextCommitted: (String) -> Unit
  ) {
    inputConnectionProvider = connectionProvider
    this.suggestionProvider = suggestionProvider
    this.editorInfoProvider = editorInfoProvider
    this.onSuggestionsViewed = onSuggestionsViewed
    this.onTextCommitted = onTextCommitted
    removeAllViews()
    suggestionRow = LinearLayout(context).apply {
      orientation = HORIZONTAL
      gravity = Gravity.CENTER
      layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46))
    }
    addView(suggestionRow)
    refreshSuggestions()
    val rows = if (symbols) {
      listOf("1234567890", "@#\$%&*()_", "-/\\\\:;,.?!")
    } else {
      listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    }
    rows.forEachIndexed { rowIndex, row ->
      val rowLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52))
      }
      row.forEachIndexed { index, letter ->
        val label = if (!symbols && shouldAutoCapitalize()) {
          letter.toString().uppercase()
        } else {
          letter.toString()
        }
        rowLayout.addView(key(label, 1f) {
            val committed = if (!symbols && (upperCase || shiftOnce || shouldAutoCapitalize())) {
              label.uppercase()
            } else {
              letter.toString()
            }
            if (InputConnectionSafety.commitText(inputConnectionProvider?.invoke(), committed)) {
              onTextCommitted?.invoke(committed)
              if (shiftOnce) {
                shiftOnce = false
                upperCase = false
              }
              refreshSuggestions()
              rebuildKeyboard()
          }
        })
      }
      if (!symbols && rowIndex == 2) {
        rowLayout.addView(key("BS", 1.2f, { deleteBeforeCursor(20) }) { deleteBeforeCursor() })
      }
      addView(rowLayout)
    }
    val controls = LinearLayout(context).apply {
      orientation = HORIZONTAL
      gravity = Gravity.CENTER
      layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(58))
    }
    controls.addView(key(if (symbols) "ABC" else "123", 1.4f) {
      symbols = !symbols
      rebuildKeyboard()
    })
    controls.addView(key("SHIFT", 1.4f) {
      if (shiftOnce) {
        upperCase = !upperCase
        shiftOnce = false
      } else if (upperCase) {
        upperCase = false
        shiftOnce = false
      } else {
        upperCase = false
        shiftOnce = true
      }
      rebuildKeyboard()
    })
    controls.addView(key("LEFT", 1.2f) { moveCursor(-1) })
    controls.addView(key("RIGHT", 1.2f) { moveCursor(1) })
    controls.addView(key("SPACE", 3.2f) {
      if (InputConnectionSafety.commitText(inputConnectionProvider?.invoke(), " ")) {
        onTextCommitted?.invoke(" ")
        refreshSuggestions()
      }
    })
    controls.addView(key(editorActionLabel(), 1.8f) { performEditorAction() })
    addView(controls)
  }

  private fun rebuildKeyboard() {
    val provider = inputConnectionProvider
    val suggestions = suggestionProvider
    val editorProvider = editorInfoProvider
    val viewed = onSuggestionsViewed
    val committed = onTextCommitted
    if (provider != null && suggestions != null && editorProvider != null && viewed != null && committed != null) {
      bind(provider, suggestions, editorProvider, viewed, committed)
    }
  }

  private fun shouldAutoCapitalize(): Boolean {
    if (upperCase) return true
    val info = editorInfoProvider?.invoke()
    val inputText = info?.inputType?.and(android.text.InputType.TYPE_MASK_CLASS) ==
      android.text.InputType.TYPE_CLASS_TEXT
    val caps = info?.inputType?.and(android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) != 0 ||
      info?.inputType?.and(android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS) != 0
    if (!inputText || (!caps && info?.inputType?.and(android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS) == 0)) {
      return upperCase
    }
    val before = runCatching {
      inputConnectionProvider?.invoke()?.getTextBeforeCursor(64, 0)?.toString().orEmpty()
    }.getOrDefault("")
    if (info?.inputType?.and(android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS) != 0) return true
    if (before.isBlank()) return true
    return before.trimEnd().let { it.isEmpty() || it.endsWith('.') || it.endsWith('!') || it.endsWith('?') }
  }

  private fun deleteBeforeCursor() {
    deleteBeforeCursor(1)
  }

  private fun deleteBeforeCursor(count: Int) {
    val connection = inputConnectionProvider?.invoke()
    val selected = runCatching { connection?.getSelectedText(0)?.toString().orEmpty() }.getOrDefault("")
    if (selected.isNotEmpty()) {
      InputConnectionSafety.commitText(connection, "", 1)
    } else {
      InputConnectionSafety.deleteSurroundingText(connection, count, 0)
    }
    refreshSuggestions()
  }

  private fun moveCursor(direction: Int) {
    val connection = inputConnectionProvider?.invoke() ?: return
    val before = runCatching { connection.getTextBeforeCursor(100_000, 0)?.toString().orEmpty() }.getOrDefault("")
    val after = runCatching { connection.getTextAfterCursor(100_000, 0)?.toString().orEmpty() }.getOrDefault("")
    val beforeLength = before.length
    val newPosition = (beforeLength + direction).coerceIn(0, beforeLength + after.length)
    runCatching { connection.setSelection(newPosition, newPosition) }
    refreshSuggestions()
  }

  private fun editorActionLabel(): String {
    return when (editorInfoProvider?.invoke()?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)) {
      EditorInfo.IME_ACTION_NEXT -> "NEXT"
      EditorInfo.IME_ACTION_DONE -> "DONE"
      EditorInfo.IME_ACTION_SEARCH -> "SEARCH"
      EditorInfo.IME_ACTION_SEND -> "SEND"
      EditorInfo.IME_ACTION_GO -> "GO"
      else -> "ENTER"
    }
  }

  private fun performEditorAction() {
    val connection = inputConnectionProvider?.invoke() ?: return
    val action = editorInfoProvider?.invoke()?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)
      ?: EditorInfo.IME_ACTION_UNSPECIFIED
    if (action == EditorInfo.IME_ACTION_UNSPECIFIED || action == EditorInfo.IME_ACTION_NONE) {
      runCatching { connection.commitText("\n", 1) }
    } else {
      runCatching { connection.performEditorAction(action) }
    }
  }

  private fun refreshSuggestions() {
    if (!::suggestionRow.isInitialized) return
    suggestionRow.removeAllViews()
    val connection = inputConnectionProvider?.invoke()
    val beforeCursor = runCatching { connection?.getTextBeforeCursor(64, 0)?.toString().orEmpty() }.getOrDefault("")
    val prefix = beforeCursor.takeLastWhile { it.isLetterOrDigit() || it == '\'' }
    val suggestions = suggestionProvider?.invoke(beforeCursor, prefix).orEmpty()
    if (suggestions.isNotEmpty()) onSuggestionsViewed?.invoke(suggestions.size)
    suggestions.forEach { suggestion ->
      suggestionRow.addView(key(suggestion.token, 1f) {
        val current = inputConnectionProvider?.invoke()
        val currentBeforeCursor = runCatching { current?.getTextBeforeCursor(64, 0)?.toString().orEmpty() }.getOrDefault("")
        val currentPrefix = currentBeforeCursor.takeLastWhile { it.isLetterOrDigit() || it == '\'' }
        if (currentPrefix.isNotEmpty()) InputConnectionSafety.deleteSurroundingText(current, currentPrefix.length, 0)
        if (InputConnectionSafety.commitText(current, "${suggestion.token} ")) {
          onTextCommitted?.invoke("${suggestion.token} ")
          refreshSuggestions()
        }
      })
    }
  }

  private fun key(
    label: String,
    weight: Float,
    onLongPress: (() -> Unit)? = null,
    action: () -> Unit
  ): Button = Button(context).apply {
    text = label
    setTextColor(Color.WHITE)
    backgroundTintList = ColorStateList.valueOf(Color.rgb(48, 48, 52))
    setOnClickListener { action() }
    if (onLongPress != null) {
      setOnLongClickListener {
        onLongPress.invoke()
        true
      }
    }
    layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply {
      setMargins(dp(2), dp(2), dp(2), dp(2))
    }
  }

  private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
