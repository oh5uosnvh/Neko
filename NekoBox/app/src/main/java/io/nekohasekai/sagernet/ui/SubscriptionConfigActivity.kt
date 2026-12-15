package io.nekohasekai.sagernet.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.DialogInterface
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.PopupWindow
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.MenuItemCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import com.github.shadowsocks.plugin.Empty
import com.github.shadowsocks.plugin.fragment.AlertDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.button.MaterialButton
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.color.MaterialColors
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutSubscriptionConfigBinding
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.group.StoredSubscriptionConfig
import io.nekohasekai.sagernet.group.SubscriptionConfigStore
import io.nekohasekai.sagernet.group.SubscriptionConfigFileStore
import io.nekohasekai.sagernet.group.GroupDnsManagement
import io.nekohasekai.sagernet.group.SubscriptionEditorDns
import io.nekohasekai.sagernet.group.SubscriptionEditorFormat
import io.nekohasekai.sagernet.group.SubscriptionEditorFormat.Format
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.widget.FlMenu
import io.nekohasekai.sagernet.widget.showConfigSavedToast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.ScrollEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.util.IntPair
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.component.EditorTextActionWindow
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import io.github.rosemoe.sora.widget.schemes.SchemeDarcula
import io.github.rosemoe.sora.R as SoraR
import moe.matsuri.nb4a.ui.ExtendedKeyboard
import moe.matsuri.nb4a.utils.Util
import java.util.regex.PatternSyntaxException

/**
 * Edits a group's saved source or a draft recovered from its locally stored nodes.
 * Subscription updates are handled outside this editor.
 */
class SubscriptionConfigActivity : ThemedActivity() {

    private lateinit var binding: LayoutSubscriptionConfigBinding
    private var jsonProfileId: Long? = null
    private var groupId: Long = 0L
    private var focusDnsOnLoad: Boolean = false
    private var snapshotAtMs = 0L
    private var recoveredSubscriptionRevision: Long? = null
    private var hasUnsavedEdits = false
    private var documentVersion = 0L
    private var searchJob: Job? = null
    private var searchRequest = 0L
    private var editorMovement = 0L
    private var replacementReveal: Job? = null
    private var cachedSearchText: Pair<Long, String>? = null
    private var searchResults: SearchResults? = null
    private var presentedMatch: Int? = null
    private var pendingReplacement = false
    private var isBusy: Boolean = false
    private var canSaveGroup = true
    private var ready = false
    private val editorLayoutReady = MutableStateFlow(false)
    private var basicGroup = false
    private var wordWrap = false
    private var editorOverflow: PopupWindow? = null
    private data class EditorDocument(val content: Content, val format: Format, val yamlContext: String?)
    private var editorFormat = Format.LINKS
    private var editorYamlContext: String? = null
    private var initialDnsText = ""
    private var dnsCandidateBaseline: LocalGroupDnsSource.EditorDnsBaseline? = null
    private var needsNormalization = false
    private val previousDocuments = ArrayDeque<EditorDocument>()
    private val nextDocuments = ArrayDeque<EditorDocument>()
    private var originalDocument: Content? = null
    private val findInput get() = binding.configFindInput
    private val replacementInput get() = binding.configReplacementInput

    private enum class SearchAction { COUNT, NEXT, PREVIOUS, REPLACE, REPLACE_ALL }

    private data class SearchResults(
        val engine: ConfigEditorSearch,
        val text: String,
        val matches: ConfigEditorSearch.Matches,
    )

    private sealed interface SearchEdit {
        data class Single(val match: ConfigEditorSearch.Match, val replacement: String) : SearchEdit
        data class Snapshot(val document: Content) : SearchEdit
    }

    private data class SearchReplacement(val edit: SearchEdit?, val start: Int, val end: Int)

    class UnsavedChangesDialogFragment : AlertDialogFragment<Empty, Empty>() {
        override fun AlertDialog.Builder.prepare(listener: DialogInterface.OnClickListener) {
            setTitle(R.string.unsaved_changes_prompt)
            setPositiveButton(R.string.yes) { _, _ ->
                (requireActivity() as? SubscriptionConfigActivity)?.saveAndApplyEditedConfig()
            }
            setNegativeButton(R.string.no) { _, _ ->
                requireActivity().finish()
            }
            setNeutralButton(android.R.string.cancel, null)
        }
    }

    @SuppressLint("InlinedApi")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        groupId = intent.getLongExtra(EXTRA_GROUP_ID, 0L)
        focusDnsOnLoad = intent.getBooleanExtra(EXTRA_FOCUS_DNS, false)
        jsonProfileId = intent.takeIf { it.hasExtra(EXTRA_JSON_PROFILE_ID) }
            ?.getLongExtra(EXTRA_JSON_PROFILE_ID, -1L)
        if (jsonProfileId?.let { it < 0L || it != DataStore.editingId } ?: (groupId <= 0L)) {
            finish()
            return
        }

        binding = LayoutSubscriptionConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)
        wordWrap = savedInstanceState?.getBoolean("word_wrap") ?: false

        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.apply {
            setTitle(if (jsonProfileId != null) R.string.custom_config else R.string.subscription_config_card_btn)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }

        setupEditorAndKeyboard()
        setupSearchPanel()
        binding.editor.setLayoutStateListener(::updateEditorLayoutActions)
        onBackPressedDispatcher.addCallback(this) { closeEditor() }
        val profileId = jsonProfileId
        binding.subscriptionConfigHeader.isVisible = profileId == null
        if (profileId == null) setupQuickActions()
        updateActions()
        if (profileId == null) loadInitialSubscriptionConfig() else loadJsonProfileDraft()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("word_wrap", wordWrap)
        super.onSaveInstanceState(outState)
    }

    private fun setupEditorAndKeyboard() {
        binding.editor.apply {
            isVerticalScrollBarEnabled = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextSize(14f)
            setTypefaceText(android.graphics.Typeface.MONOSPACE)
            setWordwrap(wordWrap)
            setUndoEnabled(true)
            val isNight = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val scheme = if (isNight) SchemeDarcula() else EditorColorScheme()
            scheme.setColor(EditorColorScheme.WHOLE_BACKGROUND, getColour(R.color.pre26_card_canvas))
            scheme.setColor(EditorColorScheme.TEXT_NORMAL, getColour(R.color.surge_text_primary))
            scheme.setColor(EditorColorScheme.SELECTION_INSERT, getColour(R.color.surge_text_primary))
            scheme.setColor(EditorColorScheme.SELECTION_HANDLE, getColour(R.color.config_editor_handle))
            val accent = MaterialColors.getColor(this, R.attr.colorPrimary)
            scheme.setColor(EditorColorScheme.MATCHED_TEXT_BACKGROUND, androidx.core.graphics.ColorUtils.setAlphaComponent(accent, 80))
            scheme.setColor(EditorColorScheme.SELECTED_TEXT_BACKGROUND, androidx.core.graphics.ColorUtils.setAlphaComponent(accent, 54))
            props.enableRoundTextBackground = true
            props.roundTextBackgroundFactor = 0.22f
            setColorScheme(scheme)
            styleTextActions(this)
            subscribeAlways(ContentChangeEvent::class.java) { change ->
                documentVersion++
                cachedSearchText = null
                invalidateSearch()
                if (change.action != ContentChangeEvent.ACTION_SET_NEW_TEXT && !change.isCausedByUndoManager) {
                    nextDocuments.clear()
                }
                if (canSaveGroup && change.action != ContentChangeEvent.ACTION_SET_NEW_TEXT) hasUnsavedEdits = true
                updateDnsAction()
                invalidateOptionsMenu()
            }
            subscribeAlways(ScrollEvent::class.java) { event ->
                // Sora also emits a zero-distance drag while finishing its layout.
                if (event.cause == ScrollEvent.CAUSE_USER_FLING || event.cause == ScrollEvent.CAUSE_TEXT_SELECTING ||
                    (event.cause == ScrollEvent.CAUSE_USER_DRAG &&
                        (event.startX != event.endX || event.startY != event.endY))
                ) editorMovement++
            }
            subscribeAlways(SelectionChangeEvent::class.java) { event ->
                if (event.cause != SelectionChangeEvent.CAUSE_TEXT_MODIFICATION) editorMovement++
                if (event.cause != SelectionChangeEvent.CAUSE_SEARCH) {
                    presentedMatch = null
                    searchResults?.matches?.let(::updateMatchStatus)
                }
            }
        }

        binding.actionTab.setOnClickListener { insert("  ") }

        val extendedKeyboard = findViewById<ExtendedKeyboard>(R.id.extended_keyboard)
        extendedKeyboard.setKeyListener { symbol -> insert(symbol) }
        extendedKeyboard.setHasFixedSize(true)
        extendedKeyboard.submitList(if (jsonProfileId != null) {
            listOf("{", "}", "[", "]", ",", ":", "_", "\"")
        } else {
            listOf(":", "-", "#", "/", ".", "_", "\"", "[", "]", "{", "}")
        })
        extendedKeyboard.setBackgroundColor(getColour(R.color.surge_canvas))

        ViewCompat.setOnApplyWindowInsetsListener(binding.editorFooter) { v, windowInsets ->
            val imeInsets = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            val systemBarInsets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            val isImeVisible = windowInsets.isVisible(WindowInsetsCompat.Type.ime())
            v.updateLayoutParams<MarginLayoutParams> {
                bottomMargin = if (isImeVisible) {
                    (imeInsets.bottom - systemBarInsets.bottom).coerceAtLeast(0)
                } else {
                    0
                }
            }
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root, ListListener)
    }

    private fun styleTextActions(editor: CodeEditor) {
        // Keep Sora's popup positioning, gestures, and clipboard actions.
        val panel = editor.getComponent(EditorTextActionWindow::class.java).view
        panel.background = GradientDrawable().apply {
            cornerRadius = 24f * editor.dpUnit
            setColor(getColour(R.color.pre26_card_surface))
        }
        panel.clipToOutline = true
        val tint = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(
                androidx.core.graphics.ColorUtils.setAlphaComponent(getColour(R.color.surge_text_secondary), 128),
                getColour(R.color.surge_text_primary),
            ),
        )
        fun action(id: Int, label: Int) {
            panel.findViewById<ImageButton>(id).apply {
                imageTintList = tint
                if (label != 0) contentDescription = getString(label)
            }
        }
        action(SoraR.id.panel_btn_select_all, android.R.string.selectAll)
        action(SoraR.id.panel_btn_copy, android.R.string.copy)
        action(SoraR.id.panel_btn_paste, android.R.string.paste)
        action(SoraR.id.panel_btn_cut, android.R.string.cut)
        action(SoraR.id.panel_btn_long_select, 0)
    }

    private fun setupQuickActions() {
        binding.btnExtractDns.setOnClickListener {
            openDnsManager()
        }
    }

    private fun insert(value: String) {
        if (isBusy || !ready || !binding.editor.isEditable) return
        binding.editor.commitText(value)
    }

    private fun replay(undo: Boolean) {
        if (isBusy || !ready) return
        val editor = binding.editor
        if (editor.isEditable && undo && editor.canUndo()) editor.undo()
        else if (editor.isEditable && !undo && editor.canRedo()) editor.redo()
        else {
            val source = if (undo) previousDocuments else nextDocuments
            val destination = if (undo) nextDocuments else previousDocuments
            val document = source.removeLastOrNull() ?: return
            destination.addLast(currentEditorDocument())
            editorFormat = document.format
            editorYamlContext = document.yamlContext
            installDocument(document.content)
            hasUnsavedEdits = canSaveGroup && (document.content !== originalDocument || editor.canUndo())
        }
        invalidateOptionsMenu()
    }

    private fun installDocument(document: Content) {
        document.setMaxUndoStackSize(80)
        binding.editor.setText(document, true, null)
    }

    private fun currentEditorDocument() = EditorDocument(binding.editor.text, editorFormat, editorYamlContext)

    private fun replaceDocument(document: Content) {
        if (previousDocuments.size == 2) previousDocuments.removeFirst()
        previousDocuments.addLast(currentEditorDocument())
        nextDocuments.clear()
        installDocument(document)
        hasUnsavedEdits = canSaveGroup
        invalidateOptionsMenu()
    }

    private fun selectOffsets(start: Int, end: Int = start, search: Boolean = false, revealRange: Boolean = false) {
        val editor = binding.editor
        val indexer = editor.text.indexer
        val left = indexer.getCharPosition(start)
        val leftColumn = left.column.coerceAtMost(editor.text.getColumnCount(left.line))
        val cause = if (search) SelectionChangeEvent.CAUSE_SEARCH else SelectionChangeEvent.CAUSE_KEYBOARD_OR_CODE
        if (start == end) editor.setSelection(left.line, leftColumn, false, cause)
        else {
            val right = indexer.getCharPosition(end)
            val rightColumn = right.column.coerceAtMost(editor.text.getColumnCount(right.line))
            editor.setSelectionRegion(left.line, leftColumn, right.line, rightColumn, false, cause)
        }
        if (!editor.isRebuildingLayout) {
            editor.ensurePositionVisible(left.line, leftColumn, true)
            if (revealRange && editor.cursor.isSelected) {
                val right = editor.cursor.right()
                val leftY = editor.getCharOffsetY(left.line, leftColumn)
                val rightY = editor.getCharOffsetY(right.line, right.column)
                val leftX = editor.getCharOffsetX(left.line, leftColumn)
                val rightX = editor.getCharOffsetX(right.line, right.column)
                // Keep the start of a large insertion visible when both ends cannot fit.
                if (rightY - leftY <= editor.height - 2 * editor.rowHeight &&
                    kotlin.math.abs(rightX - leftX) < editor.width - editor.measureTextRegionOffset()
                ) editor.ensurePositionVisible(right.line, right.column, true)
            }
        } else {
            val version = documentVersion
            val selection = editor.cursor.left to editor.cursor.right
            // A document swap cancels the search job; finish scrolling independently of it.
            lifecycleScope.launch {
                awaitEditorLayout()
                if (!isFinishing && !isDestroyed && documentVersion == version &&
                    editor.cursor.left == selection.first && editor.cursor.right == selection.second
                ) editor.ensurePositionVisible(left.line, leftColumn, true)
            }
        }
    }

    private fun setupSearchPanel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            findInput.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
            replacementInput.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        }
        fun bindOption(control: MaterialButton, label: Int) = control.apply {
            isCheckable = true
            // MaterialButton toggles in performClick; the listener makes the view clickable.
            setOnClickListener { }
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                MaterialColors.getColor(this, R.attr.colorPrimary).let { accent ->
                    intArrayOf(accent, androidx.core.graphics.ColorUtils.setAlphaComponent(accent, 180))
                },
            ))
            addOnCheckedChangeListener { button, checked ->
                button.paint.isFakeBoldText = checked
                invalidateSearch()
            }
        }
        bindOption(binding.searchMatchCase, R.string.config_editor_match_case)
        bindOption(binding.searchWholeWord, R.string.config_editor_whole_word)
        bindOption(binding.searchRegex, R.string.config_editor_regex)
        binding.searchPrevious.setOnClickListener { runSearch(SearchAction.PREVIOUS) }
        binding.searchNext.setOnClickListener { runSearch(SearchAction.NEXT) }
        binding.searchClose.setOnClickListener { showSearchPanel(false) }
        binding.searchReplace.setOnClickListener { runSearch(SearchAction.REPLACE) }
        binding.searchReplaceAll.setOnClickListener { runSearch(SearchAction.REPLACE_ALL) }
        findInput.addTextChangedListener { invalidateSearch() }
        replacementInput.addTextChangedListener {
            replacementReveal?.cancel()
            replacementInput.error = null
            if (pendingReplacement) {
                cancelSearch()
                if (searchResults == null) runSearch(SearchAction.COUNT)
            }
        }
        findInput.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            runSearch(SearchAction.NEXT)
            true
        }
    }

    private fun showSearchPanel(show: Boolean) {
        if (show && (!ready || isBusy)) return
        binding.searchPanel.isVisible = show
        invalidateSearch()
        if (!show) cachedSearchText = null
        val keyboard = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (show) {
            findInput.requestFocus()
            keyboard.showSoftInput(findInput, InputMethodManager.SHOW_IMPLICIT)
        } else {
            keyboard.hideSoftInputFromWindow(binding.searchPanel.windowToken, 0)
            binding.editor.requestFocus()
        }
    }

    private fun cancelSearch() {
        replacementReveal?.cancel()
        replacementReveal = null
        searchRequest++
        searchJob?.cancel()
        searchJob = null
        pendingReplacement = false
    }

    private fun invalidateSearch() {
        cancelSearch()
        searchResults = null
        binding.editor.setSearchHighlights(null)
        presentedMatch = null
        findInput.error = null
        replacementInput.error = null
        runSearch(SearchAction.COUNT)
    }

    private fun updateMatchStatus(matches: ConfigEditorSearch.Matches) {
        val cursor = binding.editor.cursor
        val current = presentedMatch ?: matches.selected(cursor.left, cursor.right)
        val label = if (current == null) getString(R.string.config_editor_match_total, matches.size)
        else getString(R.string.config_editor_match_position, current + 1, matches.size)
        if (binding.searchMatchCount.text != label) binding.searchMatchCount.text = label
    }

    private fun showMatch(matches: ConfigEditorSearch.Matches, index: Int) {
        val match = matches[index]
        binding.editor.requestFocus()
        selectOffsets(match.start, match.end, search = true)
        presentedMatch = index
        updateMatchStatus(matches)
    }

    private fun runSearch(action: SearchAction) {
        if (!ready || isBusy || !binding.searchPanel.isVisible) return
        val query = ConfigEditorSearch.Query(findInput.text.toString(), binding.searchMatchCase.isChecked,
            binding.searchWholeWord.isChecked, binding.searchRegex.isChecked)
        if (query.text.isEmpty()) {
            binding.searchMatchCount.text = getString(R.string.config_editor_match_total, 0)
            return
        }
        val editor = binding.editor
        val document = editor.text
        val start = editor.cursor.left
        val end = editor.cursor.right
        val version = documentVersion
        val selected = presentedMatch
        val movementAtRequest = editorMovement
        val cachedText = cachedSearchText?.takeIf { it.first == version }?.second
        val cachedResults = searchResults
        val isReplacement = action == SearchAction.REPLACE || action == SearchAction.REPLACE_ALL
        if (isReplacement && !canSaveGroup) return
        val replacement = if (isReplacement) replacementInput.text.toString() else ""
        cancelSearch()
        val request = searchRequest
        pendingReplacement = isReplacement
        if (cachedResults == null) binding.searchMatchCount.setText(R.string.config_editor_search_pending)
        if (isReplacement) replacementInput.error = null

        fun isCurrent() = request == searchRequest && version == documentVersion &&
            !isBusy && !isFinishing && !isDestroyed && binding.searchPanel.isVisible

        searchJob = lifecycleScope.launch {
            try {
                if (action == SearchAction.COUNT) delay(90)
                val results = cachedResults ?: withContext(Dispatchers.Default) {
                    val engine = ConfigEditorSearch(query)
                    val text = cachedText ?: document.toString()
                    SearchResults(engine, text, engine.findAll(text) { ensureActive() })
                }
                if (!isCurrent()) return@launch
                if (searchResults !== results) {
                    searchResults = results
                    binding.editor.setSearchHighlights { start, end, positions ->
                        results.matches.forEachOnLine(start, end) { left, right -> positions.add(IntPair.pack(left, right)) }
                    }
                }
                cachedSearchText = version to results.text
                findInput.error = null
                val matches = results.matches
                if (action == SearchAction.COUNT || matches.size == 0) {
                    updateMatchStatus(matches)
                    return@launch
                }
                awaitEditorLayout()
                if (!isCurrent()) return@launch
                val backwards = action == SearchAction.PREVIOUS
                val activeMatch = selected ?: matches.selected(start, end)
                val sameSelection = { editor.cursor.left == start && editor.cursor.right == end }
                val index = when (action) {
                    SearchAction.REPLACE_ALL -> matches.size - 1
                    SearchAction.REPLACE -> activeMatch ?: matches.navigate(end, false)
                    else -> matches.navigate(if (backwards) start else end, backwards, activeMatch)
                } ?: return@launch
                if (!isReplacement) {
                    if (sameSelection()) showMatch(matches, index)
                    else updateMatchStatus(matches)
                    return@launch
                }
                val change = withContext(Dispatchers.Default) {
                    prepareReplacement(results, matches[index], replacement, action == SearchAction.REPLACE_ALL,
                        query.regex) { ensureActive() }
                }
                awaitEditorLayout()
                if (!isCurrent() || !editor.isEditable || (action == SearchAction.REPLACE && !sameSelection())) return@launch
                val shouldReveal = movementAtRequest == editorMovement
                when (val edit = change.edit) {
                    is SearchEdit.Single -> document.replace(edit.match.start, edit.match.end, edit.replacement)
                    is SearchEdit.Snapshot -> replaceDocument(edit.document)
                    null -> Unit // Identical replacement. Keep the undo history untouched.
                }
                if (shouldReveal) revealReplacement(change)
            } catch (_: PatternSyntaxException) {
                if (isCurrent()) {
                    binding.searchMatchCount.setText(R.string.config_editor_search_unavailable)
                    findInput.error = getString(R.string.config_editor_invalid_regex)
                }
            } catch (_: StackOverflowError) {
                if (isCurrent()) {
                    binding.searchMatchCount.setText(R.string.config_editor_search_unavailable)
                    findInput.error = getString(R.string.config_editor_complex_regex)
                }
            } catch (_: ConfigEditorSearch.InvalidReplacement) {
                if (isCurrent()) replacementInput.error = getString(R.string.config_editor_invalid_replacement)
            } catch (_: ConfigEditorSearch.OutputTooLarge) {
                if (isCurrent()) replacementInput.error = getString(R.string.subscription_config_too_large)
            } finally {
                if (request == searchRequest) pendingReplacement = false
            }
        }
    }

    private fun revealReplacement(change: SearchReplacement) {
        val editor = binding.editor
        val document = editor.text
        val version = documentVersion
        val request = searchRequest
        val movement = editorMovement
        // The edit synchronously invalidates search and starts a fresh count. Its new
        // request owns this reveal, which must survive cancellation of the editing job.
        replacementReveal = lifecycleScope.launch {
            awaitEditorLayout()
            if (editor.text !== document || version != documentVersion || request != searchRequest ||
                movement != editorMovement || isBusy || isFinishing || isDestroyed || !binding.searchPanel.isVisible
            ) return@launch
            editor.requestFocus()
            selectOffsets(change.start, change.end, revealRange = true)
        }
    }

    private fun prepareReplacement(
        results: SearchResults, match: ConfigEditorSearch.Match, replacement: String, all: Boolean,
        regex: Boolean, checkActive: () -> Unit,
    ): SearchReplacement {
        val text = results.text
        val limit = SubscriptionConfigFileStore.MAX_CONFIG_BYTES
        if (all) {
            val output = checkNotNull(results.engine.replaceAll(text, replacement, limit, results.matches, checkActive))
            if (output != text && output.encodeToByteArray().size > limit) throw ConfigEditorSearch.OutputTooLarge()
            val end = output.length - (text.length - match.end)
            // The final suffix is unchanged. For regex, use the existing matcher to expand
            // captures at the final hit, allowing for earlier hits that shrank the document.
            val width = if (regex) {
                val unchangedInSingleEdit = text.length - (match.end - match.start)
                results.engine.replacementAt(text, match, replacement, unchangedInSingleEdit + end, checkActive).length
            } else replacement.length
            checkActive()
            val edit = if (output == text) null else SearchEdit.Snapshot(Content(output, true))
            return SearchReplacement(edit, end - width, end)
        }
        val value = results.engine.replacementAt(text, match, replacement, limit, checkActive)
        val end = match.start + value.length
        if (match.end - match.start == value.length && text.regionMatches(match.start, value, 0, value.length)) {
            return SearchReplacement(null, match.start, end)
        }
        val bytes = text.encodeToByteArray(0, match.start).size + value.encodeToByteArray().size +
            text.encodeToByteArray(match.end, text.length).size
        if (bytes > limit) throw ConfigEditorSearch.OutputTooLarge()
        checkActive()
        // Sora's per-range editing consumes a complete CRLF if either endpoint falls inside it.
        fun splitsCrLf(offset: Int) = offset in 1 until text.length && text[offset - 1] == '\r' && text[offset] == '\n'
        val edit = if (splitsCrLf(match.start) || splitsCrLf(match.end)) {
            SearchEdit.Snapshot(Content(text.replaceRange(match.start, match.end, value), true))
        } else SearchEdit.Single(match, value)
        return SearchReplacement(edit, match.start, end)
    }

    private fun updateActions() {
        binding.editor.setEditable(ready && !isBusy && canSaveGroup)
        binding.configLoadingProgress.isVisible = isBusy
        val editable = ready && !isBusy
        updateEditorLayoutActions()
        updateDnsAction()
        if (!editable) {
            cancelSearch()
            searchResults = null
            binding.editor.setSearchHighlights(null)
            binding.searchMatchCount.setText(R.string.config_editor_search_unavailable)
        } else if (binding.searchPanel.isVisible) invalidateSearch()
    }

    private fun updateEditorLayoutActions() {
        editorLayoutReady.value = !binding.editor.isRebuildingLayout
        binding.actionTab.isEnabled = binding.editor.isEditable
        invalidateOptionsMenu()
    }

    private suspend fun awaitEditorLayout() {
        // A resize or another document swap can start a newer layout before resumption.
        while (binding.editor.isRebuildingLayout) editorLayoutReady.first { it }
    }

    private fun installOriginalText(content: String, document: Content) {
        previousDocuments.clear()
        nextDocuments.clear()
        originalDocument = document
        installDocument(document)
        cachedSearchText = documentVersion to content
        hasUnsavedEdits = false
    }

    private fun loadJsonProfileDraft() {
        lifecycleScope.launch {
            val (text, document) = withContext(Dispatchers.IO) {
                val text = DataStore.serverConfig
                text to Content(text, true)
            }
            if (isFinishing || isDestroyed) return@launch
            installOriginalText(text, document)
            ready = true
            updateActions()
        }
    }

    private fun returnJsonProfileDraft(profileId: Long) {
        val document = binding.editor.text
        isBusy = true
        updateActions()
        lifecycleScope.launch {
            try {
                val editedText = withContext(Dispatchers.Default) {
                    document.toString().also(::validateJsonProfileConfig)
                }
                if (isFinishing || isDestroyed) return@launch
                if (profileId != DataStore.editingId) {
                    finish()
                    return@launch
                }
                // Only the server form's existing Apply action persists the profile.
                DataStore.serverConfig = editedText
                hasUnsavedEdits = false
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isFinishing && !isDestroyed) {
                    MaterialAlertDialogBuilder(this@SubscriptionConfigActivity)
                        .setTitle(R.string.error_title)
                        .setMessage(e.readableMessage)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            } finally {
                isBusy = false
                if (!isFinishing && !isDestroyed) updateActions()
            }
        }
    }

    private fun updateMetaBanner(stored: StoredSubscriptionConfig?) {
        binding.subscriptionConfigDate.isVisible = stored != null
        binding.subscriptionConfigMeta.text = if (stored != null) {
            val formattedSize = Formatter.formatFileSize(this, stored.sizeBytes.toLong())
            binding.subscriptionConfigDate.text = Util.timeStamp2Text(stored.updatedAtMs)
            val uaLabel = stored.userAgent.ifBlank { "auto" }
            getString(R.string.subscription_config_cache_line, formattedSize, uaLabel)
        } else getString(R.string.subscription_config_source_missing)
    }

    private fun loadInitialSubscriptionConfig() {
        lifecycleScope.launch {
            try {
                val local = withContext(Dispatchers.IO) { RawUpdater.loadEditableGroupConfig(groupId) }
                if (isFinishing || isDestroyed) return@launch
                if (local == null) {
                    finish()
                    return@launch
                }
                basicGroup = local.group.type == GroupType.BASIC
                canSaveGroup = local.canSave
                snapshotAtMs = local.stored?.updatedAtMs ?: 0L
                recoveredSubscriptionRevision = local.recoveredRevision
                updateMetaBanner(local.stored)
                if (local.excludedProfiles > 0) {
                    val message = if (local.recovered) R.plurals.group_config_recovery_excluded
                        else R.plurals.group_config_recovery_none
                    binding.subscriptionConfigMeta.text = resources.getQuantityString(
                        message, local.excludedProfiles, local.excludedProfiles,
                    )
                } else if (local.recovered) {
                    binding.subscriptionConfigMeta.setText(if (local.canSave) R.string.group_config_recovery_complete
                        else R.string.group_config_recovery_read_only)
                } else if (!local.canSave && local.stored != null && local.draft.text.isEmpty()) {
                    binding.subscriptionConfigMeta.setText(R.string.subscription_config_unsupported_format)
                }
                val (draft, document, candidateBaseline) = withContext(Dispatchers.Default) {
                    val effective = try {
                        val overlays = withContext(Dispatchers.IO) {
                            GroupDnsManagement.editorYamlOverrides(local.group, local.stored, local.draft)
                        }
                        SubscriptionEditorFormat.overlay(local.draft, overlays)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        local.draft // A broken legacy overlay must not hide otherwise usable configuration.
                    }
                    fun source(draft: SubscriptionEditorFormat.Draft) =
                        LocalGroupDnsSource.forEditor(draft.format, draft.yamlContext) { draft.text }
                    Triple(effective, Content(effective.text, true), LocalGroupDnsSource.EditorDnsBaseline(
                        // A saved editor draft may already contain the manager's override.
                        if ((local.group.dohOverride ?: local.group.manualNodeDns()) != null)
                            LocalGroupDnsSource.parse(local.stored?.originalYaml) ?: source(local.draft)
                        else source(local.draft),
                        source(effective),
                    ))
                }
                if (isFinishing || isDestroyed) return@launch
                dnsCandidateBaseline = candidateBaseline
                editorFormat = draft.format
                editorYamlContext = draft.yamlContext
                initialDnsText = withContext(Dispatchers.Default) { SubscriptionEditorDns.text(draft) }
                needsNormalization = canSaveGroup && local.recoveredRevision == null &&
                    draft.format == Format.LINKS && local.stored?.content?.let { it != draft.text } == true
                installOriginalText(draft.text, document)
                ready = true
                updateActions()
                ConfigurationEditorMotion.contentReady(this@SubscriptionConfigActivity)
                if (focusDnsOnLoad) binding.editor.post { jumpToDnsSection() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!isFinishing && !isDestroyed) binding.subscriptionConfigMeta.setText(R.string.subscription_config_unsupported_format)
            }
        }
    }

    private fun jumpToDnsSection() {
        if (isFinishing || isDestroyed) return
        val document = binding.editor.text
        val version = documentVersion
        lifecycleScope.launch {
            val offset = withContext(Dispatchers.Default) { SubscriptionConfigStore.findDnsSectionOffset(document.toString()) }
            awaitEditorLayout()
            if (isFinishing || isDestroyed || documentVersion != version) return@launch
            if (offset >= 0) selectOffsets(offset.coerceAtMost(document.length))
        }
    }

    private fun updateDnsAction() {
        val available = ready && jsonProfileId == null && when (currentDocumentFormat()) {
            Format.YAML -> true
            Format.LINKS -> canSaveGroup
            Format.JSON -> false
        }
        binding.btnExtractDns.isVisible = available
        binding.btnExtractDns.isEnabled = available && !isBusy
    }

    private fun openDnsManager() {
        if (!binding.btnExtractDns.isEnabled || !binding.btnExtractDns.isVisible) return
        val document = currentEditorDocument()
        val format = currentDocumentFormat()
        val version = documentVersion
        val candidateBaseline = dnsCandidateBaseline
        lifecycleScope.launch {
            val source = withContext(Dispatchers.Default) {
                val visible = LocalGroupDnsSource.forEditor(format, document.yamlContext) { document.content.toString() }
                if (candidateBaseline != null) candidateBaseline.candidates(visible) else visible
            }
            if (version == documentVersion && !isFinishing && !isDestroyed) {
                PrivateDnsDialogHelper.showManagerForEditor(this@SubscriptionConfigActivity, groupId, source,
                    baseline = recoveredSubscriptionRevision?.let { GroupDnsManagement.RecoveredBaseline(snapshotAtMs, it) },
                ) { dnsChanged, hostsChanged, revision ->
                    revision?.let { recoveredSubscriptionRevision = it }
                    reloadDnsOverrides(dnsChanged, hostsChanged)
                }
            }
        }
    }

    private fun reloadDnsOverrides(dnsChanged: Boolean, hostsChanged: Boolean) {
        if (!ready || isBusy || isFinishing || isDestroyed) return
        val document = currentEditorDocument()
        val version = documentVersion
        val candidateBaseline = dnsCandidateBaseline
        lifecycleScope.launch {
            val (updated, newCandidateBaseline) = try {
                val overrides = withContext(Dispatchers.IO) {
                    val group = checkNotNull(SagerDatabase.groupDao.getById(groupId))
                    GroupDnsManagement.yamlOverrides(group, SubscriptionConfigStore.read(groupId)).filterKeys {
                        if (it == "dns") dnsChanged && group.dohOverride != null else hostsChanged && group.hostsOverride != null
                    }
                }
                withContext(Dispatchers.Default) {
                    val draft = SubscriptionEditorFormat.edited(document.content.toString(), document.format, document.yamlContext)
                    val rendered = SubscriptionEditorFormat.overlay(draft, overrides)
                    if (rendered == draft) return@withContext null
                    fun source(draft: SubscriptionEditorFormat.Draft) =
                        LocalGroupDnsSource.forEditor(draft.format, draft.yamlContext) { draft.text }
                    val visible = source(draft)
                    rendered to LocalGroupDnsSource.EditorDnsBaseline(
                        if (candidateBaseline != null) candidateBaseline.candidates(visible) else visible,
                        source(rendered),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null // Keep an invalid, in-progress draft editable; apply masks when saving it.
            } ?: return@launch
            if (version != documentVersion || isBusy || isFinishing || isDestroyed) return@launch
            val dnsBaseline = if (dnsChanged) withContext(Dispatchers.Default) { SubscriptionEditorDns.text(updated) } else null
            if (version != documentVersion || isBusy || isFinishing || isDestroyed) return@launch
            dnsBaseline?.let { initialDnsText = it }
            dnsCandidateBaseline = newCandidateBaseline
            val wasDirty = hasUnsavedEdits
            editorFormat = updated.format
            editorYamlContext = updated.yamlContext
            if (updated.format == Format.YAML) {
                if (wasDirty) replaceDocument(Content(updated.text, true))
                else installOriginalText(updated.text, Content(updated.text, true))
            }
            hasUnsavedEdits = wasDirty
        }
    }

    fun saveAndApplyEditedConfig() {
        if (isBusy || !ready || !(hasUnsavedEdits || needsNormalization) || !canSaveGroup) return
        jsonProfileId?.let {
            returnJsonProfileDraft(it)
            return
        }
        val document = currentEditorDocument()
        isBusy = true
        updateActions()
        lifecycleScope.launch {
            try {
                if (document.content.length == 0) {
                    Toast.makeText(this@SubscriptionConfigActivity, R.string.no_proxies_found_in_subscription, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val hostsMask = withContext(Dispatchers.IO) {
                    val group = checkNotNull(SagerDatabase.groupDao.getById(groupId))
                    if (group.hostsOverride?.isBlank() == true) mapOf("hosts" to null) else emptyMap()
                }
                val (draft, dnsChange) = withContext(Dispatchers.Default) {
                    val prepared = SubscriptionEditorFormat.prepare(SubscriptionEditorFormat.edited(
                        document.content.toString(), document.format, document.yamlContext,
                    ), hostsMask)
                    prepared to SubscriptionEditorDns.change(initialDnsText, prepared)
                }
                val committedCount = withContext(Dispatchers.IO) {
                    val group = SagerDatabase.groupDao.getById(groupId)
                        ?: error("Subscription group no longer exists")
                    check(group.type == if (basicGroup) GroupType.BASIC else GroupType.SUBSCRIPTION)
                    RawUpdater.applyEditedSubscriptionConfig(
                        group, draft.text, expectedSnapshotAtMs = snapshotAtMs,
                        editorYaml = draft.yamlContext.takeIf { draft.format == Format.LINKS },
                        localDnsOverride = dnsChange,
                        expectedRecoveredRevision = recoveredSubscriptionRevision,
                    )
                }
                hasUnsavedEdits = false
                if (committedCount > 0 && DataStore.serviceState.connected) {
                    SagerNet.reloadService()
                }
                showConfigSavedToast(
                    if (committedCount == 0) getString(R.string.subscription_config_source_saved)
                    else getString(R.string.subscription_config_applied_toast, committedCount),
                )
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!isFinishing && !isDestroyed) {
                    MaterialAlertDialogBuilder(this@SubscriptionConfigActivity)
                        .setTitle(R.string.error_title)
                        .setMessage(R.string.subscription_config_save_failed)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            } finally {
                isBusy = false
                if (!isFinishing && !isDestroyed) {
                    updateActions()
                }
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.subscription_config_menu, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val foreground = getColour(R.color.surge_text_primary)
        fun tintHistoryIcon(item: MenuItem) {
            val color = if (item.isEnabled) foreground else androidx.core.graphics.ColorUtils.setAlphaComponent(foreground, 130)
            MenuItemCompat.setIconTintList(item, ColorStateList.valueOf(color))
        }
        menu.findItem(R.id.action_editor_undo)?.apply {
            isEnabled = ready && !isBusy && (previousDocuments.isNotEmpty() ||
                (binding.editor.isEditable && binding.editor.canUndo()))
            tintHistoryIcon(this)
        }
        menu.findItem(R.id.action_editor_redo)?.apply {
            isEnabled = ready && !isBusy && (nextDocuments.isNotEmpty() ||
                (binding.editor.isEditable && binding.editor.canRedo()))
            tintHistoryIcon(this)
        }
        menu.findItem(R.id.action_apply)?.apply {
            isEnabled = ready && !isBusy && (hasUnsavedEdits || needsNormalization) && canSaveGroup
            if (jsonProfileId != null) setTitle(R.string.apply)
            else if (basicGroup) setTitle(R.string.save)
        }
        return super.onPrepareOptionsMenu(menu)
    }

    internal fun buildEditorOverflow(anchor: View): Menu = PopupMenu(this, anchor).apply {
        inflate(R.menu.subscription_config_overflow)
        menu.findItem(R.id.action_config_search).isEnabled = ready && !isBusy
        menu.findItem(R.id.action_config_wrap).apply {
            isEnabled = ready && !isBusy
            isChecked = wordWrap
        }
    }.menu

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_editor_overflow -> {
                val toolbar = findViewById<Toolbar>(R.id.toolbar)
                val anchor = toolbar.findViewById<View>(R.id.action_editor_overflow) ?: return false
                if (editorOverflow?.isShowing != true) {
                    editorOverflow = FlMenu.showCompact(anchor, buildEditorOverflow(anchor), ::onOptionsItemSelected)
                }
                return true
            }
            R.id.action_config_search -> {
                showSearchPanel(!binding.searchPanel.isVisible)
                return true
            }
            R.id.action_config_wrap -> {
                wordWrap = !wordWrap
                item.isChecked = wordWrap
                binding.editor.setWordwrap(wordWrap)
                return true
            }
            R.id.action_editor_undo -> {
                replay(undo = true)
                return true
            }
            R.id.action_editor_redo -> {
                replay(undo = false)
                return true
            }
            R.id.action_apply -> {
                saveAndApplyEditedConfig()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    private fun currentDocumentFormat(): Format {
        val document = binding.editor.text
        for (line in 0 until minOf(32, document.lineCount)) {
            val length = minOf(384, document.getColumnCount(line))
            val sample = buildString(length) { repeat(length) { append(document.charAt(line, it)) } }
            if (editorFormat == Format.JSON && SubscriptionEditorFormat.looksLikeJson(sample)) return Format.JSON
            SubscriptionEditorFormat.lineFormat(sample)?.let { return it }
        }
        return editorFormat
    }

    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (event.isCtrlPressed) when (keyCode) {
            KeyEvent.KEYCODE_F -> { showSearchPanel(true); return true }
            KeyEvent.KEYCODE_Z -> { replay(undo = !event.isShiftPressed); return true }
            KeyEvent.KEYCODE_Y -> { replay(undo = false); return true }
        }
        return super.onKeyShortcut(keyCode, event)
    }

    private fun closeEditor() {
        when {
            isBusy -> finish()
            binding.searchPanel.isVisible -> showSearchPanel(false)
            hasUnsavedEdits -> UnsavedChangesDialogFragment().apply { key() }.show(supportFragmentManager, null)
            // The platform Back fallback can background a root task without finishing the editor.
            else -> finish()
        }
    }

    override fun snackbarInternal(text: CharSequence): Snackbar =
        Snackbar.make(binding.root, text, Snackbar.LENGTH_LONG).setAnchorView(binding.editorFooter)

    override fun onSupportNavigateUp(): Boolean {
        closeEditor()
        return true
    }

    override fun onDestroy() {
        editorOverflow?.dismiss()
        cancelSearch()
        if (::binding.isInitialized) {
            binding.editor.setLayoutStateListener(null)
            binding.editor.release()
        }
        previousDocuments.clear()
        nextDocuments.clear()
        originalDocument = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_GROUP_ID = "group_id"
        const val EXTRA_FOCUS_DNS = "focus_dns"
        private const val EXTRA_JSON_PROFILE_ID = "json_profile_id"

        fun intent(context: Context, groupId: Long, focusDns: Boolean = false): Intent =
            Intent(context, SubscriptionConfigActivity::class.java)
                .putExtra(EXTRA_GROUP_ID, groupId)
                .putExtra(EXTRA_FOCUS_DNS, focusDns)

        internal fun jsonProfileIntent(context: Context, profileId: Long): Intent =
            Intent(context, SubscriptionConfigActivity::class.java)
                .putExtra(EXTRA_JSON_PROFILE_ID, profileId)
    }
}
