package app.attune.attunenative.keyboard

import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.inputmethodservice.InputMethodService
import android.os.Build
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
  private val pendingPhrase = StringBuilder()
  private lateinit var metricsStore: KeyboardMetricsStore

  override fun onCreate() {
    super.onCreate()
    setBackDisposition(BACK_DISPOSITION_DEFAULT)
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

  override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
    super.onStartInputView(info, restarting)
    keyboardLayout?.updateEditor(resetKeys = !restarting)
  }

  override fun onFinishInput() {
    super.onFinishInput()
    learnPendingToken()
    pendingPhrase.clear()
    learningAllowed = false
    KeyboardRuntime.learningAllowed = false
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

private class KeyboardLayout(
  context: android.content.Context,
  private val openKeyboardPicker: () -> Unit
) : LinearLayout(context) {
  private var inputConnectionProvider: (() -> InputConnection?)? = null
  private var suggestionProvider: ((String, String) -> List<LearnedToken>)? = null
  private var onTextCommitted: ((String) -> Unit)? = null
  private var onSuggestionsViewed: ((Int) -> Unit)? = null
  private var editorInfoProvider: (() -> EditorInfo?)? = null
  private lateinit var suggestionRow: LinearLayout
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
    suggestionRow = row(if (landscape) 34 else 46)
    updateEditor(resetKeys = true)
  }

  fun updateEditor(resetKeys: Boolean) {
    if (resetKeys) {
      upperCase = false
      shiftOnce = null
      symbols = false
    }
    rebuildKeyboard()
    refreshSuggestions()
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
    addView(suggestionRow)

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
      refreshKeyLabels()
    })
    addView(controls)
    refreshKeyLabels()
  }

  private fun commit(value: String) {
    if (InputConnectionSafety.commitText(inputConnectionProvider?.invoke(), value)) {
      if (value.length == 1 && value[0].isLetter()) shiftOnce = null
      onTextCommitted?.invoke(value)
      refreshSuggestions()
      refreshKeyLabels()
    }
  }

  private fun refreshKeyLabels() {
    if (symbols) return
    val caps = hasCaps()
    letterKeys.forEach { (key, letter) -> key.text = if (caps) letter.uppercase() else letter.toString() }
    shiftKey?.apply {
      background = keyBackground(if (caps) KeyRole.ACTION else KeyRole.CONTROL)
      setTextColor((if (caps) palette.onAction else palette.text).toInt())
      contentDescription = if (upperCase) "Caps lock on" else "Shift"
    }
  }

  private fun hasCaps(): Boolean = upperCase || (shiftOnce ?: shouldAutoCapitalize())

  private fun shouldAutoCapitalize(): Boolean {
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

  private fun refreshSuggestions() {
    if (!::suggestionRow.isInitialized) return
    suggestionRow.removeAllViews()
    if (!SecureEditorPolicy.allowsLearning(editorInfoProvider?.invoke())) return
    val connection = inputConnectionProvider?.invoke()
    val beforeCursor = runCatching { connection?.getTextBeforeCursor(64, 0)?.toString().orEmpty() }.getOrDefault("")
    val prefix = beforeCursor.takeLastWhile { it.isLetterOrDigit() || it == '\'' }
    val suggestions = suggestionProvider?.invoke(beforeCursor, prefix).orEmpty()
    if (suggestions.isNotEmpty()) onSuggestionsViewed?.invoke(suggestions.size)
    suggestions.forEach { suggestion ->
      suggestionRow.addView(key(suggestion.token, 1f, role = KeyRole.SUGGESTION) {
        val current = inputConnectionProvider?.invoke()
        val currentBeforeCursor = runCatching { current?.getTextBeforeCursor(64, 0)?.toString().orEmpty() }.getOrDefault("")
        val currentPrefix = currentBeforeCursor.takeLastWhile { it.isLetterOrDigit() || it == '\'' }
        if (currentPrefix.isNotEmpty()) InputConnectionSafety.deleteSurroundingText(current, currentPrefix.length, 0)
        if (InputConnectionSafety.commitText(current, "${suggestion.token} ")) {
          onTextCommitted?.invoke("${suggestion.token} ")
          refreshSuggestions()
          refreshKeyLabels()
        }
      })
    }
  }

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
