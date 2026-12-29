package com.mipatrimonio.app.ui.movements

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.NotificationRepository
import com.mipatrimonio.app.domain.calc.BalanceCalculator
import com.mipatrimonio.app.domain.calc.TransactionGroups
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.MoneyMath
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.model.Transfer
import java.math.RoundingMode
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class EntryKind { EXPENSE, INCOME, TRANSFER }

data class EntryFormValues(
    val kind: EntryKind = EntryKind.EXPENSE,
    val amount: String = "",
    val destinationAmount: String = "",
    val accountId: String? = null,
    val destinationAccountId: String? = null,
    val categoryId: String? = null,
    val date: LocalDate = LocalDate.now(),
    val title: String = "",
    val comment: String = "",
    val merchant: String = "",
)

enum class EntryFormError {
    INVALID_AMOUNT,
    ACCOUNT_REQUIRED,
    ACCOUNTS_MUST_DIFFER,
    DESTINATION_AMOUNT_REQUIRED,
    AMOUNTS_MUST_MATCH,
}

enum class EntrySavedEvent { CLOSE, ADD_ANOTHER }

data class OriginalNotificationUi(
    val text: String,
    val structureName: String?,
    val ruleName: String?,
    val usesStructureDefaults: Boolean = false,
    val configurableRecordId: String? = null,
)

data class EntryFormUiState(
    val isLoading: Boolean = true,
    val isEditing: Boolean = false,
    val notFound: Boolean = false,
    val accounts: List<Account> = emptyList(),
    val categories: List<Category> = emptyList(),
    val frequentCategories: List<Category> = emptyList(),
    val values: EntryFormValues = EntryFormValues(),
    val isSaving: Boolean = false,
    val isDirty: Boolean = false,
    val error: EntryFormError? = null,
    val saveFailed: Boolean = false,
    val originalNotification: OriginalNotificationUi? = null,
    val groupChildCount: Int = 0,
    val groupNetMinor: Long? = null,
    val groupCurrency: String? = null,
    val groupParentTitle: String? = null,
) {
    val activeAccounts: List<Account> get() = accounts.filter { !it.archived && it.useInApp }
    val selectedAccount: Account? get() = activeAccounts.find { it.id == values.accountId }
    val selectedDestinationAccount: Account? get() = activeAccounts.find { it.id == values.destinationAccountId }
    val selectedCategory: Category? get() = categories.find { it.id == values.categoryId }
    val selectedCategoryIsArchived: Boolean get() = selectedCategory?.archived == true
    val hasData: Boolean
        get() = values.amount.isNotBlank() || values.destinationAmount.isNotBlank() ||
            values.categoryId != null || values.title.isNotBlank() || values.comment.isNotBlank() ||
            values.merchant.isNotBlank()
    val availableCategories: List<Category>
        get() = categories.filterNot(Category::archived)
    val destinationAccounts: List<Account>
        get() = activeAccounts.filter { it.id != values.accountId }
    val isCrossCurrency: Boolean
        get() = selectedAccount?.currency != null &&
            selectedDestinationAccount?.currency != null &&
            selectedAccount?.currency != selectedDestinationAccount?.currency
    val exchangeRate: String?
        get() {
            if (!isCrossCurrency) return null
            val source = MoneyMath.parse(values.amount)?.takeIf { it.signum() > 0 } ?: return null
            val destination = MoneyMath.parse(values.destinationAmount)?.takeIf { it.signum() > 0 } ?: return null
            return destination.divide(source, MoneyMath.CONTEXT)
                .setScale(6, RoundingMode.HALF_EVEN)
                .stripTrailingZeros()
                .toPlainString()
        }
}

class EntryFormViewModel(
    private val ledger: LedgerRepository,
    private val entryId: String?,
    private val today: () -> LocalDate = LocalDate::now,
    private val clock: () -> Long = System::currentTimeMillis,
    private val notifications: NotificationRepository? = null,
) : ViewModel() {
    private data class SourceData(
        val accounts: List<Account>,
        val categories: List<Category>,
        val transactions: List<Transaction>,
        val transfers: List<Transfer>,
    ) {
        fun contains(id: String) = transactions.any { it.id == id } || transfers.any { it.id == id }
    }

    private val sourceData: StateFlow<SourceData?> = combine(
        ledger.accounts,
        ledger.categories,
        ledger.transactions,
        ledger.transfers,
    ) { accounts, categories, transactions, transfers ->
        SourceData(accounts, categories, transactions, transfers)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val values = MutableStateFlow<EntryFormValues?>(null)
    private val initialValues = MutableStateFlow<EntryFormValues?>(null)
    private val initialized = MutableStateFlow(false)
    private val isSaving = MutableStateFlow(false)
    private val formError = MutableStateFlow<EntryFormError?>(null)
    private val saveFailed = MutableStateFlow(false)
    private val originalNotificationState = MutableStateFlow<OriginalNotificationUi?>(null)
    private var originalTransaction: Transaction? = null
    private var originalTransfer: Transfer? = null

    private val savedChannel = Channel<EntrySavedEvent>(Channel.BUFFERED)
    val saved = savedChannel.receiveAsFlow()

    init {
        viewModelScope.launch {
            val data = sourceData.filterNotNull().first()
            originalTransaction = entryId?.let { id -> data.transactions.find { it.id == id } }
            originalTransfer = if (originalTransaction == null) {
                entryId?.let { id -> data.transfers.find { it.id == id } }
            } else {
                null
            }
            notifications?.let { notificationRepository ->
                runCatching {
                    val linked = originalTransaction?.let { notificationRepository.recordForTransaction(it.id) }
                        ?: originalTransfer?.let { notificationRepository.recordForTransfer(it.id) }
                    linked?.let { record ->
                        val structure = notificationRepository.structures.first().find { it.id == record.structureId }
                        val rule = structure?.let { value -> notificationRepository.rules(value.id).first().find { it.id == record.ruleId } }
                        val usesStructureDefaults = record.status == com.mipatrimonio.app.domain.notifications.NotificationRecordStatus.AUTOMATIZADA &&
                            record.ruleId == null && record.structureId != null && record.variableText != null && record.transactionId != null
                        val hasEnabledRule = if (usesStructureDefaults && structure != null) {
                            notificationRepository.hasEnabledRule(structure.id, requireNotNull(record.variableText))
                        } else false
                        OriginalNotificationUi(
                            text = record.text,
                            structureName = structure?.name,
                            ruleName = rule?.variableDisplay,
                            usesStructureDefaults = usesStructureDefaults,
                            configurableRecordId = record.id.takeIf { usesStructureDefaults && !hasEnabledRule },
                        )
                    }
                }.getOrNull()?.let { originalNotificationState.value = it }
            }
            val initial = originalTransaction?.toFormValues()
                ?: originalTransfer?.toFormValues(data.accounts)
                ?: newEntryValues(data)
            values.value = initial
            initialValues.value = initial
            initialized.value = true
            if (entryId != null && data.contains(entryId)) {
                // Al poner cuenta a su regla, el apunte pasa a ser una transferencia: este formulario ya no edita nada.
                sourceData.filterNotNull().first { !it.contains(entryId) }
                savedChannel.send(EntrySavedEvent.CLOSE)
            }
        }
    }

    val uiState: StateFlow<EntryFormUiState> = combine(
        sourceData,
        values,
        initialValues,
        initialized,
        combine(originalNotificationState, isSaving, formError, saveFailed) { original, saving, validation, failed ->
            original to Triple(saving, validation, failed)
        },
    ) { data, currentValues, initial, isInitialized, presentation ->
        val originalNotification = presentation.first
        val status = presentation.second
        val transaction = originalTransaction
        val groupChildren = transaction?.let { parent ->
            data?.transactions.orEmpty().filter { it.groupParentId == parent.id }
        }.orEmpty()
        val groupParent = transaction?.groupParentId?.let { parentId ->
            data?.transactions.orEmpty().find { it.id == parentId }
        }
        EntryFormUiState(
            isLoading = data == null || currentValues == null || !isInitialized,
            isEditing = entryId != null,
            notFound = isInitialized && entryId != null && data != null && !data.contains(entryId),
            accounts = data?.accounts.orEmpty(),
            categories = data?.categories.orEmpty(),
            frequentCategories = if (data == null || currentValues == null) {
                emptyList()
            } else {
                frequentCategories(data, currentValues.kind)
            },
            values = currentValues ?: EntryFormValues(date = today()),
            isSaving = status.first,
            isDirty = currentValues != null && initial != null && currentValues != initial,
            error = status.second,
            saveFailed = status.third,
            originalNotification = originalNotification,
            groupChildCount = groupChildren.size,
            groupNetMinor = transaction?.takeIf { groupChildren.isNotEmpty() }
                ?.let { TransactionGroups.netAmountMinor(it, groupChildren) },
            groupCurrency = transaction?.currency,
            groupParentTitle = groupParent?.description?.ifBlank { groupParent.merchant },
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = EntryFormUiState(isEditing = entryId != null),
    )

    fun setKind(kind: EntryKind) {
        if (entryId != null) {
            // Al editar solo se alterna gasto/ingreso: pasar a transferencia cambiaría de tabla y rompería el enlace con la notificación.
            if (kind != EntryKind.TRANSFER) updateValues { current -> if (current.kind == EntryKind.TRANSFER) current else current.copy(kind = kind) }
            return
        }
        val accounts = sourceData.value?.accounts.orEmpty()
        updateValues { current ->
            val sourceId = current.accountId
            val destinationId = current.destinationAccountId
                ?.takeIf { it != sourceId && accounts.any { account -> account.id == it && !account.archived && account.useInApp } }
                ?: accounts.firstOrNull { !it.archived && it.useInApp && it.id != sourceId }?.id
            current.copy(
                kind = kind,
                destinationAccountId = if (kind == EntryKind.TRANSFER) destinationId else current.destinationAccountId,
                destinationAmount = if (kind == EntryKind.TRANSFER && accounts.sameCurrency(sourceId, destinationId)) {
                    current.amount
                } else {
                    current.destinationAmount
                },
            )
        }
    }

    fun setAmount(amount: String) {
        val accounts = sourceData.value?.accounts.orEmpty()
        updateValues { current ->
            current.copy(
                amount = amount,
                destinationAmount = if (
                    current.kind == EntryKind.TRANSFER &&
                    accounts.sameCurrency(current.accountId, current.destinationAccountId)
                ) amount else current.destinationAmount,
            )
        }
    }

    fun setDestinationAmount(amount: String) = updateValues { it.copy(destinationAmount = amount) }
    fun setAccount(accountId: String?) {
        val accounts = sourceData.value?.accounts.orEmpty()
        updateValues { current ->
            val destinationId = current.destinationAccountId
                ?.takeIf { it != accountId }
                ?: accounts.firstOrNull { !it.archived && it.useInApp && it.id != accountId }?.id
            current.copy(
                accountId = accountId,
                destinationAccountId = destinationId,
                destinationAmount = if (accounts.sameCurrency(accountId, destinationId)) {
                    current.amount
                } else {
                    current.destinationAmount
                },
            )
        }
    }

    fun setDestinationAccount(accountId: String?) {
        val accounts = sourceData.value?.accounts.orEmpty()
        updateValues { current ->
            current.copy(
                destinationAccountId = accountId,
                destinationAmount = if (accounts.sameCurrency(current.accountId, accountId)) {
                    current.amount
                } else {
                    current.destinationAmount
                },
            )
        }
    }

    fun swapAccounts() = updateValues { current ->
        current.copy(
            accountId = current.destinationAccountId,
            destinationAccountId = current.accountId,
            amount = current.destinationAmount,
            destinationAmount = current.amount,
        )
    }

    fun setCategory(categoryId: String?) = updateValues { current ->
        val category = sourceData.value?.categories?.find { it.id == categoryId }
        val validId = category?.id?.takeIf { !category.archived }
        current.copy(categoryId = validId)
    }
    fun setDate(date: LocalDate) = updateValues { it.copy(date = date) }
    fun setTitle(title: String) = updateValues { it.copy(title = title) }
    fun setComment(comment: String) = updateValues { it.copy(comment = comment) }
    fun setMerchant(merchant: String) = updateValues { it.copy(merchant = merchant) }

    fun clear() {
        val data = sourceData.value ?: return
        val reset = newEntryValues(data, kind = values.value?.kind ?: EntryKind.EXPENSE)
        values.value = reset
        clearErrors()
    }

    fun save(addAnother: Boolean = false) {
        val current = values.value ?: return
        val data = sourceData.value ?: return
        when (current.kind) {
            EntryKind.EXPENSE, EntryKind.INCOME -> saveTransaction(current, data, addAnother)
            EntryKind.TRANSFER -> saveTransfer(current, data, addAnother)
        }
    }

    private fun saveTransaction(current: EntryFormValues, data: SourceData, addAnother: Boolean) {
        val account = current.accountId?.let { id -> data.accounts.find { it.id == id && !it.archived && it.useInApp } }
        if (account == null) return fail(EntryFormError.ACCOUNT_REQUIRED)
        val amountMinor = current.amount.toPositiveMinorOrNull(account.currency)
            ?: return fail(EntryFormError.INVALID_AMOUNT)
        persist(addAnother) {
            val previous = originalTransaction
            ledger.saveTransaction(
                Transaction(
                    id = previous?.id ?: UUID.randomUUID().toString(),
                    type = current.kind.transactionType ?: error("Tipo de transacción inválido"),
                    amountMinor = amountMinor,
                    currency = account.currency,
                    date = current.date,
                    accountId = account.id,
                    categoryId = current.categoryId,
                    description = current.title,
                    merchant = current.merchant,
                    notes = current.comment,
                    source = previous?.source ?: TransactionSource.MANUAL,
                    createdAt = previous?.createdAt ?: clock(),
                    updatedAt = clock(),
                    groupParentId = previous?.groupParentId,
                ),
            )
        }
    }

    private fun saveTransfer(current: EntryFormValues, data: SourceData, addAnother: Boolean) {
        val from = current.accountId?.let { id -> data.accounts.find { it.id == id && !it.archived && it.useInApp } }
        val to = current.destinationAccountId?.let { id -> data.accounts.find { it.id == id && !it.archived && it.useInApp } }
        if (from == null || to == null) return fail(EntryFormError.ACCOUNT_REQUIRED)
        if (from.id == to.id) return fail(EntryFormError.ACCOUNTS_MUST_DIFFER)
        val fromMinor = current.amount.toPositiveMinorOrNull(from.currency)
            ?: return fail(EntryFormError.INVALID_AMOUNT)
        val toMinor = current.destinationAmount.toPositiveMinorOrNull(to.currency)
            ?: return fail(EntryFormError.DESTINATION_AMOUNT_REQUIRED)
        if (BalanceCalculator.validateTransfer(from, to, fromMinor, toMinor) != null) {
            return fail(EntryFormError.AMOUNTS_MUST_MATCH)
        }
        persist(addAnother) {
            val previous = originalTransfer
            ledger.saveTransfer(
                Transfer(
                    id = previous?.id ?: UUID.randomUUID().toString(),
                    fromAccountId = from.id,
                    toAccountId = to.id,
                    fromAmountMinor = fromMinor,
                    toAmountMinor = toMinor,
                    date = current.date,
                    description = current.title,
                    createdAt = previous?.createdAt ?: clock(),
                    categoryId = current.categoryId,
                ),
            )
        }
    }

    private fun persist(addAnother: Boolean, save: suspend () -> Unit) {
        clearErrors()
        viewModelScope.launch {
            isSaving.value = true
            runCatching { save() }
                .onSuccess {
                    if (addAnother) resetAfterSave() else savedChannel.send(EntrySavedEvent.CLOSE)
                }
                .onFailure { saveFailed.value = true }
            isSaving.value = false
        }
    }

    private suspend fun resetAfterSave() {
        val current = values.value ?: return
        val reset = current.copy(
            amount = "",
            destinationAmount = "",
            categoryId = null,
            title = "",
            comment = "",
            merchant = "",
        )
        values.value = reset
        initialValues.value = reset
        savedChannel.send(EntrySavedEvent.ADD_ANOTHER)
    }

    private fun newEntryValues(data: SourceData, kind: EntryKind = EntryKind.EXPENSE): EntryFormValues {
        val activeAccounts = data.accounts.filter { !it.archived && it.useInApp }
        val lastAccountId = (
            data.transactions.map { it.createdAt to it.accountId } +
                data.transfers.map { it.createdAt to it.fromAccountId }
            ).filter { (_, id) -> activeAccounts.any { it.id == id } }
            .maxByOrNull { it.first }?.second
        val accountId = lastAccountId ?: activeAccounts.firstOrNull()?.id
        return EntryFormValues(
            kind = kind,
            accountId = accountId,
            destinationAccountId = activeAccounts.firstOrNull { it.id != accountId }?.id,
            date = today(),
        )
    }

    private fun frequentCategories(data: SourceData, kind: EntryKind): List<Category> {
        val transactionType = kind.transactionType ?: return emptyList()
        val activeById = data.categories
            .filterNot(Category::archived)
            .associateBy(Category::id)
        val cutoff = today().minusDays(89)
        return data.transactions
            .asSequence()
            .filter {
                it.type == transactionType && !it.date.isBefore(cutoff) &&
                    it.categoryId?.let(activeById::containsKey) == true
            }
            .groupingBy(Transaction::categoryId)
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String?, Int>> { it.value }.thenBy { activeById[it.key]?.name })
            .mapNotNull { activeById[it.key] }
    }

    private fun updateValues(transform: (EntryFormValues) -> EntryFormValues) {
        values.update { current -> current?.let(transform) }
        clearErrors()
    }

    private fun fail(error: EntryFormError) {
        formError.value = error
        saveFailed.value = false
    }

    private fun clearErrors() {
        formError.value = null
        saveFailed.value = false
    }
}

private val EntryKind.transactionType: TransactionType?
    get() = when (this) {
        EntryKind.EXPENSE -> TransactionType.GASTO
        EntryKind.INCOME -> TransactionType.INGRESO
        EntryKind.TRANSFER -> null
    }

private fun Transaction.toFormValues() = EntryFormValues(
    kind = if (type == TransactionType.GASTO) EntryKind.EXPENSE else EntryKind.INCOME,
    amount = MoneyMath.toInput(amountMinor, currency),
    accountId = accountId,
    categoryId = categoryId,
    date = date,
    title = description,
    comment = notes,
    merchant = merchant,
)

private fun Transfer.toFormValues(accounts: List<Account>) = EntryFormValues(
    kind = EntryKind.TRANSFER,
    amount = MoneyMath.toInput(fromAmountMinor, accounts.currencyOf(fromAccountId).orEmpty()),
    destinationAmount = MoneyMath.toInput(toAmountMinor, accounts.currencyOf(toAccountId).orEmpty()),
    accountId = fromAccountId,
    destinationAccountId = toAccountId,
    categoryId = categoryId,
    date = date,
    title = description,
)

private fun String.toPositiveMinorOrNull(currency: String): Long? = runCatching {
    MoneyMath.parse(this)?.let { MoneyMath.toMinor(it, currency) }?.takeIf { it > 0 }
}.getOrNull()

private fun List<Account>.currencyOf(accountId: String?): String? = find { it.id == accountId }?.currency

private fun List<Account>.sameCurrency(firstId: String?, secondId: String?): Boolean {
    val first = currencyOf(firstId) ?: return false
    return first == currencyOf(secondId)
}
