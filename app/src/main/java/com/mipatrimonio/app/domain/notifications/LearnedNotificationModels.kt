package com.mipatrimonio.app.domain.notifications

import com.mipatrimonio.app.domain.model.Account

enum class NotificationDirection { SEGUN_SIGNO, INGRESO, GASTO }
enum class NotificationTarget { APUNTE, COMPRA, DIVIDENDO, TRANSFERENCIA }

/** Destinos que crean un movimiento de inversión en la cartera sincronizada, no un apunte local. */
val NotificationTarget.isInvestment: Boolean
    get() = this == NotificationTarget.COMPRA || this == NotificationTarget.DIVIDENDO

/** La cuenta de una notificación solo sirve si está activa, se usa en la app y tiene la misma moneda. */
fun Account.acceptsNotification(currency: String?): Boolean = !archived && useInApp && this.currency == currency

/** Origen y destino de una transferencia entre la cuenta de la notificación ([own]) y la de la regla ([other]). */
fun transferRoute(kind: ProposalKind, own: Account, other: Account): Pair<Account, Account> =
    if (kind == ProposalKind.INGRESO) other to own else own to other

enum class TransferAccountProblem { MISSING, ARCHIVED, DISABLED, CURRENCY, SAME }

fun transferAccountProblem(account: Account?, notificationAccountId: String?, currency: String?): TransferAccountProblem? =
    when {
        account == null -> TransferAccountProblem.MISSING
        account.archived -> TransferAccountProblem.ARCHIVED
        !account.useInApp -> TransferAccountProblem.DISABLED
        account.currency != currency -> TransferAccountProblem.CURRENCY
        account.id == notificationAccountId -> TransferAccountProblem.SAME
        else -> null
    }

/**
 * Tipos de producto de la cartera que admite cada destino. La compra deja fuera efectivo, deuda e inmuebles; el
 * dividendo admite también efectivo e inmuebles (intereses, rentas), pero nunca deuda.
 */
fun NotificationTarget.acceptsProductType(type: String): Boolean = when (this) {
    NotificationTarget.APUNTE, NotificationTarget.TRANSFERENCIA -> false
    NotificationTarget.COMPRA -> type.lowercase() !in setOf("efectivo", "deuda", "inmueble")
    NotificationTarget.DIVIDENDO -> type.lowercase() != "deuda"
}
enum class NotificationRecordStatus {
    PENDIENTE_ESTRUCTURA, PENDIENTE_REGLA, PENDIENTE_CUENTA, PENDIENTE_SINCRONIZACION,
    AUTOMATIZADA, CREADA_MANUAL, DESCARTADA, ARCHIVADA, DUPLICADA,
}

fun NotificationDirection.kindFor(amount: RecognizedAmount): ProposalKind = when (this) {
    NotificationDirection.INGRESO -> ProposalKind.INGRESO
    NotificationDirection.GASTO -> ProposalKind.GASTO
    NotificationDirection.SEGUN_SIGNO -> if (amount.hasExplicitPlus) ProposalKind.INGRESO else ProposalKind.GASTO
}

sealed interface TemplateSegment {
    data class Literal(val text: String) : TemplateSegment
    data object Amount : TemplateSegment
    data object Variable : TemplateSegment
    /** Otro importe de la notificación que no es el elegido (p. ej. el dividendo por acción): coincide con cualquier importe. */
    data object OtherAmount : TemplateSegment
}

data class NotificationTemplate(val segments: List<TemplateSegment>) {
    val literalLength: Int get() = segments.sumOf { (it as? TemplateSegment.Literal)?.text?.length ?: 0 }
    val isValid: Boolean get() = segments.any { it is TemplateSegment.Literal && it.text.isNotBlank() } &&
        segments.count { it === TemplateSegment.Amount } == 1 && segments.count { it === TemplateSegment.Variable } == 1
}

data class NotificationStructure(
    val id: String, val packageName: String, val name: String, val template: NotificationTemplate,
    val direction: NotificationDirection = NotificationDirection.SEGUN_SIGNO,
    val defaultTitle: String? = null, val defaultDetail: String? = null, val defaultCategoryId: String? = null,
    val enabled: Boolean = true, val createdAt: Long, val updatedAt: Long,
    val target: NotificationTarget = NotificationTarget.APUNTE, val defaultProductId: String? = null,
    val generatesRoundUp: Boolean = false, val isRoundUpInvestment: Boolean = false,
    val reinvestsDividend: Boolean = false,
)

data class NotificationRule(
    val id: String, val structureId: String, val variableKey: String, val variableDisplay: String,
    val title: String? = null, val detail: String? = null, val categoryId: String? = null,
    val enabled: Boolean = true, val createdAt: Long, val updatedAt: Long, val productId: String? = null,
    val transferAccountId: String? = null,
)

data class NotificationRecord(
    val id: String, val packageName: String, val postedAt: Long, val text: String,
    val amountMinor: Long?, val currency: String?, val structureId: String?, val ruleId: String?,
    val variableText: String?, val status: NotificationRecordStatus, val transactionId: String?, val createdAt: Long,
    val syncMovementId: String? = null,
    val transferId: String? = null,
)

data class NotificationDefaults(
    val title: String? = null, val detail: String? = null, val categoryId: String? = null,
    val defaultProductId: String? = null,
)
data class NotificationRuleValues(
    val title: String? = null, val detail: String? = null, val categoryId: String? = null,
    val productId: String? = null,
    val transferAccountId: String? = null,
)
data class TemplateMatch(val variableText: String, val amount: RecognizedAmount)
data class NotificationPreview(
    val template: NotificationTemplate, val variableText: String, val amountMinor: Long, val currency: String,
    val kind: ProposalKind, val description: String, val notes: String, val categoryId: String?,
    val target: NotificationTarget = NotificationTarget.APUNTE, val productId: String? = null,
)

// La puntuación final se ignora para que «S.L» y «S.L.» sean la misma regla (reglas guardadas antes de T-065).
fun normalizeVariable(value: String): String =
    normalizeNotificationText(value).trim().trimEnd('.', ',', ';', ':', '-', '!', '?').trim().replace(Regex("\\s+"), " ")
