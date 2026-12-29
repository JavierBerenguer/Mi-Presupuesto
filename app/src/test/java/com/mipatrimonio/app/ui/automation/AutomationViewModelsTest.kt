package com.mipatrimonio.app.ui.automation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.sync.LocalProduct
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.repository.LedgerRepository
import com.mipatrimonio.app.data.repository.NotificationRepository
import com.mipatrimonio.app.domain.model.Account
import com.mipatrimonio.app.domain.model.AccountType
import com.mipatrimonio.app.domain.notifications.BankNotification
import com.mipatrimonio.app.domain.notifications.GenericSpanishParser
import com.mipatrimonio.app.domain.notifications.NotificationDirection
import com.mipatrimonio.app.domain.notifications.NotificationEngine
import com.mipatrimonio.app.domain.notifications.NotificationPreview
import com.mipatrimonio.app.domain.notifications.NotificationRecordStatus
import com.mipatrimonio.app.domain.notifications.NotificationRuleValues
import com.mipatrimonio.app.domain.notifications.NotificationTarget
import com.mipatrimonio.app.domain.notifications.NotificationTemplate
import com.mipatrimonio.app.domain.notifications.ProposalKind
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.domain.notifications.TemplateSegment
import com.mipatrimonio.app.domain.notifications.NotificationTemplateBuilder
import com.mipatrimonio.app.domain.notifications.NotificationTemplateMatcher
import com.mipatrimonio.app.domain.notifications.remarkCases
import com.mipatrimonio.app.domain.notifications.NotificationRecord
import com.mipatrimonio.app.domain.notifications.TransferAccountProblem
import com.mipatrimonio.app.testutil.awaitValue
import com.mipatrimonio.app.testutil.SettingsStoreRule
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutomationViewModelsTest {
    @get:Rule val settingsRule = SettingsStoreRule()
    private lateinit var db: AppDatabase
    private lateinit var ledger: LedgerRepository
    private lateinit var notifications: NotificationRepository
    private var id = 0

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        ledger = LedgerRepository(db) { 20_000L }
        notifications = NotificationRepository(
            db, NotificationEngine(listOf(GenericSpanishParser())), clock = { 10_000L + id },
            idFactory = { "id-${++id}" }, zoneId = ZoneId.of("UTC"),
        )
    }

    @After fun tearDown() { db.close(); Dispatchers.resetMain() }

    @Test fun conservaPlantillaExactaSinCambiosEnLasMarcas() {
        for ((text, template) in remarkCases()) {
            val match = requireNotNull(NotificationTemplateMatcher.match(template, text))
            val record = NotificationRecord("a", "pkg", 1, text, match.amount.amountMinor, match.amount.currency,
                "s", null, match.variableText, NotificationRecordStatus.AUTOMATIZADA, "t", 1)
            val initial = initialMarks(template, record)
            val key = requireNotNull(initial.keyRange)
            val variable = requireNotNull(initial.variableRange)
            val amount = requireNotNull(initial.amountRange)
            val rebuilt = NotificationTemplateBuilder.build(text, key, variable, amount)
            assertEquals(text, match, NotificationTemplateMatcher.match(rebuilt, text))
            val cleared = initial.copy(editor = initial.editor.clearMark(SelectionMode.KEY))
            assertNull(cleared.revisedTemplate(initial, template))
            val restored = cleared.copy(editor = cleared.editor.selectToken(
                initial.tokens.first { it.range.first == key.first }, initial.amounts,
            ).selectToken(initial.tokens.first { it.range.last == key.last }, initial.amounts))
            assertEquals(text, template, restored.revisedTemplate(initial, template))
        }
    }

    @Test fun `pendientes ordena cuenta descarta y actualiza contador`() = runTest {
        authorize()
        ingest("Formato uno 1 EUR", 1_000)
        ingest("Formato dos 2 EUR", 2_000)
        notifications.setAuthorized("app.unlinked", true, null)
        val newest = (notifications.ingest(BankNotification("app.unlinked", "", "Formato tres 3 EUR", 3_000)) as
            com.mipatrimonio.app.domain.notifications.NotificationOutcome.Registrada).recordId
        val viewModel = PendingAutomationViewModel(notifications, settingsRule.repository, ledger) {}

        val initial = viewModel.uiState.first { !it.isLoading && it.count == 3 }
        assertEquals(newest, initial.records.first().id)
        assertTrue(initial.records.any { it.status == NotificationRecordStatus.PENDIENTE_CUENTA })
        viewModel.discard(newest)

        val final = viewModel.uiState.first { !it.isLoading && it.count == 2 }
        assertEquals(NotificationRecordStatus.DESCARTADA, notifications.records(NotificationRecordStatus.DESCARTADA).first().single().status)
        assertEquals(2, final.count)
    }

    @Test fun `comercios nuevos lista y usar siempre general lo quita`() = runTest {
        authorize()
        val seed = ingest("Pago 10 EUR en Uno", 1_000)
        notifications.createStructureFromRecord(seed, "Pago", 0..3, 15..17, NotificationDirection.GASTO)
        val general = ingest("Pago 20 EUR en Dos", 500_000)
        val viewModel = PendingAutomationViewModel(notifications, settingsRule.repository, ledger) {}

        val initial = viewModel.uiState.first { !it.isLoading && it.newMerchantCount == 1 }
        assertEquals(general, initial.newMerchants.single().recordId)
        assertEquals("Dos", initial.newMerchants.single().variableText)
        viewModel.alwaysUseStructureDefaults(general)

        val final = viewModel.uiState.first { !it.isLoading && it.newMerchants.isEmpty() }
        assertEquals(0, final.newMerchantCount)
        assertNotNull(notifications.rules(initial.newMerchants.single().structureId).first().find { it.variableDisplay == "Dos" })
    }

    @Test fun `ensenanza selecciona palabras valida previsualiza guarda y reprocesa`() = runTest {
        authorize()
        val seed = ingest("Pago 10 EUR en Uno", 1_000)
        ingest("Pago 20 EUR en Uno", 400_000)
        val viewModel = TeachStructureViewModel(seed, notifications, ledger)
        viewModel.uiState.first { !it.isLoading }

        viewModel.selectWord(0)
        assertEquals(TeachValidationError.MISSING_VARIABLE, viewModel.uiState.first { it.keyRange != null }.validationError)
        viewModel.selectMode(SelectionMode.VARIABLE)
        viewModel.selectWord(4)
        viewModel.setName("Pago con tarjeta")

        val preview = viewModel.uiState.first { it.preview != null && it.validationError == null }
        assertEquals("Uno", preview.preview?.variableText)
        assertFalse(preview.tokens[1].range == preview.keyRange)
        viewModel.save()

        val saved = viewModel.uiState.first { it.savedAdditionalCount != null }
        assertEquals(1, saved.savedAdditionalCount)
        assertEquals(2, notifications.records(NotificationRecordStatus.AUTOMATIZADA).first().size)
    }

    @Test fun `ensenanza permite clave alrededor del importe y habilita guardar`() = runTest {
        authorize()
        val seed = (notifications.ingest(BankNotification(
            PACKAGE,
            "CHANGLONET, S.L.",
            "Gastaste 3,75 € en CHANGLONET, S.L.",
            1_000,
        )) as com.mipatrimonio.app.domain.notifications.NotificationOutcome.Registrada).recordId
        val viewModel = TeachStructureViewModel(seed, notifications, ledger)
        viewModel.uiState.first { !it.isLoading }

        viewModel.selectWord(2)
        viewModel.selectWord(5)
        viewModel.selectMode(SelectionMode.VARIABLE)
        viewModel.selectWord(6)
        viewModel.setName("Pago con tarjeta")

        val state = viewModel.uiState.first { it.preview != null && it.canSave }
        assertEquals("CHANGLONET, S.L.", state.preview?.variableText)
        assertEquals(
            listOf(
                TemplateSegment.Literal("Gastaste "), TemplateSegment.Amount,
                TemplateSegment.Literal(" en "), TemplateSegment.Variable,
            ),
            state.preview?.template?.segments,
        )
        assertTrue(state.canSave)
    }

    @Test fun `explicacion sin variable usa texto alternativo sin hueco`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val explanation = context.getString(ruleExplanationResource(""))

        assertEquals(
            "Se aplican solo al comercio, persona o activo marcado como texto variable y tienen prioridad sobre la estructura.",
            explanation,
        )
        assertFalse(explanation.contains("solo a  y"))
    }

    @Test fun `destino alterna campos de apunte y producto`() {
        assertEquals(AutomationVisibleFields(entryFields = true, productField = false), automationVisibleFields(NotificationTarget.APUNTE))
        assertEquals(AutomationVisibleFields(entryFields = false, productField = true), automationVisibleFields(NotificationTarget.COMPRA))
        assertEquals(AutomationVisibleFields(entryFields = true, productField = false), automationVisibleFields(NotificationTarget.TRANSFERENCIA))
    }

    @Test fun `transferencia propone recibida y al volver recupera el sentido`() {
        val transfer = NotificationTarget.TRANSFERENCIA
        val sign = DirectionChoice(NotificationDirection.SEGUN_SIGNO)
        val proposed = sign.forTarget(transfer)
        assertEquals(NotificationDirection.INGRESO, proposed.value)
        assertEquals(sign, proposed.forTarget(NotificationTarget.APUNTE))
        for (chosen in listOf(NotificationDirection.INGRESO, NotificationDirection.GASTO).map { DirectionChoice(it) }) {
            assertEquals(chosen, chosen.forTarget(transfer).forTarget(NotificationTarget.APUNTE))
        }
    }

    @Test fun `cuenta no valida explica el motivo y al corregir la regla conserva sus valores`() = runTest {
        authorize()
        ledger.saveAccount(Account("ahorro", "Ahorro", AccountType.AHORRO, "EUR", 0, false, 1))
        val seed = ingest("Bizum 10 EUR de Ana", 1_000)
        val structure = notifications.createStructureFromRecord(
            seed, "Bizum", 0..4, 16..18, NotificationDirection.INGRESO,
            ruleValues = NotificationRuleValues(title = "Mi ahorro", transferAccountId = "account"),
            target = NotificationTarget.TRANSFERENCIA,
        )
        val pending = PendingAutomationViewModel(notifications, settingsRule.repository, ledger) {}
        val state = pending.uiState.first { !it.isLoading && it.transferProblems.isNotEmpty() }
        assertEquals(mapOf(seed to TransferAccountProblem.SAME), state.transferProblems)

        val viewModel = ConfigureRuleViewModel(seed, notifications, ledger)
        val initial = viewModel.uiState.first { !it.isLoading && it.values.transferAccountId != null }
        assertEquals("Mi ahorro", initial.values.title)
        assertEquals("Cuenta", initial.account?.name)
        viewModel.setValues(initial.values.copy(transferAccountId = "ahorro"))
        viewModel.save()

        val transfer = ledger.transfers.awaitValue { it.isNotEmpty() }.single()
        assertEquals("ahorro" to "account", transfer.fromAccountId to transfer.toAccountId)
        assertEquals("Mi ahorro", transfer.description)
        assertEquals(1, notifications.rules(structure.id).first().size)
        pending.uiState.first { !it.isLoading && it.count == 0 && it.transferProblems.isEmpty() }
    }

    @Test fun `compra local permite elegir el producto en cuanto se crea sin iniciar sesion`() = runTest {
        authorize()
        val record = ingest("Formato uno 1 EUR", 1_000)
        val sync = SyncRepository(db, settingsRule.repository, ledger, { _, _ -> error("Sin red") }, clock = { 20_000L })
        val vm = TeachStructureViewModel(record, notifications, ledger, sync)
        vm.setTarget(NotificationTarget.COMPRA)
        vm.uiState.first { !it.isLoading && it.purchaseAvailability == PurchaseAvailability.NO_PRODUCTS }

        val id = sync.localInvestments.saveProduct(product = LocalProduct("Fondo", "fondo", fuente = "yahoo", codigo = "F"))
        vm.uiState.first { it.purchaseAvailability == PurchaseAvailability.PRODUCT_REQUIRED }
        vm.setRuleValues(NotificationRuleValues(productId = id))
        val state = vm.uiState.first { it.purchaseAvailability == PurchaseAvailability.AVAILABLE }
        assertEquals(id, state.products.single().id)
    }

    @Test fun `compra exige sesion producto valido y filtra tipos no invertibles`() {
        val fund = SyncProductoEntity("fund", "profile", "Fondo", null, "fondo", "EUR", null, null, "now")
        val cash = SyncProductoEntity("cash", "profile", "Efectivo", null, "efectivo", "EUR", null, null, "now")
        val products = selectableInvestmentProducts(listOf(cash, fund))
        assertEquals(listOf(fund), products)
        assertEquals(PurchaseAvailability.NO_SESSION, purchaseAvailability(NotificationTarget.COMPRA, false, products, "fund"))
        assertEquals(PurchaseAvailability.PRODUCT_REQUIRED, purchaseAvailability(NotificationTarget.COMPRA, true, products, null))
        assertEquals(PurchaseAvailability.AVAILABLE, purchaseAvailability(NotificationTarget.COMPRA, true, products, "fund"))
    }

    @Test fun `reinversion exige producto que admita compra`() {
        val fund = SyncProductoEntity("fund", "profile", "Fondo", null, "fondo", "EUR", null, null, "now")
        val cash = SyncProductoEntity("cash", "profile", "Efectivo", null, "efectivo", "EUR", null, null, "now")
        val preview = NotificationPreview(
            NotificationTemplate(emptyList()), "Activo", 1_000, "EUR", ProposalKind.INGRESO,
            "Activo", "", null, NotificationTarget.DIVIDENDO, "cash",
        )
        fun state(productId: String) = TeachStructureUiState(
            isLoading = false,
            editor = TeachEditor(
                name = "Dividendo", target = NotificationTarget.DIVIDENDO, reinvestsDividend = true,
                ruleValues = NotificationRuleValues(productId = productId),
            ),
            preview = preview,
            products = listOf(cash, fund),
        )

        assertFalse(state("cash").canSave)
        assertTrue(state("fund").canSave)
        assertEquals(listOf(fund), selectableInvestmentProducts(listOf(cash, fund), NotificationTarget.DIVIDENDO, true))
    }

    @Test fun `ensenanza impide solapamiento y no permite seleccionar importe`() = runTest {
        authorize()
        val seed = ingest("Pago 10 EUR en Uno", 1_000)
        val viewModel = TeachStructureViewModel(seed, notifications, ledger)
        viewModel.uiState.first { !it.isLoading }

        viewModel.selectWord(1)
        assertNull(viewModel.uiState.first { !it.isLoading }.keyRange)
        viewModel.selectWord(0)
        viewModel.selectMode(SelectionMode.VARIABLE)
        viewModel.selectWord(0)
        viewModel.setName("Pago")
        val invalid = viewModel.uiState.first { it.variableRange != null }
        assertEquals(TeachValidationError.OVERLAP, invalid.validationError)
        assertFalse(invalid.canSave)
    }

    @Test fun `configurar comercio muestra estructura crea regla y automatiza`() = runTest {
        authorize()
        val seed = ingest("Pago 10 EUR en Uno", 1_000)
        notifications.createStructureFromRecord(seed, "Pago", 0..3, 15..17, NotificationDirection.GASTO)
        val pending = ingest("Pago 20 EUR en Dos", 100_000)
        val viewModel = ConfigureRuleViewModel(pending, notifications, ledger)

        val initial = viewModel.uiState.first { !it.isLoading && it.preview != null }
        assertEquals("Pago", initial.structure?.name)
        assertEquals("Dos", initial.record?.variableText)
        viewModel.setValues(NotificationRuleValues(title = "Cafetería Dos", detail = "Desayuno"))
        viewModel.save()

        viewModel.uiState.first { it.savedAdditionalCount != null }
        ingest("Pago 30 EUR en Dos", 200_000)
        val rows = ledger.transactions.awaitValue { rows -> rows.any { it.description == "Cafetería Dos" } }
        val transaction = rows.single { it.description == "Cafetería Dos" && it.amountMinor == 3000L }
        assertEquals("Desayuno", transaction.notes)
        // El apunte de ese comercio del mismo día también toma la regla nueva.
        assertEquals(1, rows.count { it.description == "Cafetería Dos" && it.amountMinor == 2000L })
    }

    @Test fun `gestiona edicion desactivacion y eliminacion de estructuras y reglas`() = runTest {
        authorize()
        val seed = ingest("Pago 10 EUR en Uno", 1_000)
        val structure = notifications.createStructureFromRecord(seed, "Pago", 0..3, 15..17, NotificationDirection.GASTO)
        val viewModel = StructuresViewModel(notifications, ledger)
        val initial = viewModel.uiState.first { !it.isLoading && it.groups.isNotEmpty() }
        val rule = initial.groups.single().structures.single().rules.single()

        viewModel.saveStructure(structure.copy(name = "Tarjeta"))
        assertEquals("Tarjeta", notifications.structures.awaitValue { it.singleOrNull()?.name == "Tarjeta" }.single().name)
        viewModel.setStructureEnabled(structure.id, false)
        assertFalse(notifications.structures.awaitValue { it.singleOrNull()?.enabled == false }.single().enabled)
        viewModel.saveRule(rule.copy(variableDisplay = "Uno editado", title = "Comercio"))
        val editedRule = notifications.rules(structure.id).awaitValue { it.singleOrNull()?.title == "Comercio" }.single()
        assertEquals("Comercio", editedRule.title)
        assertEquals("Uno editado", editedRule.variableDisplay)
        viewModel.setRuleEnabled(rule.id, false)
        assertFalse(notifications.rules(structure.id).awaitValue { it.singleOrNull()?.enabled == false }.single().enabled)
        viewModel.deleteRule(rule.id)
        assertTrue(notifications.rules(structure.id).awaitValue { it.isEmpty() }.isEmpty())
        viewModel.deleteStructure(structure.id)
        assertTrue(notifications.structures.awaitValue { it.isEmpty() }.isEmpty())
    }

    private suspend fun authorize() {
        ledger.saveAccount(Account("account", "Cuenta", AccountType.CORRIENTE, "EUR", 0, false, 1))
        notifications.setAuthorized(PACKAGE, true, "account")
    }

    private suspend fun ingest(text: String, postedAt: Long): String =
        (notifications.ingest(BankNotification(PACKAGE, "", text, postedAt)) as com.mipatrimonio.app.domain.notifications.NotificationOutcome.Registrada).recordId

    private companion object { const val PACKAGE = "app.bank" }
}
