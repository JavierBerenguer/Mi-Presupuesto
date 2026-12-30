package com.mipatrimonio.app.data.export

import com.mipatrimonio.app.data.db.AppDatabase
import com.mipatrimonio.app.data.db.SyncMovimientoEntity
import com.mipatrimonio.app.data.db.SyncProductoEntity
import com.mipatrimonio.app.data.db.SyncValoracionEntity
import com.mipatrimonio.app.data.sync.PortfolioEditor
import com.mipatrimonio.app.data.sync.SyncRepository
import com.mipatrimonio.app.data.sync.movementOrder
import com.mipatrimonio.app.data.sync.nullableString
import com.mipatrimonio.app.domain.model.MoneyMath
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class InvestmentExcelExport(private val db: AppDatabase, private val portfolio: PortfolioEditor) {
    /** Nulo si no hay inversiones. */
    suspend fun create(): ByteArray? = withContext(Dispatchers.IO) {
        val snapshot = portfolio.read { profile ->
            val dao = db.syncDao()
            val accounts = db.accountDao().getAllForBackup().filter { it.deletedAt == null }
            InvestmentExcelRows(
                dao.productosForBackup(profile),
                dao.movimientosOf(profile),
                dao.valoracionesForBackup(profile),
                accounts.associate { SyncRepository.accountIdToRemoteId(it.id) to it.name },
            )
        }
        snapshot.sheets().takeIf { sheets -> sheets.any { it.rows.isNotEmpty() } }?.let(::writeXlsx)
    }
}

internal class InvestmentExcelRows(
    products: List<SyncProductoEntity>,
    private val movements: List<SyncMovimientoEntity>,
    private val valuations: List<SyncValoracionEntity>,
    private val accountNames: Map<String, String>,
) {
    private val catalog = products.filter { it.deletedAt == null && !it.id.startsWith("cuenta_app:") }
        .associateBy { it.id }

    fun sheets(): List<XlsxSheet> {
        val activity = movements.filter {
            it.deletedAt == null && it.productoId in catalog && (it.tipo != "traspaso" || it.destinoId in catalog)
        }.sortedWith(movementOrder).flatMap(::movementRows)
        // La app no admite importar el valor de una deuda: el archivo entero dejaría de poder volver a importarse.
        val balances = valuations.filter { row -> catalog[row.productoId]?.let { it.tipo != "deuda" } == true }.map {
            movementRow(LocalDate.parse(it.fecha), catalog.getValue(it.productoId), "saldo", null, it.valorMinor)
        }
        return listOf(
            XlsxSheet(
                "Movimientos",
                listOf(
                    XlsxColumn("fecha", 13, XlsxStyle.DATE), XlsxColumn("identificador", 16), XlsxColumn("nombre", 28),
                    XlsxColumn("tipo_producto", 15), XlsxColumn("tipo_movimiento", 17),
                    XlsxColumn("unidades", 12, XlsxStyle.NUMBER), XlsxColumn("importe", 12, XlsxStyle.NUMBER),
                    XlsxColumn("moneda", 9), XlsxColumn("comision", 11, XlsxStyle.NUMBER),
                    XlsxColumn("retencion", 12, XlsxStyle.NUMBER), XlsxColumn("nota", 30), XlsxColumn("cuenta", 24),
                ),
                (activity + balances).sortedBy { it.first() as LocalDate },
                minimumRows = 500,
            ),
            XlsxSheet(
                "Productos",
                listOf(
                    XlsxColumn("Nombre", 34), XlsxColumn("Tipo", 12), XlsxColumn("Identificador", 16),
                    XlsxColumn("Precio de", 14), XlsxColumn("Código", 16), XlsxColumn("Moneda", 9),
                    XlsxColumn("Entidad", 18), XlsxColumn("Comisión anual", 15, XlsxStyle.PERCENT),
                    XlsxColumn("Riesgo (1-7)", 13),
                ),
                catalog.values.map(::productRow),
            ),
        )
    }

    private fun movementRows(m: SyncMovimientoEntity): List<List<Any?>> {
        val date = LocalDate.ofEpochDay(m.fecha)
        val product = catalog.getValue(m.productoId)
        if (m.tipo == "traspaso") return listOf(
            movementRow(date, product, "traspaso_salida", m.unidades, m.importeMinor, note = m.nota.orEmpty()),
            movementRow(date, catalog.getValue(requireNotNull(m.destinoId)), "traspaso_entrada",
                m.unidadesDestino, m.importeMinor, note = m.nota.orEmpty()),
        )
        return listOf(movementRow(date, product, m.tipo, m.unidades, m.importeMinor,
            m.comisionMinor?.takeUnless { it == 0L }, m.retencionMinor, m.nota.orEmpty(), accountNames[m.cuentaId].orEmpty()))
    }

    private fun movementRow(
        date: LocalDate, product: SyncProductoEntity, type: String, units: String?, amount: Long?,
        commission: Long? = null, withholding: Long? = null, note: String = "", account: String = "",
    ): List<Any?> = listOf(
        date, product.identificador.orEmpty().ifEmpty { product.codigo.orEmpty() }, product.nombre, product.tipo,
        // Un ajuste a cero deja la posición vacía: sin el 0 no se podría volver a importar.
        type, units?.toBigDecimalOrNull()?.takeUnless { it.signum() == 0 && type != "ajuste" }, euros(amount), "EUR",
        euros(commission), euros(withholding), note, account,
    )

    private fun productRow(p: SyncProductoEntity): List<Any?> {
        val extra = JSONObject(p.extra ?: "{}")
        val source = when (p.fuente) {
            "morningstar" -> "Morningstar"
            "yahoo" -> "Yahoo Finance"
            "coingecko" -> "CoinGecko"
            "manual" -> "A mano"
            else -> p.fuente.orEmpty()
        }
        return listOf(
            p.nombre, p.tipo, p.identificador.orEmpty(), source, p.codigo.orEmpty(), p.moneda,
            p.entidad ?: extra.nullableString("entidad").orEmpty(), extra.optString("ter").toBigDecimalOrNull(),
            extra.optString("riesgo").toBigDecimalOrNull(),
        )
    }

    private fun euros(minor: Long?) = minor?.let { MoneyMath.toDecimal(it, "EUR") }
}
