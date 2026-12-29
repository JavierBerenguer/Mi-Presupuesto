package com.mipatrimonio.app.data.importer.investments

import java.math.BigDecimal
import java.time.LocalDate

internal suspend fun PlanImportacion.tabla(filas: List<Pair<Int, Registro>>, cuentas: List<Registro>?) {
    val decimal = separadorDecimal(filas.flatMap { (_, f) ->
        listOf(f["importe"], f["unidades"], f["comision"], f["retencion"])
    })
    val porNombre = cuentas?.groupBy { sinTildes(it["nombre"]) }
    val tipos = mutableMapOf<String, PreciosImportacion>()
    val actualizadas = mutableSetOf<String>()
    val patas = mutableListOf<Registro>()
    for ((n, f) in filas) {
        try {
            val fecha = requireNotNull(leeFecha(f["fecha"])) {
                "La fecha «${f.str("fecha")}» no es válida. Usa el formato 2025-03-10 o 10/03/2025."
            }
            val tipo = requireNotNull(TIPO_MOV[sinTildes(f["tipo_movimiento"])]) {
                "El tipo de movimiento «${f.str("tipo_movimiento")}» no es válido: usa compra, venta, dividendo, comision, saldo, traspaso_salida o traspaso_entrada."
            }
            val cuenta = f.str("cuenta").takeIf { it.isNotEmpty() }?.let { nombre ->
                requireNotNull(porNombre) { "La columna cuenta solo funciona con la nube" }
                val lista = porNombre[sinTildes(nombre)].orEmpty()
                require(lista.isNotEmpty()) { "La cuenta «$nombre» no existe." }
                require(lista.size == 1) { "El nombre de cuenta «$nombre» es ambiguo: hay varias cuentas con ese nombre." }
                val c = lista.single()
                require(c.str("moneda").uppercase() in listOf("", "EUR")) { "La cuenta «${c["nombre"]}» no está en EUR." }
                require(tipo in listOf("compra", "venta", "dividendo", "comision")) {
                    "La cuenta de liquidez solo se puede usar en compras, ventas, dividendos o comisiones."
                }
                c
            }
            val bruto = leeNumero(f["importe"], decimal)
            var importe = bruto ?: BigDecimal.ZERO
            var comision = leeNumero(f["comision"], decimal)
            var unidades = leeNumero(f["unidades"], decimal, dinero = false)
            var retencion = leeNumero(f["retencion"], decimal, negativo = false)
            require(retencion == null || tipo in listOf("dividendo", "venta")) { "La retención solo se anota en dividendos y ventas" }
            require(importe.signum() != 0 || tipo in listOf("saldo", "ajuste")) { "No tiene importe." }
            val ident = f.str("identificador")
            val nombre = f.str("nombre")
            require(ident.isNotEmpty() || nombre.isNotEmpty()) {
                "No tiene identificador: pon el ISIN o el ticker (o, si es una cuenta, su nombre)."
            }
            val clase = TIPO_PROD[sinTildes(f["tipo_producto"])] ?: if (tipo == "saldo" && ident.isEmpty()) "efectivo" else ""
            val pid = resolver(n, ident, nombre, clase) ?: continue
            val marcas = mutableListOf<String>()
            val divisa = f.str("moneda").uppercase().ifEmpty { "EUR" }
            if (divisa != "EUR" && (bruto != null || tipo == "ajuste")) {
                var fx = tipos.getOrPut(divisa) { mercado.cambio(divisa, false) }.precio(fecha, 6)
                if (fx == null && actualizadas.add(divisa)) {
                    tipos[divisa] = mercado.cambio(divisa, true)
                    fx = tipos.getValue(divisa).precio(fecha, 6)
                }
                requireNotNull(fx) { "No encuentro el cambio de $divisa a euros del ${fecha.diaMes()}." }
                importe *= fx
                comision = comision?.times(fx)
                retencion = retencion?.times(fx)
                marcas += "convertido de $divisa"
            }
            val base = mapOf("fila" to n, "producto" to pid, "fecha" to fecha, "tipo" to tipo, "importe" to importe.red())
            if (tipo == "saldo") {
                saldos += base
                continue
            }
            val producto = productos.getValue(pid)
            val pata = tipo.startsWith("traspaso_")
            val operacion = tipo in listOf("compra", "venta")
            if (producto["tipo"] == "private_equity") {
                require(!pata) { "Private equity no admite traspasos." }
                require(!operacion || (unidades != null && unidades.signum() > 0)) { "Indica las unidades de la operación de private equity." }
            }
            if ((pata || operacion) && (unidades == null || unidades.signum() == 0) &&
                producto["fuente"] != "manual" && producto["tipo"] !in soloSaldo) {
                val precio = requireNotNull(serie(pid, fecha).precio(fecha, 6)) {
                    "No trae unidades y no encuentro el precio de ese día para calcularlas."
                }
                val gasto = comision ?: BigDecimal.ZERO
                unidades = when (tipo) {
                    "compra" -> importe - gasto
                    "venta" -> importe + gasto
                    else -> importe
                }.entre(precio)
                marcas += "unidades calculadas"
            }
            val mov = base + mapOf("nota" to f.str("nota"), "marcas" to marcas, "origen" to "importado")
            if (pata) patas += mov + ("unidades" to (unidades ?: BigDecimal.ZERO))
            else pendientes += mov + mapOf("unidades" to unidades, "comision" to comision?.red(),
                "retencion" to retencion?.red(), "cuenta_id" to cuenta?.get("id"), "cuenta" to cuenta?.get("nombre"))
        } catch (e: IllegalArgumentException) {
            error(n, e.message.orEmpty())
        }
    }
    emparejar(patas)
}

private fun PlanImportacion.emparejar(patas: List<Registro>) {
    val entradas = patas.filter { it["tipo"] == "traspaso_entrada" }.toMutableList()
    for (s in patas.filter { it["tipo"] == "traspaso_salida" }) {
        val e = entradas.firstOrNull {
            it["fecha"] == s["fecha"] && it["producto"] != s["producto"] &&
                (it.num("importe") - s.num("importe")).abs() <= maxOf(BigDecimal.ONE, s.num("importe").movePointLeft(2))
        }
        if (e == null) {
            error(s["fila"], "Traspaso de salida sin su entrada: añade otra fila «traspaso_entrada» con el fondo de destino, la misma fecha y el mismo importe.")
            continue
        }
        entradas.remove(e)
        pendientes += s + mapOf("tipo" to "traspaso", "destino" to e["producto"], "unidadesDestino" to e["unidades"],
            "nota" to s.str("nota").ifBlank { e.str("nota") }, "marcas" to listOf(s, e).flatMap { it["marcas"] as List<*> }.distinct())
    }
    entradas.forEach {
        error(it["fila"], "Traspaso de entrada sin su salida: añade otra fila «traspaso_salida» con el fondo de origen, la misma fecha y el mismo importe.")
    }
}
