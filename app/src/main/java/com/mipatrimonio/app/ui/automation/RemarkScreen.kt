package com.mipatrimonio.app.ui.automation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mipatrimonio.app.R
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.notifications.*
import com.mipatrimonio.app.ui.components.SectionCard
import com.mipatrimonio.app.ui.components.SecondaryTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun TeachEditor.selectToken(token: WordToken, amounts: List<IntRange>): TeachEditor {
    amounts.firstOrNull { rangesOverlap(it, token.range) }?.let { return copy(amountStart = it.first) }
    return when (mode) {
        SelectionMode.KEY -> if (keyFirst == null || keyLast != null) copy(keyFirst = token.index, keyLast = null)
            else copy(keyLast = token.index)
        SelectionMode.VARIABLE -> if (variableFirst == null || variableLast != null)
            copy(variableFirst = token.index, variableLast = null) else copy(variableLast = token.index)
    }
}

internal fun TeachEditor.clearMark(mark: SelectionMode) = when (mark) {
    SelectionMode.KEY -> copy(keyFirst = null, keyLast = null)
    SelectionMode.VARIABLE -> copy(variableFirst = null, variableLast = null)
}

internal fun initialMarks(template: NotificationTemplate, example: NotificationRecord): TeachStructureUiState {
    val tokens = wordTokens(example.text)
    val marks = requireNotNull(NotificationTemplateMatcher.marks(template, example.text))
    fun first(range: IntRange) = tokens.firstOrNull { rangesOverlap(it.range, range) }?.index
    fun last(range: IntRange) = tokens.lastOrNull { rangesOverlap(it.range, range) }?.index
    return TeachStructureUiState(
        isLoading = false, record = example, tokens = tokens,
        amounts = NotificationAmountRecognizer.findAll(example.text).map { it.range },
        editor = TeachEditor(keyFirst = first(marks.key), keyLast = last(marks.key),
            variableFirst = first(marks.variable), variableLast = last(marks.variable), amountStart = marks.amount.first),
    )
}

internal fun TeachStructureUiState.revisedTemplate(
    initial: TeachStructureUiState, original: NotificationTemplate,
): NotificationTemplate? {
    if (keyRange == initial.keyRange && variableRange == initial.variableRange && amountRange == initial.amountRange)
        return original
    val key = keyRange ?: return null
    val variable = variableRange ?: return null
    return try {
        NotificationTemplateBuilder.build(requireNotNull(record).text, key, variable, amountRange)
    } catch (_: IllegalArgumentException) {
        null
    }
}

private data class Session(val revision: TemplateRevision, val example: NotificationRecord)

@Composable
internal fun RemarkButton(managed: ManagedStructure, rule: NotificationRule?, viewModel: StructuresViewModel) {
    val id = managed.structure.id
    val records by remember(id) { viewModel.structureRecords(id) }.collectAsStateWithLifecycle(initialValue = null)
    val available = remember(managed, records, rule) {
        val revision = TemplateRevision(managed.structure, managed.rules, records.orEmpty())
        revision.example(rule)?.let { Session(revision, it) }
    }
    var session by remember(id, rule?.id) { mutableStateOf<Session?>(null) }
    Column {
        TextButton(onClick = { session = available }, enabled = available != null) {
            Text(stringResource(R.string.auto_remark))
        }
        if (records != null && available == null) Text(stringResource(R.string.auto_no_example))
    }
    session?.let { current ->
        RemarkDialog(current, rule != null, viewModel) { session = null }
    }
}

@Composable
private fun RemarkDialog(session: Session, fromRule: Boolean, viewModel: StructuresViewModel, close: () -> Unit) {
    val (revision, example) = session
    val original = revision.structure.template
    val initial = remember(session) { initialMarks(original, example) }
    var editor by remember { mutableStateOf(initial.editor) }
    val state = initial.copy(editor = editor)
    val template = remember(editor) { state.revisedTemplate(initial, original) }
    val effect by key(template) {
        produceState<TemplateEffect?>(null) {
            if (template != null) value = withContext(Dispatchers.Default) { revision.effect(example.id, template) }
        }
    }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val dismiss = { if (!saving) close() }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                SecondaryTopBar(stringResource(R.string.auto_remark), dismiss)
                LazyColumn(contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 88.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (fromRule) item { Text(stringResource(R.string.auto_shared_pattern)) }
                    item {
                        WordSelector(state, { editor = editor.copy(mode = it) },
                            { editor = editor.selectToken(state.tokens[it], state.amounts) },
                            { editor = editor.clearMark(it) })
                    }
                    item {
                        SectionCard(title = stringResource(R.string.auto_preview)) {
                            val preview = effect
                            val error = when {
                                state.keyRange == null || state.variableRange == null -> R.string.auto_preview_waiting
                                template == null || preview?.problem == RevisionProblem.EXAMPLE -> R.string.auto_example_error
                                preview?.problem == RevisionProblem.SPLIT -> R.string.auto_split
                                preview?.problem == RevisionProblem.COLLISION -> R.string.auto_collision
                                else -> null
                            }
                            if (error != null) Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                            if (preview != null) {
                                NotificationTemplateMatcher.match(preview.template, example.text)?.let {
                                    Text(it.variableText)
                                    Text(MoneyMath.format(it.amount.amountMinor, it.amount.currency))
                                }
                                Text(stringResource(R.string.auto_recognized, preview.variables.size, revision.records.size))
                                revision.rules.forEach { rule ->
                                    preview.renames[rule.id]?.let {
                                        Text(stringResource(R.string.auto_rename, rule.variableDisplay, it))
                                    }
                                }
                            }
                        }
                    }
                    if (failed) item { Text(stringResource(R.string.auto_revision_failed), color = MaterialTheme.colorScheme.error) }
                    item {
                        Button(enabled = !saving && effect != null && effect?.problem == null, onClick = {
                            val approved = effect ?: return@Button
                            saving = true
                            scope.launch {
                                runCatching { viewModel.saveTemplate(revision, example.id, approved.template) }
                                    .onSuccess { close() }.onFailure { failed = true }
                                saving = false
                            }
                        }) { Text(stringResource(R.string.common_save)) }
                    }
                }
            }
        }
    }
}
