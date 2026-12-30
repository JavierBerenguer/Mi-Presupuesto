package com.mipatrimonio.app.domain.calc.motor

internal fun nombreBroker(entidad: String) = entidad.trim().split(Regex("[\\s\\p{Z}]+")).joinToString(" ")
private fun Producto.broker() = nombreBroker(entidad)
internal fun String.clave() = uppercase().lowercase()
private fun Movimiento.conUnidades() = tipo != "dividendo" && tipo != "comision"

private class Division(val p: Posicion, val ops: MutableList<Movimiento>, cuentas: Map<String, String>) {
    val entidad = p.cfg.broker()
    val propia = entidad.clave()
    val nombres = ops.map { cuentas[it.cuenta] ?: entidad }.toMutableList()
    val claves = nombres.map { it.clave() }.toMutableList()
    val saldos = mutableMapOf<String, Double>()
    val tienen = mutableSetOf<String>()
    var negativo = false
    val netos = mutableListOf<Envio>()

    init {
        for (i in ops.indices) if (ops[i].conUnidades()) tienen.add(claves[i])
        if (tienen.isEmpty()) tienen.add(propia.ifEmpty { claves.first() })
        if (tienen.size == 2 && tienen.remove("")) {
            val unica = tienen.first()
            val nombre = nombres[claves.indexOf(unica)]
            for (i in claves.indices) if (claves[i].isEmpty()) {
                claves[i] = unica
                nombres[i] = nombre
            }
        }
    }

    fun mayor(grupo: Set<String>) = grupo.sorted().maxBy { saldos[it] ?: 0.0 }

    fun distribuir(envios: List<Envio>) {
        val pasos = ops + envios.map { Movimiento(p.id, it.fecha, "traspaso_salida", it.unidades, 0.0) }
        val ajustados = envios.toMutableList()
        val primero = envios.minOfOrNull { it.fecha }
        for (i in pasos.indices.sortedWith(compareBy({ pasos[it].fecha }, { orden(pasos[it].tipo) }))) {
            val m = pasos[i]
            val u = m.unidades
            if (i >= ops.size) {
                val j = i - ops.size
                val t = envios[j]
                val desde = t.desde.clave()
                val hasta = t.hasta.clave()
                val saldo = saldos[desde] ?: 0.0
                val cantidad = u.coerceAtMost(saldo).coerceAtLeast(0.0)
                ajustados[j] = t.copy(unidades = cantidad)
                saldos[desde] = saldo - cantidad
                saldos[hasta] = (saldos[hasta] ?: 0.0) + cantidad
                continue
            }
            if (m.tipo == "ajuste" && m.cuenta.isEmpty() && primero != null && primero <= m.fecha &&
                saldos.values.any { it > 1e-9 }) claves[i] = mayor(saldos.keys)
            val k = claves[i]
            val saldo = saldos[k] ?: 0.0
            when (m.tipo) {
                "compra" -> saldos[k] = saldo + u
                "venta" -> saldos[k] = saldo - u
                "ajuste" -> {
                    val nuevo = saldo + (u - saldos.values.suma { it })
                    saldos[k] = nuevo
                    ops[i] = m.copy(unidades = maxOf(0.0, nuevo))
                }
            }
            if ((saldos[k] ?: 0.0) < -1e-9) negativo = true
        }
        for ((f, lista) in ajustados.groupBy { it.fecha }.toSortedMap()) {
            val neto = mutableMapOf<String, Double>()
            for (t in lista) {
                val a = t.desde.clave()
                val b = t.hasta.clave()
                neto[a] = (neto[a] ?: 0.0) - t.unidades
                neto[b] = (neto[b] ?: 0.0) + t.unidades
            }
            for (a in neto.filterValues { it < 0 }.keys) for (b in neto.filterValues { it > 0 }.keys) {
                val u = minOf(-neto.getValue(a), neto.getValue(b))
                if (u > 1e-9) {
                    neto[a] = neto.getValue(a) + u
                    neto[b] = neto.getValue(b) - u
                    netos.add(Envio(p.id, f, a, b, u))
                }
            }
        }
        val unidades = ops.indices.filter { ops[it].conUnidades() }.map { claves[it] }
        if (unidades.isNotEmpty()) {
            tienen.clear()
            tienen.addAll(unidades)
        }
        for (t in netos) {
            tienen.add(t.desde)
            tienen.add(t.hasta)
        }
    }
}

private fun MotorEntrada.enviosDe(id: String, corte: Int, cuentas: Map<String, String>) =
    traspasosCartera.mapNotNull { t ->
        if (t.producto != id || t.fecha > corte) return@mapNotNull null
        val a = cuentas[t.desde] ?: return@mapNotNull null
        val b = cuentas[t.hasta] ?: return@mapNotNull null
        if (a.clave() == b.clave()) null else t.copy(desde = a, hasta = b)
    }

internal fun MotorEntrada.unidadesPorCartera(producto: Producto, cuentas: Map<String, String>): Map<String, Double> {
    // Los ajustes del día se aplican después de los envíos.
    val ops = movimientos.filter { it.producto == producto.id && (it.fecha < hoy || it.fecha == hoy && it.tipo != "ajuste") }
    if (ops.isEmpty()) return cuentas.mapValues { 0.0 }
    val division = Division(Posicion(producto, ops, emptyList()), ops.toMutableList(), cuentas)
    division.distribuir(enviosDe(producto.id, hoy, cuentas))
    return cuentas.mapValues { (_, nombre) -> maxOf(0.0, division.saldos[nombre.clave()] ?: 0.0) }
}

private class Carteras(val c: Calculo) {
    val e = c.entrada
    val cuentas = e.productos.filter { it.id.startsWith("cuenta_app:") && !it.archivada && it.broker().isNotEmpty() }
        .associate { it.id.substringAfter(':') to it.broker() }
    val formas = mutableMapOf<String, MutableMap<String, Int>>()
    val grupos = mutableMapOf<String, MutableList<String>>()
    val originales = mutableMapOf<String, String>()
    val productos = e.productos.toMutableList()
    val movimientos = e.movimientos.toMutableList()
    val precios = e.precios.toMutableMap()

    fun anotar(nombre: String) {
        val contador = formas.getOrPut(nombre.clave()) { mutableMapOf() }
        contador[nombre] = (contador[nombre] ?: 0) + 1
    }

    fun incluir(k: String, id: String) {
        grupos.getOrPut(k) { mutableListOf() }.add(id)
    }

    fun separar(p: Posicion) {
        val indices = e.movimientos.indices.filter { e.movimientos[it].producto == p.id }
        val recibidos = e.movimientos.filter { it.tipo == "traspaso" && it.destino == p.id }
        val operaciones = indices.map { e.movimientos[it] }.ifEmpty { if (p.cfg.broker().isEmpty()) recibidos else emptyList() }
        if (p.cfg.fuente == "manual" || operaciones.isEmpty()) {
            val nombre = p.cfg.broker()
            anotar(nombre)
            incluir(nombre.clave(), p.id)
            return
        }
        var motivo = when {
            recibidos.isNotEmpty() || operaciones.any { it.tipo == "traspaso" } -> "hay traspasos entre productos"
            !p.cotiza -> "su valor está anotado a mano"
            else -> null
        }
        val envios = if (motivo != null) emptyList() else e.enviosDe(p.id, c.eje.last, cuentas)
        val d = Division(p, operaciones.toMutableList(), cuentas)
        if (d.tienen.size > 1 || envios.isNotEmpty()) {
            d.distribuir(envios)
            for (t in envios) anotar(t.hasta)
            if (d.negativo && motivo == null) motivo = "una venta o un ajuste dejaría una cartera en negativo"
            if (motivo != null && d.tienen.size > 1) {
                val clave = d.propia.ifEmpty { d.mayor(d.tienen) }
                d.tienen.clear()
                d.tienen.add(clave)
                c.avisos.add("${p.nombre} se mantiene en una sola cartera porque $motivo.")
            }
        }
        val principal = if (d.propia in d.tienen) d.propia else d.mayor(d.tienen)
        val partes = mutableMapOf<String, MutableList<Int>>()
        for (t in d.netos) if (t.hasta in d.tienen) partes[t.hasta] = mutableListOf()
        for (i in operaciones.indices) {
            val k = d.claves[i]
            if (k in d.tienen && d.nombres[i].clave() == k) anotar(d.nombres[i])
            partes.getOrPut(if (k in d.tienen) k else principal) { mutableListOf() }.add(i)
        }
        if (principal == d.propia) anotar(d.entidad)
        if (partes.size == 1) {
            incluir(partes.keys.first(), p.id)
            return
        }
        productos.remove(p.cfg)
        val ids = mutableMapOf<String, String>()
        for ((k, filas) in partes) {
            val id = "parte:${originales.size}"
            ids[k] = id
            originales[id] = p.id
            incluir(k, id)
            productos.add(p.cfg.copy(id = id))
            precios[id] = p.precios.filterKeys { it <= c.eje.last }
            for (i in filas) movimientos[indices[i]] = d.ops[i].copy(producto = id)
        }
        for (t in d.netos) {
            val precio = p.precios.keys.filter { it in (t.fecha - 3650)..t.fecha }.maxOrNull()?.let { p.precios[it] } ?: 0.0
            val desde = ids.getValue(t.desde)
            val hasta = ids.getValue(t.hasta)
            movimientos.add(Movimiento(desde, t.fecha, "traspaso", t.unidades, (precio * t.unidades).redondea(),
                id = "envio:${t.fecha}:$desde:$hasta", destino = hasta, unidadesDestino = t.unidades))
        }
    }

    fun calcular(): List<Campos>? {
        for (p in c.productos) separar(p)
        val indice = c.productos.associateBy { it.id }.toMutableMap()
        if (originales.isNotEmpty()) {
            val parcial = Calculo(e.copy(productos = productos, movimientos = movimientos, precios = precios))
            if (!parcial.preparar() || parcial.eje != c.eje) return null
            Indices(parcial, soloPosiciones = true)
            for (p in parcial.productos) if (p.id in originales) indice[p.id] = p
            if (!indice.keys.containsAll(originales.keys)) return null
        }
        if (grupos.size < 2) return emptyList()
        return grupos.entries.sortedByDescending { grupo -> grupo.value.suma { indice.getValue(it).valor } }.map { (k, ids) ->
            val nombre = if (k.isEmpty()) "Sin cartera" else formas[k]?.maxByOrNull { it.value }?.key ?: return null
            resumen(nombre, ids.map { indice.getValue(it) })
        }
    }

    fun resumen(nombre: String, lista: List<Posicion>): Campos {
        val serie = c.fechas.indices.map { i -> lista.suma { it.serie[i] ?: 0.0 }.redondea() }
        val clases = mutableMapOf<String, Double>()
        for (p in lista) {
            val k = p.clase.ifEmpty { "Otros" }
            clases[k] = (clases[k] ?: 0.0) + p.valor
        }
        val conocidos = lista.filter { (it.aportado ?: 0.0) > 0 }
        val aportado = conocidos.suma { it.aportado ?: 0.0 }.redondea().takeIf { it != 0.0 }
        val ganancia = aportado?.let { ap -> (conocidos.suma { it.valor } - ap).redondea() }
        val conFlujos = lista.filter { it.lotes.flujos.isNotEmpty() }
        val flujos = conFlujos.flatMap { it.flujos } + Flujo(c.eje.last, conFlujos.suma { it.valor })
        return mapOf("nombre" to nombre, "serie" to mapOf("inversion" to serie),
            "valor" to lista.suma { it.valor }.redondea(), "aportado" to aportado, "ganancia" to ganancia,
            "rentabilidad" to ganancia?.let { it / aportado }, "tir" to tir(flujos),
            "realizado" to lista.suma { it.realizado }.redondea(),
            "porClase" to clases.map { mapOf("clase" to it.key, "valor" to it.value.redondea()) },
            "productos" to lista.map { mapOf("id" to (originales[it.id] ?: it.id), "unidades" to it.unidades,
                "valor" to it.valor, "aportado" to it.aportado, "ganancia" to it.plusvalia) }) + c.comparables(lista, serie)
    }
}

internal fun Calculo.carteras(): List<Campos> {
    val inicio = avisos.size
    val resultado = Carteras(this).calcular()
    if (resultado != null) return resultado
    avisos.subList(inicio, avisos.size).clear()
    avisos.add("No se han podido separar las inversiones por cartera.")
    return emptyList()
}
