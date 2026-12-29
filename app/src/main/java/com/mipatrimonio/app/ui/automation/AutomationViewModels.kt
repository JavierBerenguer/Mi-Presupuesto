package com.mipatrimonio.app.ui.automation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.MerchantUsingStructureDefaults
import com.mipatrimonio.app.data.repository.NotificationRepository
import com.mipatrimonio.app.data.repository.SettingsRepository
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.notifications.NotificationAmountRecognizer
import com.mipatrimonio.app.domain.notifications.NotificationDefaults
import com.mipatrimonio.app.domain.notifications.NotificationDirection
import com.mipatrimonio.app.domain.notifications.NotificationPreview
import com.mipatrimonio.app.domain.notifications.NotificationRecord
import com.mipatrimonio.app.domain.notifications.NotificationRecordStatus
import com.mipatrimonio.app.domain.notifications.NotificationRule
import com.mipatrimonio.app.domain.notifications.NotificationRuleValues
import com.mipatrimonio.app.domain.notifications.NotificationStructure
import com.mipatrimonio.app.domain.notifications.NotificationTarget
import com.mipatrimonio.app.domain.notifications.NotificationTemplate
import com.mipatrimonio.app.domain.notifications.NotificationTemplateMatcher
import com.mipatrimonio.app.domain.notifications.acceptsProductType
import com.mipatrimonio.app.domain.notifications.isInvestment
import com.mipatrimonio.app.domain.notifications.kindFor
import com.mipatrimonio.app.domain.notifications.ProposalKind
import com.mipatrimonio.app.domain.notifications.AuthorizationRule
import com.mipatrimonio.app.domain.notifications.NotificationAccountMapping
import com.mipatrimonio.app.domain.notifications.TransferAccountProblem
import com.mipatrimonio.app.domain.notifications.acceptsNotification
import com.mipatrimonio.app.domain.notifications.selectAccount
import com.mipatrimonio.app.domain.notifications.transferAccountProblem
import java.time.Instant
import java.time.ZoneId
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class WordToken(val index: Int, val text: String, val range: IntRange)

enum class SelectionMode { KEY, VARIABLE }
enum class TeachValidationError { MISSING_KEY, MISSING_VARIABLE, OVERLAP, MISSING_NAME }

fun wordTokens(text: String): List<WordToken> = Regex("\\S+").findAll(text).mapIndexed { index, match ->
    WordToken(index, match.value, match.range)
}.toList()

fun selectedRange(tokens: List<WordToken>, first: Int?, last: Int?): IntRange? {
    if (first == null) return null
    val from = minOf(first, last ?: first)
    val to = maxOf(first, last ?: first)
    return tokens.getOrNull(from)?.range?.first?.let { start ->
        tokens.getOrNull(to)?.range?.last?.let { end -> start..end }
    }
}

fun rangesOverlap(first: IntRange?, second: IntRange?): Boolean =
    first != null && second != null && first.first <= second.last && second.first <= first.last

data class PendingAutomationUiState(
    val isLoading: Boolean = true,
    val records: List<NotificationRecord> = emptyList(),
    val structures: Map<String, NotificationStructure> = emptyMap(),
    val newMerchants: List<MerchantUsingStructureDefaults> = emptyList(),
    val alertsEnabled: Boolean = true,
    val errorMessage: String? = null,
    val archived: List<NotificationRecord> = emptyList(),
    val transferProblems: Map<String, TransferAccountProblem> = emptyMap(),
) {
    val count: Int get() = records.size
    val newMerchantCount: Int get() = newMerchants.size
}

class PendingAutomationViewModel(
    private val notifications: NotificationRepository,
    private val settings: SettingsRepository,
    ledger: LedgerRepository,
    private val cancelAlert: () -> Unit,
) : ViewModel() {
    private val error = MutableStateFlow<String?>(null)
    init {
        cancelAlert()
    }
    private val pending = combine(
        pendingRecords(notifications), accountSources(notifications, ledger),
    ) { records, sources ->
        val problems = mutableMapOf<String, TransferAccountProblem>()
        val linked = records.filter { it.status == NotificationRecordStatus.PENDIENTE_CUENTA && it.ruleId != null }
        linked.groupBy { it.structureId }.forEach { (structureId, rows) ->
            if (structureId != null) {
                val rules = notifications.rules(structureId).first().associateBy { it.id }
                for (record in rows) {
                    val id = rules[record.ruleId]?.transferAccountId ?: continue
                    // Si falla la propia cuenta de la notificación, el aviso es el de siempre.
                    val own = sources.selected(record)?.takeIf { it.acceptsNotification(record.currency) } ?: continue
                    transferAccountProblem(sources.accounts.find { it.id == id }, own.id, record.currency)
                        ?.let { problems[record.id] = it }
                }
            }
        }
        records to problems
    }
    val uiState: StateFlow<PendingAutomationUiState> = combine(
        pending, notifications.merchantsUsingStructureDefaults, settings.settings, error,
        notifications.structures,
    ) { (records, problems), merchants, currentSettings, message, structures ->
        PendingAutomationUiState(
            false,
            records.sortedByDescending(NotificationRecord::postedAt),
            structures.associateBy(NotificationStructure::id),
            merchants,
            currentSettings.pendingAutomationAlertsEnabled,
            message,
            transferProblems = problems,
        )
    }.combine(notifications.records(NotificationRecordStatus.ARCHIVADA)) { state, archived ->
        state.copy(archived = archived)
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PendingAutomationUiState())

    /** Al entrar o volver a la pantalla: puede haberse corregido la cuenta que dejaba algo pendiente. */
    fun reprocess() = runOperation { notifications.reprocessPending() }
    fun archive(id: String) = runOperation { notifications.archiveRecord(id) }
    fun restore(id: String) = runOperation { notifications.restoreArchivedRecord(id) }
    fun discard(id: String) = runOperation { notifications.discardRecord(id) }
    fun alwaysUseStructureDefaults(recordId: String) = runOperation {
        notifications.createRuleForRecord(recordId, NotificationRuleValues())
    }
    fun setAlertsEnabled(enabled: Boolean) = runOperation {
        settings.setPendingAutomationAlertsEnabled(enabled)
        if (!enabled) cancelAlert()
    }

    private fun runOperation(block: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching { block() }.onSuccess { error.value = null }.onFailure { error.value = it.message }
        }
    }
}

private fun pendingRecords(repository: NotificationRepository): Flow<List<NotificationRecord>> = combine(
    repository.records(NotificationRecordStatus.PENDIENTE_ESTRUCTURA),
    repository.records(NotificationRecordStatus.PENDIENTE_REGLA),
    repository.records(NotificationRecordStatus.PENDIENTE_CUENTA),
    repository.records(NotificationRecordStatus.PENDIENTE_SINCRONIZACION),
) { structure, rule, account, sync -> structure + rule + account + sync }

/** Productos que se pueden elegir para [target]. Las pantallas guardan los del dividendo (el conjunto más amplio) y filtran. */
internal fun selectableInvestmentProducts(
    products: List<SyncProductoEntity>,
    target: NotificationTarget = NotificationTarget.COMPRA,
    reinvestsDividend: Boolean = false,
): List<SyncProductoEntity> = products
    .filter {
        it.deletedAt == null && target.acceptsProductType(it.tipo) &&
            (!reinvestsDividend || NotificationTarget.COMPRA.acceptsProductType(it.tipo))
    }
    .sortedBy { it.nombre.lowercase() }

/** El importe que se usará: el que ha elegido la persona o, si no ha elegido ninguno, el primero. */
internal fun chosenAmountRange(amounts: List<IntRange>, amountStart: Int?): IntRange? =
    amounts.firstOrNull { it.first == amountStart } ?: amounts.firstOrNull()

enum class PurchaseAvailability { AVAILABLE, NO_SESSION, NO_PRODUCTS, PRODUCT_REQUIRED }
data class AutomationVisibleFields(val entryFields: Boolean, val productField: Boolean)

/** [proposed]: el sentido lo ha puesto la app al elegir Transferencia, porque el banco no escribe «+»; al salir, se deshace. */
data class DirectionChoice(val value: NotificationDirection, val proposed: Boolean = false) {
    fun forTarget(target: NotificationTarget): DirectionChoice = when {
        target == NotificationTarget.TRANSFERENCIA && value == NotificationDirection.SEGUN_SIGNO && !proposed ->
            DirectionChoice(NotificationDirection.INGRESO, proposed = true)
        target != NotificationTarget.TRANSFERENCIA && proposed -> DirectionChoice(NotificationDirection.SEGUN_SIGNO)
        else -> this
    }
}

private data class AccountSources(
    val accounts: List<Account>,
    val authorizations: List<AuthorizationRule>,
    val mappings: List<NotificationAccountMapping>,
) {
    fun authorization(record: NotificationRecord?) = authorizations.find { it.packageName == record?.packageName }

    fun selected(record: NotificationRecord?): Account? {
        val auth = authorization(record) ?: return null
        val selection = selectAccount(record?.text.orEmpty(), auth.accountId, auth.multiAccount,
            mappings.filter { it.packageName == auth.packageName })
        return accounts.find { it.id == selection.accountId }
    }
}

private fun accountSources(repository: NotificationRepository, ledger: LedgerRepository) = combine(
    ledger.accounts, repository.authorizationRules, repository.accountMappings,
) { accounts, authorizations, mappings -> AccountSources(accounts, authorizations, mappings) }

internal fun automationVisibleFields(target: NotificationTarget): AutomationVisibleFields =
    AutomationVisibleFields(
        entryFields = !target.isInvestment,
        productField = target.isInvestment,
    )

internal fun purchaseAvailability(
    target: NotificationTarget,
    hasSession: Boolean,
    products: List<SyncProductoEntity>,
    productId: String?,
    reinvestsDividend: Boolean = false,
): PurchaseAvailability = when {
    !target.isInvestment -> PurchaseAvailability.AVAILABLE
    !hasSession -> PurchaseAvailability.NO_SESSION
    selectableInvestmentProducts(products, target, reinvestsDividend).isEmpty() -> PurchaseAvailability.NO_PRODUCTS
    productId == null || selectableInvestmentProducts(products, target, reinvestsDividend).none { it.id == productId } -> PurchaseAvailability.PRODUCT_REQUIRED
    else -> PurchaseAvailability.AVAILABLE
}

private fun editableRecords(repository: NotificationRepository): Flow<List<NotificationRecord>> = combine(
    pendingRecords(repository),
    repository.records(NotificationRecordStatus.AUTOMATIZADA),
    repository.records(NotificationRecordStatus.CREADA_MANUAL),
) { pending, automated, manual -> pending + automated + manual }

data class TeachEditor(
    val mode: SelectionMode = SelectionMode.KEY,
    val keyFirst: Int? = null,
    val keyLast: Int? = null,
    val variableFirst: Int? = null,
    val variableLast: Int? = null,
    /** Inicio del importe elegido cuando la notificación trae varios; nulo = el primero. */
    val amountStart: Int? = null,
    val name: String = "",
    val direction: DirectionChoice = DirectionChoice(NotificationDirection.SEGUN_SIGNO),
    val defaults: NotificationDefaults = NotificationDefaults(),
    val ruleValues: NotificationRuleValues = NotificationRuleValues(),
    val target: NotificationTarget = NotificationTarget.APUNTE,
    val generatesRoundUp: Boolean = false,
    val isRoundUpInvestment: Boolean = false,
    val reinvestsDividend: Boolean = false,
)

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

data class TeachStructureUiState(
    val isLoading: Boolean = true,
    val record: NotificationRecord? = null,
    val tokens: List<WordToken> = emptyList(),
    val amounts: List<IntRange> = emptyList(),
    val editor: TeachEditor = TeachEditor(),
    val preview: NotificationPreview? = null,
    val account: Account? = null,
    val categories: List<Category> = emptyList(),
    val suggestedNames: List<String> = emptyList(),
    val validationError: TeachValidationError? = null,
    val errorMessage: String? = null,
    val savedAdditionalCount: Int? = null,
    val products: List<SyncProductoEntity> = emptyList(),
    val hasSyncSession: Boolean = false,
    val accounts: List<Account> = emptyList(),
    val multiAccount: Boolean = false,
) {
    val amountRange: IntRange? get() = chosenAmountRange(amounts, editor.amountStart)
    val hasSeveralAmounts: Boolean get() = amounts.size > 1
    val keyRange: IntRange? get() = selectedRange(tokens, editor.keyFirst, editor.keyLast)
    val variableRange: IntRange? get() = selectedRange(tokens, editor.variableFirst, editor.variableLast)
    val purchaseAvailability: PurchaseAvailability get() = purchaseAvailability(
        editor.target, hasSyncSession, products, editor.ruleValues.productId ?: editor.defaults.defaultProductId,
        editor.reinvestsDividend,
    )
    private val hasRequiredProduct: Boolean get() = !editor.target.isInvestment ||
        selectableInvestmentProducts(products, editor.target, editor.reinvestsDividend)
            .any { it.id == (editor.ruleValues.productId ?: editor.defaults.defaultProductId) }
    val canSave: Boolean get() = !isLoading && validationError == null && preview != null &&
        editor.name.isNotBlank() && hasRequiredProduct
    val date: LocalDate? get() = record?.let { Instant.ofEpochMilli(it.postedAt).atZone(ZoneId.systemDefault()).toLocalDate() }
}

class TeachStructureViewModel(
    private val recordId: String,
    private val notifications: NotificationRepository,
    ledger: LedgerRepository,
    private val sync: SyncRepository? = null,
) : ViewModel() {
    private val editor = MutableStateFlow(TeachEditor())
    private val preview = MutableStateFlow<NotificationPreview?>(null)
    private val error = MutableStateFlow<String?>(null)
    private val savedCount = MutableStateFlow<Int?>(null)
    private val hasSyncSession = MutableStateFlow(false)

    private data class Sources(
        val record: NotificationRecord?, val accounts: AccountSources, val categories: List<Category>,
        val structures: List<NotificationStructure>,
    )

    private val sources = combine(
        editableRecords(notifications), accountSources(notifications, ledger), ledger.categories, notifications.structures,
    ) { records, accounts, categories, structures ->
        val record = records.find { it.id == recordId }
        Sources(record, accounts, categories, structures)
    }
    private val sourcesWithProducts = combine(sources, sync?.productos ?: flowOf(emptyList())) { source, products ->
        source to selectableInvestmentProducts(products, NotificationTarget.DIVIDENDO)
    }

    init {
        viewModelScope.launch { hasSyncSession.value = runCatching { sync?.canRecordInvestments() == true }.getOrDefault(false) }
    }

    private val editorWithSession = combine(editor, hasSyncSession) { edit, session -> edit to session }
    val uiState: StateFlow<TeachStructureUiState> = combine(
        sourcesWithProducts, editorWithSession, preview, error, savedCount,
    ) { (source, products), (edit, session), currentPreview, message, automated ->
        val tokens = wordTokens(source.record?.text.orEmpty())
        val key = selectedRange(tokens, edit.keyFirst, edit.keyLast)
        val variable = selectedRange(tokens, edit.variableFirst, edit.variableLast)
        TeachStructureUiState(
            isLoading = source.record == null,
            record = source.record,
            tokens = tokens,
            amounts = source.record?.text?.let { text -> NotificationAmountRecognizer.findAll(text).map { it.range } }.orEmpty(),
            editor = edit,
            preview = currentPreview,
            account = source.accounts.selected(source.record),
            accounts = source.accounts.accounts,
            multiAccount = source.accounts.authorization(source.record)?.multiAccount == true,
            categories = source.categories,
            suggestedNames = source.structures.map(NotificationStructure::name).distinct().sorted(),
            validationError = validateSelection(key, variable, edit.name),
            errorMessage = message,
            savedAdditionalCount = automated,
            products = products,
            hasSyncSession = session,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TeachStructureUiState())

    fun selectMode(value: SelectionMode) = editor.update { it.copy(mode = value) }
    fun selectWord(index: Int) {
        val state = uiState.value
        val token = state.tokens.getOrNull(index) ?: return
        editor.update { it.selectToken(token, state.amounts) }
        refreshPreview(editor.value)
    }

    fun clearSelection(mode: SelectionMode) {
        editor.update { it.clearMark(mode) }
        preview.value = null
    }
    fun setName(value: String) { editor.update { it.copy(name = value) }; refreshPreview(editor.value) }
    fun setDirection(value: NotificationDirection) { editor.update { it.copy(direction = DirectionChoice(value)) }; refreshPreview(editor.value) }
    fun setDefaults(value: NotificationDefaults) { editor.update { it.copy(defaults = value) }; refreshPreview(editor.value) }
    fun setRuleValues(value: NotificationRuleValues) { editor.update { it.copy(ruleValues = value) }; refreshPreview(editor.value) }
    fun setTarget(value: NotificationTarget) {
        editor.update { if (it.target == value) it else it.copy(target = value, direction = it.direction.forTarget(value)) }
        refreshPreview(editor.value)
    }
    fun setGeneratesRoundUp(value: Boolean) { editor.update { it.copy(generatesRoundUp = value) } }
    fun setIsRoundUpInvestment(value: Boolean) { editor.update { it.copy(isRoundUpInvestment = value) } }
    fun setReinvestsDividend(value: Boolean) { editor.update { it.copy(reinvestsDividend = value) } }

    fun save() {
        val state = uiState.value
        val key = state.keyRange ?: return
        val variable = state.variableRange ?: return
        if (!state.canSave) return
        viewModelScope.launch {
            val result = runCatching {
                val before = notifications.records(NotificationRecordStatus.AUTOMATIZADA).first().size
                notifications.createStructureFromRecord(recordId, state.editor.name, key, variable, state.editor.direction.value,
                    state.editor.defaults, state.editor.ruleValues, state.editor.target,
                    state.editor.generatesRoundUp, state.editor.isRoundUpInvestment,
                    state.editor.reinvestsDividend, state.amountRange)
                val after = notifications.records(NotificationRecordStatus.AUTOMATIZADA).first().size
                (after - before - 1).coerceAtLeast(0)
            }
            result.onSuccess { savedCount.value = it; error.value = null }
                .onFailure { error.value = it.message }
        }
    }

    private fun refreshPreview(edit: TeachEditor) {
        val state = uiState.value
        val key = selectedRange(state.tokens, edit.keyFirst, edit.keyLast) ?: run { preview.value = null; return }
        val variable = selectedRange(state.tokens, edit.variableFirst, edit.variableLast) ?: run { preview.value = null; return }
        if (validateSelection(key, variable, edit.name) != null) { preview.value = null; return }
        viewModelScope.launch {
            val amount = chosenAmountRange(state.amounts, edit.amountStart)
            runCatching { notifications.previewFromRecord(recordId, key, variable, edit.direction.value, edit.defaults, edit.ruleValues, edit.target, amount) }
                .onSuccess { preview.value = it; error.value = null }
                .onFailure { preview.value = null; error.value = it.message }
        }
    }
}

private fun validateSelection(key: IntRange?, variable: IntRange?, name: String): TeachValidationError? = when {
    key == null -> TeachValidationError.MISSING_KEY
    variable == null -> TeachValidationError.MISSING_VARIABLE
    rangesOverlap(key, variable) -> TeachValidationError.OVERLAP
    name.isBlank() -> TeachValidationError.MISSING_NAME
    else -> null
}

data class ConfigureRuleUiState(
    val isLoading: Boolean = true,
    val record: NotificationRecord? = null,
    val structure: NotificationStructure? = null,
    val values: NotificationRuleValues = NotificationRuleValues(),
    val preview: NotificationPreview? = null,
    val account: Account? = null,
    val categories: List<Category> = emptyList(),
    val errorMessage: String? = null,
    val savedAdditionalCount: Int? = null,
    val products: List<SyncProductoEntity> = emptyList(),
    val hasSyncSession: Boolean = false,
    val accounts: List<Account> = emptyList(),
) {
    /** Se ha guardado la cuenta, pero el apunte de partida se editó o no encaja y sigue siendo un apunte. */
    val entryNotConverted: Boolean get() = savedAdditionalCount != null && record?.transactionId != null &&
        structure?.target == NotificationTarget.TRANSFERENCIA && values.transferAccountId != null
    val purchaseAvailability: PurchaseAvailability get() = purchaseAvailability(
        structure?.target ?: NotificationTarget.APUNTE,
        hasSyncSession,
        products,
        values.productId ?: structure?.defaultProductId,
        structure?.reinvestsDividend == true,
    )
    val canSave: Boolean get() {
        if (isLoading) return false
        val current = structure ?: return true
        if (!current.target.isInvestment) return true
        val productId = values.productId ?: current.defaultProductId
        return selectableInvestmentProducts(products, current.target, current.reinvestsDividend).any { it.id == productId }
    }
}

class ConfigureRuleViewModel(
    private val recordId: String,
    private val notifications: NotificationRepository,
    ledger: LedgerRepository,
    private val sync: SyncRepository? = null,
) : ViewModel() {
    private val values = MutableStateFlow<NotificationRuleValues?>(null)
    private val error = MutableStateFlow<String?>(null)
    private val savedCount = MutableStateFlow<Int?>(null)
    private val hasSyncSession = MutableStateFlow(false)
    private data class Sources(
        val records: List<NotificationRecord>,
        val structures: List<NotificationStructure>,
        val accounts: AccountSources,
        val categories: List<Category>,
        val initialValues: NotificationRuleValues,
    )
    private val sources = combine(
        editableRecords(notifications), notifications.structures, accountSources(notifications, ledger), ledger.categories,
    ) { records, structures, accounts, categories ->
        val record = records.find { it.id == recordId }
        val rule = record?.structureId?.takeIf { record.ruleId != null && record.status == NotificationRecordStatus.PENDIENTE_CUENTA }
            ?.let { notifications.rules(it).first().find { rule -> rule.id == record.ruleId } }
        Sources(records, structures, accounts, categories, rule?.editableValues() ?: NotificationRuleValues())
    }
    private val sourcesWithProducts = combine(sources, sync?.productos ?: flowOf(emptyList())) { source, products ->
        source to products
    }
    init {
        viewModelScope.launch { hasSyncSession.value = runCatching { sync?.canRecordInvestments() == true }.getOrDefault(false) }
    }
    private val valuesWithSession = combine(values, hasSyncSession) { current, session -> current to session }
    val uiState: StateFlow<ConfigureRuleUiState> = combine(
        sourcesWithProducts, valuesWithSession, error, savedCount,
    ) { (source, rawProducts), (edited, session), message, count ->
        val current = edited ?: source.initialValues
        val products = selectableInvestmentProducts(rawProducts, NotificationTarget.DIVIDENDO)
        val record = source.records.find { it.id == recordId }
        val structure = source.structures.find { it.id == record?.structureId }
        val amount = record?.amountMinor
        val currency = record?.currency
        val variable = record?.variableText
        val result = if (structure != null && amount != null && currency != null && variable != null) NotificationPreview(
            structure.template, variable, amount, currency,
            (NotificationTemplateMatcher.match(structure.template, record.text)?.amount
                ?: NotificationAmountRecognizer.first(record.text))
                ?.let { structure.direction.kindFor(it) } ?: ProposalKind.GASTO,
            current.title?.takeIf(String::isNotBlank) ?: structure.defaultTitle?.takeIf(String::isNotBlank) ?: variable,
            current.detail?.takeIf(String::isNotBlank) ?: structure.defaultDetail.orEmpty(),
            current.categoryId ?: structure.defaultCategoryId,
            structure.target, current.productId ?: structure.defaultProductId,
        ) else null
        ConfigureRuleUiState(record == null, record, structure, current, result, source.accounts.selected(record),
            source.categories, message, count, products, session, source.accounts.accounts)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConfigureRuleUiState())

    fun setValues(value: NotificationRuleValues) { values.value = value }
    fun save() {
        viewModelScope.launch {
            runCatching {
                val before = notifications.records(NotificationRecordStatus.AUTOMATIZADA).first().size
                notifications.createRuleForRecord(recordId, values.value ?: uiState.value.values)
                val after = notifications.records(NotificationRecordStatus.AUTOMATIZADA).first().size
                (after - before - 1).coerceAtLeast(0)
            }.onSuccess { savedCount.value = it; error.value = null }.onFailure { error.value = it.message }
        }
    }
}

internal fun NotificationRule.editableValues() =
    NotificationRuleValues(title, detail, categoryId, productId, transferAccountId)

data class StructureGroup(val packageName: String, val structures: List<ManagedStructure>)
data class ManagedStructure(val structure: NotificationStructure, val rules: List<NotificationRule>)
data class StructuresUiState(
    val isLoading: Boolean = true,
    val groups: List<StructureGroup> = emptyList(),
    val categories: List<Category> = emptyList(),
    val errorMessage: String? = null,
    val products: List<SyncProductoEntity> = emptyList(),
    val accounts: List<Account> = emptyList(),
)

class StructuresViewModel(
    private val notifications: NotificationRepository,
    ledger: LedgerRepository,
    sync: SyncRepository? = null,
) : ViewModel() {
    private val error = MutableStateFlow<String?>(null)
    private val managed = notifications.structures.flatMapLatest { structures ->
        if (structures.isEmpty()) flowOf(emptyList())
        else combine(structures.map { structure -> notifications.rules(structure.id) }) { rules ->
            structures.mapIndexed { index, structure -> ManagedStructure(structure, rules[index]) }
        }
    }
    val uiState: StateFlow<StructuresUiState> = combine(
        managed, ledger.categories, sync?.productos ?: flowOf(emptyList()), error, ledger.accounts,
    ) { values, categories, products, message, accounts ->
        StructuresUiState(false, values.groupBy { it.structure.packageName }.map { StructureGroup(it.key, it.value) },
            categories, message, selectableInvestmentProducts(products, NotificationTarget.DIVIDENDO), accounts)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StructuresUiState())

    fun structureRecords(id: String) = notifications.structureRecords(id)

    fun saveTemplate(
        structureId: String, exampleId: String, template: NotificationTemplate, renames: Map<String, String>,
        done: (Boolean) -> Unit,
    ) {
        viewModelScope.launch {
            val result = runCatching { notifications.saveTemplate(structureId, exampleId, template, renames) }
            done(result.isSuccess)
        }
    }

    fun saveStructure(value: NotificationStructure) = operate { notifications.saveStructure(value) }
    fun setStructureEnabled(id: String, enabled: Boolean) = operate { notifications.setStructureEnabled(id, enabled) }
    fun deleteStructure(id: String) = operate { notifications.deleteStructure(id) }
    fun saveRule(value: NotificationRule) = operate { notifications.saveRule(value) }
    fun setRuleEnabled(id: String, enabled: Boolean) = operate { notifications.setRuleEnabled(id, enabled) }
    fun deleteRule(id: String) = operate { notifications.deleteRule(id) }

    private fun operate(action: suspend () -> Unit) {
        viewModelScope.launch { runCatching { action() }.onSuccess { error.value = null }.onFailure { error.value = it.message } }
    }
}
