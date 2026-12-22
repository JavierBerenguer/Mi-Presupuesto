package com.mipatrimonio.app.data.db

import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountBalanceRecord
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.model.Budget
import com.mipatrimonio.app.domain.model.BudgetCategoryRule
import com.mipatrimonio.app.domain.model.BudgetPeriod
import com.mipatrimonio.app.domain.model.Category
import com.mipatrimonio.app.domain.model.RecurringKind
import com.mipatrimonio.app.domain.model.RecurringPeriodUnit
import com.mipatrimonio.app.domain.model.RecurringRule
import com.mipatrimonio.app.domain.model.ReminderOption
import com.mipatrimonio.app.domain.model.Transaction
import com.mipatrimonio.app.domain.model.TransactionSource
import com.mipatrimonio.app.domain.model.TransactionType
import com.mipatrimonio.app.domain.model.Transfer
import java.time.LocalDate

fun AccountEntity.toDomain() = Account(
    id, name, AccountType.valueOf(type), currency, initialBalanceMinor, archived, createdAt,
    shortName, institution, color, liquidity, useInApp, roundUpMultiplier, roundUpSettledAt,
    roundUpLastEstimatedMinor, roundUpLastRealMinor,
    shareBasisPoints,
)
fun Account.toEntity(updatedAt: Long, remoteUpdatedAt: String? = null, deletedAt: Long? = null) = AccountEntity(
    id, name, type.name, currency, initialBalanceMinor, archived, createdAt, updatedAt,
    shortName, institution, color, liquidity, useInApp, remoteUpdatedAt, deletedAt,
    roundUpMultiplier, roundUpSettledAt, roundUpLastEstimatedMinor, roundUpLastRealMinor,
    shareBasisPoints,
)

fun AccountBalanceEntity.toDomain() = AccountBalanceRecord(
    id, accountId, LocalDate.ofEpochDay(epochDay), balanceMinor, updatedAt, deletedAt,
)
fun AccountBalanceRecord.toEntity(remoteUpdatedAt: String? = null) = AccountBalanceEntity(
    id, accountId, date.toEpochDay(), balanceMinor, updatedAt, deletedAt, remoteUpdatedAt,
)

fun CategoryEntity.toDomain() = Category(
    id, name, parentId, colorArgb, archived, icon,
    investmentKind?.let { value -> runCatching { enumValueOf<com.mipatrimonio.app.domain.model.InvestmentKind>(value) }.getOrNull() },
)
fun Category.toEntity(sortOrder: Int = 0, updatedAt: Long = 0) = CategoryEntity(
    id, name, "GASTO", parentId, colorArgb, archived, sortOrder, icon, investmentKind?.name,
    deletedAt = null, updatedAt = updatedAt,
)

fun TransactionEntity.toDomain() = Transaction(
    id, TransactionType.valueOf(type), amountMinor, currency, LocalDate.ofEpochDay(epochDay), accountId, categoryId,
    description, merchant, notes, TransactionSource.valueOf(source), createdAt, updatedAt, groupParentId,
)

fun Transaction.toEntity() = TransactionEntity(
    id, type.name, amountMinor, currency, date.toEpochDay(), accountId, categoryId,
    description, merchant, notes, source.name, createdAt, updatedAt, groupParentId,
)

fun TransferEntity.toDomain() = Transfer(
    id, fromAccountId, toAccountId, fromAmountMinor, toAmountMinor, LocalDate.ofEpochDay(epochDay), description, createdAt,
    categoryId,
)

fun Transfer.toEntity(updatedAt: Long) = TransferEntity(
    id, fromAccountId, toAccountId, fromAmountMinor, toAmountMinor, date.toEpochDay(), description, createdAt, updatedAt,
    categoryId,
)

fun BudgetEntity.toDomain(rules: List<BudgetCategoryEntity>) = Budget(
    id = id,
    name = name,
    limitMinor = limitMinor,
    currency = currency,
    period = BudgetPeriod.valueOf(period),
    startDate = LocalDate.ofEpochDay(startEpochDay),
    endDate = endEpochDay?.let(LocalDate::ofEpochDay),
    alertThresholdPct = alertThresholdPct,
    categoryRules = rules.map { BudgetCategoryRule(it.categoryId, it.includeSubcategories) },
    archived = archived,
)
fun Budget.toEntity(createdAt: Long, updatedAt: Long = createdAt) = BudgetEntity(
    id, null, period.name, limitMinor, currency, archived, createdAt, name,
    startDate.toEpochDay(), endDate?.toEpochDay(), alertThresholdPct,
    deletedAt = null, updatedAt = updatedAt,
)
fun Budget.toRuleEntities(updatedAt: Long = 0) = categoryRules.map {
    BudgetCategoryEntity(id, it.categoryId, it.includeSubcategories, deletedAt = null, updatedAt = updatedAt)
}

fun RecurringRuleEntity.toDomain() = RecurringRule(
    id = id,
    kind = RecurringKind.valueOf(kind),
    amountMinor = amountMinor,
    currency = currency,
    accountId = accountId,
    destinationAccountId = destinationAccountId,
    categoryId = categoryId,
    description = description,
    merchant = merchant,
    startDate = LocalDate.ofEpochDay(startEpochDay),
    periodQuantity = periodQuantity,
    periodUnit = RecurringPeriodUnit.valueOf(periodUnit),
    endDate = endEpochDay?.let(LocalDate::ofEpochDay),
    reminder = ReminderOption.valueOf(reminder),
    reminderCustomDays = reminderCustomDays,
    lastGeneratedDate = lastGeneratedEpochDay?.let(LocalDate::ofEpochDay),
    archived = archived,
    createdAt = createdAt,
    updatedAt = updatedAt,
    productId = productId,
    units = units?.let { java.math.BigDecimal(it) },
    commissionMinor = commissionMinor,
    withholdingMinor = withholdingMinor,
)

fun RecurringRule.toEntity() = RecurringRuleEntity(
    id, kind.name, amountMinor, currency, accountId, destinationAccountId, categoryId,
    description, merchant, startDate.toEpochDay(), periodQuantity, periodUnit.name,
    endDate?.toEpochDay(), reminder.name, reminderCustomDays, lastGeneratedDate?.toEpochDay(),
    archived, createdAt, updatedAt, productId, units?.stripTrailingZeros()?.toPlainString(), commissionMinor,
    withholdingMinor,
)
