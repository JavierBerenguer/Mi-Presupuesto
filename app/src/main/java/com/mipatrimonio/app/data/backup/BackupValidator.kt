package com.mipatrimonio.app.data.backup

import com.mipatrimonio.app.data.sync.GoalRules
import com.mipatrimonio.app.data.sync.InvestmentMovementRules
import com.mipatrimonio.app.data.sync.LocalInvestmentRules
import com.mipatrimonio.app.data.sync.LOCAL_PROFILE
import com.mipatrimonio.app.data.sync.moveRows
import java.time.LocalDate
import org.json.JSONObject

object BackupValidator {
    private val moveDate = Regex("""\d{4}-\d{2}-\d{2}""")

    private fun validateMoves(json: String) {
        for (row in JSONObject(json).moveRows()) {
            require(listOf("id", "producto", "desde", "hasta").all { row.opt(it) is String })
            require(moveDate.matches(row.getString("fecha")))
            LocalDate.parse(row.getString("fecha"))
            val units = row.opt("unidades")
            require(units is Number && units.toString().toBigDecimal().signum() > 0)
        }
    }

    fun validate(data: BackupData, today: LocalDate = LocalDate.now()) {
        if (data.hasInvestments) validateInvestments(data, today)
        unique("account", data.accounts.map { it.id })
        unique("account_balance", data.accountBalances.map { it.id })
        unique("category", data.categories.map { it.id })
        unique("txn", data.transactions.map { it.id })
        unique("transfer", data.transfers.map { it.id })
        unique("budget", data.budgets.map { it.id })
        unique("budget_category", data.budgetCategories.map { "${it.budgetId}\u0000${it.categoryId}" })
        unique("recurring_rule", data.recurringRules.map { it.id })
        unique("notification_authorization", data.authorizations.map { it.packageName })
        unique("notification_account_mapping", data.notificationAccountMappings.map { it.id })
        unique(
            "notification_account_mapping(packageName,keyNormalized)",
            data.notificationAccountMappings.map { "${it.packageName}\u0000${it.keyNormalized}" },
        )
        unique("pending_proposal", data.proposals.map { it.id })
        unique("notification_structure", data.notificationStructures.map { it.id })
        unique("notification_rule", data.notificationRules.map { it.id })
        unique("notification_record", data.notificationRecords.map { it.id })

        val accounts = data.accounts.mapTo(hashSetOf()) { it.id }
        if (data.accounts.any { it.shareBasisPoints !in 0..10_000 }) {
            throw BackupException.InvalidData("El porcentaje de patrimonio de una cuenta no es válido")
        }
        data.accountBalances.forEach { reference("account_balance.accountId", it.accountId, accounts) }
        val categories = data.categories.mapTo(hashSetOf()) { it.id }
        val budgets = data.budgets.mapTo(hashSetOf()) { it.id }
        val transactions = data.transactions.mapTo(hashSetOf()) { it.id }
        val transfers = data.transfers.mapTo(hashSetOf()) { it.id }
        val transactionsById = data.transactions.associateBy { it.id }
        val groupParentIds = data.transactions.mapNotNullTo(hashSetOf()) { it.groupParentId }
        val structures = data.notificationStructures.mapTo(hashSetOf()) { it.id }
        val rules = data.notificationRules.mapTo(hashSetOf()) { it.id }
        data.categories.forEach { row -> row.parentId?.let { reference("category.parentId", it, categories) } }
        data.transactions.forEach { row ->
            reference("txn.accountId", row.accountId, accounts)
            row.categoryId?.let { reference("txn.categoryId", it, categories) }
            row.groupParentId?.let { parentId ->
                reference("txn.groupParentId", parentId, transactions)
                val parent = transactionsById.getValue(parentId)
                if (
                    row.id == parentId || row.currency != parent.currency ||
                    parent.groupParentId != null || row.id in groupParentIds
                ) {
                    throw BackupException.InvalidData("La copia contiene un grupo de apuntes no válido")
                }
            }
        }
        data.transfers.forEach { row ->
            reference("transfer.fromAccountId", row.fromAccountId, accounts)
            reference("transfer.toAccountId", row.toAccountId, accounts)
            row.categoryId?.let { reference("transfer.categoryId", it, categories) }
        }
        data.budgets.forEach { it.categoryId?.let { id -> reference("budget.categoryId", id, categories) } }
        data.budgetCategories.forEach { row ->
            reference("budget_category.budgetId", row.budgetId, budgets)
            reference("budget_category.categoryId", row.categoryId, categories)
        }
        data.recurringRules.forEach { row ->
            reference("recurring_rule.accountId", row.accountId, accounts)
            row.destinationAccountId?.let { reference("recurring_rule.destinationAccountId", it, accounts) }
            row.categoryId?.let { reference("recurring_rule.categoryId", it, categories) }
        }
        data.authorizations.forEach { it.accountId?.let { id -> reference("notification_authorization.accountId", id, accounts) } }
        val authorizations = data.authorizations.mapTo(hashSetOf()) { it.packageName }
        data.notificationAccountMappings.forEach { row ->
            reference("notification_account_mapping.packageName", row.packageName, authorizations)
            reference("notification_account_mapping.accountId", row.accountId, accounts)
        }
        data.proposals.forEach { row ->
            row.accountId?.let { reference("pending_proposal.accountId", it, accounts) }
            row.resultingTransactionId?.let { reference("pending_proposal.resultingTransactionId", it, transactions) }
        }
        data.notificationStructures.forEach { row -> row.defaultCategoryId?.let { reference("notification_structure.defaultCategoryId", it, categories) } }
        data.notificationRules.forEach { row ->
            reference("notification_rule.structureId", row.structureId, structures)
            row.categoryId?.let { reference("notification_rule.categoryId", it, categories) }
            row.transferAccountId?.let { reference("notification_rule.transferAccountId", it, accounts) }
        }
        data.notificationRecords.forEach { row ->
            row.structureId?.let { reference("notification_record.structureId", it, structures) }
            row.ruleId?.let { reference("notification_record.ruleId", it, rules) }
            row.transactionId?.let { reference("notification_record.transactionId", it, transactions) }
            row.transferId?.let { reference("notification_record.transferId", it, transfers) }
            if (listOfNotNull(row.transactionId, row.transferId, row.syncMovementId).size > 1) {
                throw BackupException.InvalidData("Una notificación está vinculada a varios movimientos")
            }
        }
    }

    private fun validateInvestments(data: BackupData, today: LocalDate) {
        unique("investment_product", data.investmentProducts.map { it.id })
        unique("investment_movement", data.investmentMovements.map { it.id })
        unique("investment_valuation", data.investmentValuations.map { it.id })
        val products = data.investmentProducts.mapTo(hashSetOf()) { it.id }
        for (row in data.investmentProducts) {
            if (row.id.isBlank() || row.perfilId != LOCAL_PROFILE ||
                runCatching { LocalInvestmentRules.validateProduct(row) }.isFailure
            ) throw BackupException.InvalidData("La copia contiene un producto de inversión no válido")
        }
        for (row in data.investmentMovements) {
            reference("investment_movement.productoId", row.productoId, products)
            row.destinoId?.let { reference("investment_movement.destinoId", it, products) }
            if (row.id.isBlank() || row.perfilId != LOCAL_PROFILE || row.tipo !in InvestmentMovementRules.typeOrder ||
                row.unidades.toBigDecimalOrNull() == null ||
                (row.unidadesDestino != null && row.unidadesDestino.toBigDecimalOrNull() == null) ||
                row.fecha !in LocalDate.MIN.toEpochDay()..today.toEpochDay()
            ) throw BackupException.InvalidData("La copia contiene una operación de inversión no válida")
        }
        for (row in data.investmentGoals) {
            if (data.investmentGoals.size > 1 || row.perfilId != LOCAL_PROFILE ||
                runCatching {
                    GoalRules.validate(row.datosJson)
                    validateMoves(row.datosJson)
                }.isFailure
            ) throw BackupException.InvalidData("La copia contiene unos objetivos no válidos")
        }
        val days = hashSetOf<Pair<String, LocalDate>>()
        for (row in data.investmentValuations) {
            reference("investment_valuation.productoId", row.productoId, products)
            val valid = runCatching {
                val date = LocalDate.parse(row.fecha)
                LocalInvestmentRules.valuation(date, requireNotNull(row.valorMinor), row.aportadoMinor, today)
                days.add(row.productoId to date)
            }.getOrDefault(false)
            if (row.id.isBlank() || row.perfilId != LOCAL_PROFILE || !valid) {
                throw BackupException.InvalidData("La copia contiene una valoración no válida")
            }
        }
    }

    private fun unique(table: String, ids: List<String>) {
        if (ids.size != ids.toSet().size) throw BackupException.InvalidData("Hay claves duplicadas en $table")
    }

    private fun reference(column: String, id: String, targets: Set<String>) {
        if (id !in targets) throw BackupException.InvalidData("La copia contiene una referencia rota en $column")
    }
}

