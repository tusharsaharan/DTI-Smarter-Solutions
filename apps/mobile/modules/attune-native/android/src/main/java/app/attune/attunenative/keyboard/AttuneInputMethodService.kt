package app.attune.attunenative.keyboard

import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.LinearLayout
import android.widget.HorizontalScrollView

private const val SUGGESTION_LIMIT = 6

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
  private var keyboardLayout: KeyboardLayout? = null
  private var hidingOnBack = false
  private val pendingToken = StringBuilder()
  private var previousToken = ""
  private lateinit var metricsStore: KeyboardMetricsStore
  private val predictionThread = HandlerThread("AttuneHinglish", Process.THREAD_PRIORITY_BACKGROUND)
  private val persistenceThread = HandlerThread("AttuneKeyboardStore", Process.THREAD_PRIORITY_BACKGROUND)
  private lateinit var predictionHandler: Handler
  private lateinit var persistenceHandler: Handler
  private val mainHandler = Handler(Looper.getMainLooper())
  private var predictionRequest = 0L
  private var pendingPrediction: Runnable? = null
  private var pendingSave: Runnable? = null
  private var typedKeystrokes = 0
  private var shownSuggestions = 0
  // Accessed only on predictionThread.
  private var predictor: HinglishPredictor? = null
  private var predictorUnavailable = false

  override fun onCreate() {
    super.onCreate()
    predictionThread.start()
    predictionHandler = Handler(predictionThread.looper)
    persistenceThread.start()
    persistenceHandler = Handler(persistenceThread.looper)
    setBackDisposition(BACK_DISPOSITION_DEFAULT)
    store = EncryptedTokenLearnerStore(this)
    metricsStore = KeyboardMetricsStore(this)
    KeyboardRuntime.clearRequested = false
    store.load(learner)
    KeyboardRuntime.selected = true
    KeyboardRuntime.learnedTokenCount = learner.tokenCount()
    syncKeyboardRuntimeMetrics()
  }

  override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
    super.onStartInput(attribute, restarting)
    resetPrediction()
    pendingToken.clear()
    previousToken = ""
    currentEditorInfo = attribute
    learningAllowed = SecureEditorPolicy.allowsLearning(attribute)
    KeyboardRuntime.learningAllowed = learningAllowed
  }

  override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
    super.onStartInputView(info, restarting)
    keyboardLayout?.updateEditor(resetKeys = !restarting)
  }

  override fun onFinishInput() {
    super.onFinishInput()
    learnPendingToken()
    flushTypingMetrics()
    pendingSave?.let { save ->
      persistenceHandler.removeCallbacks(save)
      persistenceHandler.post(save)
    }
    previousToken = ""
    learningAllowed = false
    currentEditorInfo = null
    resetPrediction()
    KeyboardRuntime.learningAllowed = false
  }

  override fun onFinishInputView(finishingInput: Boolean) {
    resetPrediction()
    clearPendingLearning()
    flushTypingMetrics()
    super.onFinishInputView(finishingInput)
  }

  override fun onUpdateSelection(
    oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
    candidatesStart: Int, candidatesEnd: Int
  ) {
    super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
    if (isInputViewShown && (oldSelStart != newSelStart || oldSelEnd != newSelEnd)) {
      keyboardLayout?.selectionChanged(newSelStart, newSelEnd)
    }
  }

  override fun onEvaluateInputViewShown(): Boolean = true

  override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
    if (keyCode == KeyEvent.KEYCODE_BACK && isInputViewShown) {
      hidingOnBack = true
      return true
    }
    return super.onKeyDown(keyCode, event)
  }

  override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
    if (keyCode == KeyEvent.KEYCODE_BACK && hidingOnBack) {
      hidingOnBack = false
      if (!event.isCanceled) requestHideSelf(0)
      return true
    }
    return super.onKeyUp(keyCode, event)
  }

  override fun onCreateInputView(): View = KeyboardLayout(this, openKeyboardPicker = {
    getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
  }).also { layout ->
    keyboardLayout = layout
    layout.bind(
      { currentInputConnectionSafely() },
      ::requestSuggestions,
      { currentEditorInfo },
      { count -> shownSuggestions += count }
    ) { text ->
      clearPendingLearning()
      if (learningAllowed) {
        if (text.any { it.isWhitespace() }) {
          if (text.trim().isNotEmpty()) {
            val accepted = text.trim()
            pendingToken.clear().append(accepted)
            metricsStore.recordSuggestionAccepted()
            metricsStore.recordLanguage(text)
          } else {
            metricsStore.recordWordTyped()
            metricsStore.recordLanguage("$previousToken $pendingToken")
          }
          learnPendingToken()
          flushTypingMetrics()
        } else {
          if (text.all { it.isLetterOrDigit() || it == '\'' }) {
            pendingToken.append(text)
          } else {
            learnPendingToken()
            if (text in listOf(".", "!", "?")) previousToken = ""
          }
          typedKeystrokes += text.length
        }
      }
    }
  }

  override fun onDestroy() {
    resetPrediction()
    predictionHandler.post {
      runCatching { predictor?.close() }
      predictionThread.quitSafely()
    }
    learnPendingToken()
    previousToken = ""
    flushTypingMetrics()
    pendingSave?.let { save ->
      persistenceHandler.removeCallbacks(save)
      persistenceHandler.post(save)
    }
    persistenceThread.quitSafely()
    KeyboardRuntime.selected = false
    super.onDestroy()
  }

  private fun resetPrediction() {
    predictionRequest++
    keyboardLayout?.clearSuggestions()
    pendingPrediction?.let(predictionHandler::removeCallbacks)
    pendingPrediction = null
    predictionHandler.post { runCatching { predictor?.clearContext() } }
  }

  private fun requestSuggestions(beforeCursor: String, prefix: String, show: (List<String>) -> Unit) {
    val request = ++predictionRequest
    pendingPrediction?.let(predictionHandler::removeCallbacks)
    val task = Runnable {
      val context = HinglishContext.from(beforeCursor, prefix)
      val predictions = if (predictorUnavailable) emptyList() else runCatching {
        val engine = predictor ?: HinglishPredictor.open(this).also { predictor = it }
        engine.suggestions(context, SUGGESTION_LIMIT)
      }.getOrElse {
        predictorUnavailable = true
        android.util.Log.w("AttuneHinglish", "Offline prediction runtime unavailable")
        emptyList()
      }
      val personal = when {
        prefix.isNotEmpty() -> learner.suggestions(prefix, SUGGESTION_LIMIT)
        context.words.isNotEmpty() -> learner.contextualSuggestions(context.words.joinToString(" "), "", SUGGESTION_LIMIT)
        else -> emptyList()
      }.map { it.token }
      val results = (predictions + personal).distinct().take(SUGGESTION_LIMIT)
      mainHandler.post {
        if (request == predictionRequest && SecureEditorPolicy.allowsLearning(currentEditorInfo)) show(results)
      }
    }
    pendingPrediction = task
    predictionHandler.post(task)
  }

  private fun currentInputConnectionSafely(): InputConnection? =
    runCatching { currentInputConnection }.getOrNull()

  private fun clearPendingLearning() {
    if (KeyboardRuntime.clearRequested) {
      pendingSave?.let(persistenceHandler::removeCallbacks)
      pendingSave = null
      learner.restore(emptyMap())
      pendingToken.clear()
      previousToken = ""
      typedKeystrokes = 0
      shownSuggestions = 0
      KeyboardRuntime.clearRequested = false
      KeyboardRuntime.learnedTokenCount = 0
      syncKeyboardRuntimeMetrics()
    }
  }

  private fun learnPendingToken() {
    val revision = store.currentRevision()
    clearPendingLearning()
    if (!learningAllowed || pendingToken.isEmpty()) return
    val committed = pendingToken.toString()
    learner.learn(committed)
    if (previousToken.isNotEmpty()) learner.learnPhrase("$previousToken $committed")
    previousToken = committed
    pendingToken.clear()
    pendingSave?.let(persistenceHandler::removeCallbacks)
    val save = Runnable { store.save(learner, revision) }
    pendingSave = save
    persistenceHandler.postDelayed(save, 350L)
    KeyboardRuntime.learnedTokenCount = learner.tokenCount()
  }

  private fun flushTypingMetrics() {
    if (!::metricsStore.isInitialized) return
    metricsStore.recordTyping(typedKeystrokes, shownSuggestions)
    typedKeystrokes = 0
    shownSuggestions = 0
    syncKeyboardRuntimeMetrics()
  }

  private fun syncKeyboardRuntimeMetrics() {
    if (!::metricsStore.isInitialized) return
    val metrics = metricsStore.read(learner.tokenCount())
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

private class KeyboardLayout(
  context: android.content.Context,
  private val openKeyboardPicker: () -> Unit
) : LinearLayout(context) {
  private var inputConnectionProvider: (() -> InputConnection?)? = null
  private var suggestionProvider: ((String, String, (List<String>) -> Unit) -> Unit)? = null
  private var onTextCommitted: ((String) -> Unit)? = null
  private var onSuggestionsViewed: ((Int) -> Unit)? = null
  private var editorInfoProvider: (() -> EditorInfo?)? = null
  private lateinit var suggestionStrip: HorizontalScrollView
  private val suggestionButtons = mutableListOf<TextView>()
  private var suggestionAction: ((String) -> Unit)? = null
  private var renderedSuggestions = emptyList<String>()
  private var suggestionRevision = 0L
  private val suggestionRefresh = Runnable { readEditorForSuggestions() }
  private var selectionCollapsed = true
  private var capsContext = ""
  private var lastRenderedCaps: Boolean? = null
  private var lastRenderedLock: Boolean? = null
  private var upperCase = false
  private var symbols = false
  private var shiftOnce: Boolean? = null
  private val letterKeys = mutableListOf<Pair<TextView, Char>>()
  private var shiftKey: TextView? = null
  private val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
  private val palette = if (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) {
    KeyboardPalette(0xFF202124, 0xFF3C4043, 0xFF484C50, 0xFF9FCBB7, 0xFFF1F3F4, 0xFF142B23, 0x32FFFFFF)
  } else {
    KeyboardPalette(0xFFE3E8E6, 0xFFFFFFFF, 0xFFCFDAD5, 0xFF28614F, 0xFF182622, 0xFFFFFFFF, 0x24000000)
  }

  init {
    orientation = VERTICAL
    setBackgroundColor(palette.panel.toInt())
    setPadding(dp(3), dp(3), dp(3), dp(12))
    setOnApplyWindowInsetsListener { _, insets ->
      val navigationBottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        insets.getInsets(WindowInsets.Type.navigationBars()).bottom
      } else 0
      setPadding(dp(3), dp(3), dp(3), maxOf(dp(12), navigationBottom))
      insets
    }
  }

  fun bind(
    connectionProvider: () -> InputConnection?,
    suggestionProvider: (String, String, (List<String>) -> Unit) -> Unit,
    editorInfoProvider: () -> EditorInfo?,
    onSuggestionsViewed: (Int) -> Unit,
    onTextCommitted: (String) -> Unit
  ) {
    inputConnectionProvider = connectionProvider
    this.suggestionProvider = suggestionProvider
    this.editorInfoProvider = editorInfoProvider
    this.onSuggestionsViewed = onSuggestionsViewed
    this.onTextCommitted = onTextCommitted
    val suggestionRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    repeat(SUGGESTION_LIMIT) { position ->
      val button = key("", 1f, role = KeyRole.SUGGESTION) {
        renderedSuggestions.getOrNull(position)?.let { suggestionAction?.invoke(it) }
      }
      button.visibility = View.GONE
      suggestionButtons.add(button)
      suggestionRow.addView(button)
    }
    suggestionStrip = HorizontalScrollView(context).apply {
      isHorizontalScrollBarEnabled = false
      overScrollMode = OVER_SCROLL_NEVER
      layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(if (landscape) 34 else 46))
      addView(suggestionRow, android.widget.FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
      ))
    }
    sizeSuggestionButtons(resources.displayMetrics.widthPixels)
    updateEditor(resetKeys = true)
  }

  fun updateEditor(resetKeys: Boolean) {
    if (resetKeys) {
      upperCase = false
      shiftOnce = null
      symbols = false
      capsContext = ""
    }
    val info = editorInfoProvider?.invoke()
    selectionCollapsed = info == null || info.initialSelStart == info.initialSelEnd
    rebuildKeyboard()
    refreshSuggestions()
  }

  fun selectionChanged(start: Int, end: Int) {
    selectionCollapsed = start == end
    refreshSuggestions()
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    super.onSizeChanged(w, h, oldw, oldh)
    if (w != oldw) sizeSuggestionButtons(w)
  }

  private fun sizeSuggestionButtons(width: Int) {
    if (width <= 0) return
    val chipWidth = maxOf(dp(70), (width - paddingLeft - paddingRight) / 3 - dp(2) * 2)
    suggestionButtons.forEach { button ->
      button.layoutParams = (button.layoutParams as LayoutParams).apply {
        weight = 0f
        this.width = chipWidth
      }
    }
  }

  private fun row(height: Int) = LinearLayout(context).apply {
    orientation = HORIZONTAL
    gravity = Gravity.CENTER
    layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(height))
  }

  private fun rebuildKeyboard() {
    removeAllViews()
    letterKeys.clear()
    shiftKey = null
    lastRenderedCaps = null
    lastRenderedLock = null
    addView(suggestionStrip)

    val keyHeight = if (landscape) 40 else 52
    val rows = if (symbols) listOf("1234567890", "@#\$%&*()_", "-/\\:;?!")
      else listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    rows.forEachIndexed { index, letters ->
      val line = row(keyHeight)
      if (index == 1 && !symbols) {
        // Half a key of space on either side centers the nine-key row.
        line.setPadding(resources.displayMetrics.widthPixels / 20, 0, resources.displayMetrics.widthPixels / 20, 0)
      }
      if (index == 2) {
        if (symbols) {
          line.addView(key("\u2190", 1.4f, "Move cursor left", KeyRole.CONTROL) { moveCursor(-1) })
        } else {
          shiftKey = key("\u21e7", 1.4f, "Shift", KeyRole.CONTROL) {
            when {
              upperCase -> upperCase = false
              shiftOnce == true -> {
                upperCase = true
                shiftOnce = null
              }
              else -> shiftOnce = !hasCaps()
            }
            refreshKeyLabels()
          }.also(line::addView)
        }
      }
      letters.forEach { letter ->
        val button = key(letter.toString(), 1f) {
          val value = if (!symbols && hasCaps()) letter.uppercase() else letter.toString()
          commit(value)
        }
        if (!symbols) letterKeys.add(button to letter)
        line.addView(button)
      }
      if (index == 2) {
        line.addView(key("\u232b", 1.4f, "Backspace", KeyRole.CONTROL, onLongPress = { deleteBeforeCursor(20) }) {
          deleteBeforeCursor()
        })
      }
      addView(line)
    }

    val controls = row(keyHeight)
    controls.addView(key(if (symbols) "ABC" else "?123", 1.5f,
      if (symbols) "Letters" else "Numbers and symbols", KeyRole.CONTROL) {
      symbols = !symbols
      rebuildKeyboard()
    })
    controls.addView(key(",", 1f, "Comma") { commit(",") })
    controls.addView(key("English / Hinglish", 4.8f, "Space. Long press to switch keyboard", KeyRole.SPACE,
      onLongPress = openKeyboardPicker) {
      commit(" ")
    })
    controls.addView(key(".", 1f, "Period") { commit(".") })
    if (symbols) {
      controls.addView(key("\u2192", 1f, "Move cursor right", KeyRole.CONTROL) { moveCursor(1) })
    }
    val action = editorActionLabel()
    controls.addView(key(if (action == "Enter") "\u21b5" else action, 1.7f, action, KeyRole.ACTION) {
      performEditorAction()
      refreshSuggestions()
    })
    addView(controls)
    refreshKeyLabels()
  }

  private fun commit(value: String) {
    if (InputConnectionSafety.commitText(inputConnectionProvider?.invoke(), value)) {
      if (value.length == 1 && value[0].isLetter()) shiftOnce = null
      capsContext = (capsContext + value).takeLast(64)
      selectionCollapsed = true
      onTextCommitted?.invoke(value)
      refreshSuggestions()
      refreshKeyLabels()
    }
  }

  private fun refreshKeyLabels() {
    if (symbols) return
    val caps = hasCaps()
    if (caps == lastRenderedCaps && upperCase == lastRenderedLock) return
    lastRenderedCaps = caps
    lastRenderedLock = upperCase
    letterKeys.forEach { (key, letter) -> key.text = if (caps) letter.uppercase() else letter.toString() }
    shiftKey?.apply {
      background = keyBackground(if (caps) KeyRole.ACTION else KeyRole.CONTROL)
      setTextColor((if (caps) palette.onAction else palette.text).toInt())
      contentDescription = if (upperCase) "Caps lock on" else "Shift"
    }
  }

  private fun hasCaps(): Boolean = upperCase || (shiftOnce ?: shouldAutoCapitalize())

  private fun shouldAutoCapitalize(): Boolean {
    val info = editorInfoProvider?.invoke() ?: return false
    if (!SecureEditorPolicy.allowsLearning(info) ||
      info.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
    val capsFlags = info.inputType and (
      InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_CAP_WORDS or
        InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    )
    return capsFlags != 0 && TextUtils.getCapsMode(capsContext, capsContext.length, capsFlags) != 0
  }

  private fun deleteBeforeCursor() {
    deleteBeforeCursor(1)
  }

  private fun deleteBeforeCursor(count: Int) {
    val connection = inputConnectionProvider?.invoke()
    val selected = runCatching { connection?.getSelectedText(0)?.toString().orEmpty() }.getOrDefault("")
    if (selected.isNotEmpty()) {
      InputConnectionSafety.commitText(connection, "", 1)
    } else if (connection != null) {
      val deleted = runCatching { connection.deleteSurroundingTextInCodePoints(count, 0) }.getOrDefault(false)
      if (!deleted) InputConnectionSafety.deleteSurroundingText(connection, count, 0)
    }
    refreshSuggestions()
    refreshKeyLabels()
  }

  private fun moveCursor(direction: Int) {
    val connection = inputConnectionProvider?.invoke() ?: return
    val before = runCatching { connection.getTextBeforeCursor(100_000, 0)?.toString().orEmpty() }.getOrDefault("")
    val after = runCatching { connection.getTextAfterCursor(100_000, 0)?.toString().orEmpty() }.getOrDefault("")
    val beforeLength = before.length
    val newPosition = (beforeLength + direction).coerceIn(0, beforeLength + after.length)
    runCatching { connection.setSelection(newPosition, newPosition) }
    refreshSuggestions()
    refreshKeyLabels()
  }

  private fun editorActionLabel(): String {
    return when (editorAction()) {
      EditorInfo.IME_ACTION_NEXT -> "Next"
      EditorInfo.IME_ACTION_DONE -> "Done"
      EditorInfo.IME_ACTION_SEARCH -> "Search"
      EditorInfo.IME_ACTION_SEND -> "Send"
      EditorInfo.IME_ACTION_GO -> "Go"
      else -> "Enter"
    }
  }

  private fun performEditorAction() {
    val connection = inputConnectionProvider?.invoke() ?: return
    val action = editorAction()
    if (action == EditorInfo.IME_ACTION_UNSPECIFIED || action == EditorInfo.IME_ACTION_NONE) {
      runCatching { connection.commitText("\n", 1) }
    } else {
      runCatching { connection.performEditorAction(action) }
    }
  }

  private fun editorAction(): Int {
    val options = editorInfoProvider?.invoke()?.imeOptions ?: return EditorInfo.IME_ACTION_UNSPECIFIED
    return if (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) EditorInfo.IME_ACTION_NONE
      else options and EditorInfo.IME_MASK_ACTION
  }

  fun clearSuggestions() {
    removeCallbacks(suggestionRefresh)
    suggestionRevision++
    capsContext = ""
    renderSuggestions(emptyList(), null)
  }

  fun refreshSuggestions() {
    if (!::suggestionStrip.isInitialized) return
    suggestionRevision++
    removeCallbacks(suggestionRefresh)
    postDelayed(suggestionRefresh, 40L)
  }

  private fun readEditorForSuggestions() {
    val editor = editorInfoProvider?.invoke() ?: return
    if (!SecureEditorPolicy.allowsLearning(editor) ||
      (editor.inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT || !selectionCollapsed) {
      renderSuggestions(emptyList(), null)
      return
    }
    val connection = inputConnectionProvider?.invoke() ?: return
    val beforeCursor = runCatching { connection.getTextBeforeCursor(160, 0)?.toString() }.getOrNull() ?: return
    capsContext = beforeCursor.takeLast(64)
    refreshKeyLabels()
    val prefix = beforeCursor.takeLastWhile { it.isLetterOrDigit() || it == '\'' }
    val revision = suggestionRevision
    suggestionProvider?.invoke(beforeCursor, prefix) { suggestions ->
      if (editorInfoProvider?.invoke() !== editor || suggestionRevision != revision) return@invoke
      renderSuggestions(suggestions) accept@{ suggestion ->
        val current = inputConnectionProvider?.invoke() ?: return@accept
        if (current !== connection || textBeforeCursor(current) != beforeCursor) return@accept
        if (prefix.isNotEmpty() && !InputConnectionSafety.deleteSurroundingText(current, prefix.length, 0)) return@accept
        commit("$suggestion ")
      }
    }
  }

  private fun renderSuggestions(suggestions: List<String>, action: ((String) -> Unit)?) {
    suggestionAction = action
    if (renderedSuggestions == suggestions) return
    renderedSuggestions = suggestions
    suggestionButtons.forEachIndexed { index, button ->
      val word = suggestions.getOrNull(index)
      if (word != null) button.text = word
      button.visibility = if (word == null) View.GONE else View.VISIBLE
    }
    if (::suggestionStrip.isInitialized) suggestionStrip.scrollTo(0, 0)
    onSuggestionsViewed?.invoke(minOf(3, suggestions.size))
  }

  private fun textBeforeCursor(connection: InputConnection): String? = runCatching {
    if (!connection.getSelectedText(0).isNullOrEmpty()) null
    else connection.getTextBeforeCursor(160, 0)?.toString()
  }.getOrNull()

  private enum class KeyRole { LETTER, CONTROL, SPACE, ACTION, SUGGESTION }

  private fun key(
    label: String,
    weight: Float,
    description: String? = null,
    role: KeyRole = KeyRole.LETTER,
    onLongPress: (() -> Unit)? = null,
    action: () -> Unit
  ): TextView = android.widget.Button(context).apply {
    text = label
    contentDescription = description
    isAllCaps = false
    minWidth = 0
    minimumWidth = 0
    minimumHeight = 0
    gravity = Gravity.CENTER
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
    letterSpacing = 0f
    textSize = when (role) {
      KeyRole.LETTER -> 20f
      KeyRole.SUGGESTION -> 16f
      KeyRole.SPACE -> 12f
      else -> if (label.length == 1) 20f else 13f
    }
    setPadding(0, 0, 0, 0)
    setTextColor((if (role == KeyRole.ACTION) palette.onAction else palette.text).toInt())
    backgroundTintList = null
    background = keyBackground(role)
    stateListAnimator = null
    setOnClickListener { action() }
    if (onLongPress != null) setOnLongClickListener { onLongPress(); true }
    layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply {
      setMargins(dp(2), dp(3), dp(2), dp(3))
    }
  }

  private fun keyBackground(role: KeyRole): RippleDrawable {
    val fill = when (role) {
      KeyRole.LETTER, KeyRole.SPACE -> palette.key.toInt()
      KeyRole.CONTROL -> palette.control.toInt()
      KeyRole.ACTION -> palette.action.toInt()
      KeyRole.SUGGESTION -> Color.TRANSPARENT
    }
    fun shape(color: Int) = GradientDrawable().apply {
      cornerRadius = dp(if (role == KeyRole.ACTION) 16 else 7).toFloat()
      setColor(color)
    }
    return RippleDrawable(ColorStateList.valueOf(palette.pressed.toInt()), shape(fill), shape(Color.WHITE))
  }

  private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

private data class KeyboardPalette(
  val panel: Long,
  val key: Long,
  val control: Long,
  val action: Long,
  val text: Long,
  val onAction: Long,
  val pressed: Long
)
