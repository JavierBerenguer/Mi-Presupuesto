package com.mipatrimonio.app.domain.calc.motor

internal class Calculo(val entrada: MotorEntrada) {
    val avisos = mutableListOf<String>()
    lateinit var eje: IntRange
    val fechas by lazy { eje.map(::iso) }
    val productos = mutableListOf<Posicion>()
    val otros = mutableListOf<Posicion>()
    val deudas = mutableListOf<Posicion>()
    val activos get() = productos + otros
    val todos get() = activos + deudas

    fun preparar(): Boolean {
        for (p in entrada.productos) {
            val moneda = p.moneda.uppercase()
            if (p.fuente == "yahoo" && moneda != "EUR" && entrada.cambios[moneda]?.isEmpty() == true &&
                entrada.precios[p.id].isNullOrEmpty()) {
                avisos.add("No tengo el cambio ${moneda}EUR=X: no puedo pasar a euros los precios en ${p.moneda}.")
            }
        }
        val grupos = entrada.expandir()
        val valores = entrada.valoraciones.groupBy { it.producto }
        val lista = entrada.productos.map {
            Posicion(it, grupos[it.id].orEmpty(), valores[it.id].orEmpty().sortedBy { v -> v.fecha })
        }
        val indice = lista.filter { it.inversion }.associateBy { it.id }
        val ops = grupos.filterKeys { it in indice }.values.flatten().filter { it.tipo != "traspaso_entrada" }
        for (m in ops.sortedWith(compareBy({ it.fecha }, { orden(it.tipo) }))) {
            val p = indice.getValue(m.producto)
            p.lotes.aplicar(m, p, indice[m.destino]?.lotes, avisos)
        }
        val ultimas = entrada.valoraciones.map { it.fecha }.toMutableList()
        val incompletos = mutableSetOf<String>()
        for (m in entrada.movimientos) {
            if (m.tipo == "traspaso") {
                ultimas.add(m.fecha)
                if (m.unidades <= 0 || m.unidadesDestino <= 0) incompletos.add(m.id)
            } else if (indice[m.producto]?.cotiza == false && orden(m.tipo) <= 6) ultimas.add(m.fecha)
        }
        for (p in lista) if (p.movs.isNotEmpty()) entrada.precios[p.id]?.keys?.maxOrNull()?.let { ultimas.add(it) }
        val corte = minOf(entrada.hoy, ultimas.maxOrNull() ?: entrada.hoy)
        var primera = corte
        for (p in lista) {
            if (!p.preparar(corte, entrada.precios[p.id].orEmpty(), avisos)) continue
            p.snaps.firstOrNull()?.let { primera = minOf(primera, it.fecha) }
            if (p.inversion) {
                productos.add(p)
                p.movs.minOfOrNull { it.fecha }?.let { primera = minOf(primera, it) }
            } else if (p.cfg.tipo == "efectivo") otros.add(p) else deudas.add(p)
        }
        if (todos.isEmpty()) return false
        eje = primera..corte
        for (p in productos) {
            if (p.cotiza) p.cotizada(eje) else p.manual(eje, incompletos, avisos)
            p.metricas(corte)
        }
        otros.removeAll { !it.saldo(entrada, eje, avisos) }
        deudas.removeAll { !it.saldo(entrada, eje, avisos) }
        return true
    }
}

fun calcularResumen(entrada: MotorEntrada): Campos? = entrada.calcular()?.resumen()

internal fun MotorEntrada.calcular(): Calculo? {
    val productos = productos.map { p ->
        p.copy(nombre = p.nombre.limpio(), corto = p.corto.limpio(), clase = p.clase?.limpio(),
            entidad = p.entidad.limpio(), codigo = p.codigo.limpio(), tipoDetalle = p.tipoDetalle.limpio())
    }
    return Calculo(copy(productos = productos)).takeIf { it.preparar() }
}
