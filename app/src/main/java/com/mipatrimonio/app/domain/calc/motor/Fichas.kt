package com.mipatrimonio.app.domain.calc.motor

internal fun Calculo.ficha(p: Posicion, semanas: List<Int>): Campos {
    fun curva(serie: Curva) = if (serie.any { (it ?: 0.0) != 0.0 }) semanas.map { serie[it] } else null
    val valor = curva(p.serie)
    val precio = curva(p.nav)
    val aportado = if (valor != null) curva(p.serieAp) else null
    val inicio = (valor ?: precio).orEmpty().indexOfFirst { (it ?: 0.0) != 0.0 }.coerceAtLeast(0)
    val serie = if (valor == null && precio == null) null else mapOf("inicio" to inicio,
        "valor" to valor?.drop(inicio), "precio" to precio?.drop(inicio), "aportado" to aportado?.drop(inicio))
    val cfg = p.cfg
    val etiquetas = when {
        cfg.tipoDetalle.contains("ETP", true) -> "Precio del ETP" to "Títulos"
        cfg.tipo in listOf("fondo", "pension") -> "Valor liquidativo" to "Unidades"
        cfg.tipo == "etf" -> "Precio del ETF" to "Unidades"
        cfg.tipo == "accion" -> "Precio de la acción" to "Acciones"
        cfg.tipo == "commodity" -> "Precio por unidad" to "Unidades"
        cfg.tipo == "bono" -> "Precio del bono" to "Títulos"
        else -> "Precio" to "Unidades"
    }
    fun texto(k: String) = cfg.ficha[k]?.toString()?.limpio()?.takeIf { it.isNotEmpty() }
    val fuente = listOf(p.fuente, cfg.codigo, if (cfg.fuente == "yahoo" && cfg.moneda.uppercase() != "EUR")
        "convertido de ${cfg.moneda}" else "").filter { it.isNotEmpty() }.joinToString(" · ")
    val datos = listOf("ISIN" to texto("isin"), "Índice que replica" to texto("indice"), "Entidad" to cfg.entidad,
        "Gestora" to texto("gestora"), "Política" to texto("politica"), "Mercado" to texto("mercado"),
        "Fuente del precio" to fuente).filter { !it.second.isNullOrEmpty() }.map { listOf(it.first, it.second) }
    val ventanas = mutableMapOf<String, Double>()
    val ultimo = p.nav.lastOrNull { (it ?: 0.0) != 0.0 }
    if (ultimo != null) {
        val ano = fechas.last().take(4)
        val dias = mapOf("1m" to 30, "3m" to 91, "6m" to 182, "1a" to 365,
            "ytd" to (fechas.lastIndex - fechas.indexOfFirst { it.startsWith(ano) }))
        for ((k, d) in dias) {
            if (d > p.nav.lastIndex) continue
            val base = p.nav.takeLast(d + 1).firstOrNull { (it ?: 0.0) != 0.0 } ?: continue
            ventanas[k] = (ultimo / base - 1).redondea(4)
        }
    }
    return mapOf("id" to p.id, "etqPrecio" to etiquetas.first, "etqUnidades" to etiquetas.second,
        "papel" to texto("papel"), "indiceDetalle" to texto("indiceDetalle"), "datos" to datos,
        "realizado" to p.realizado, "costeVendido" to p.lotes.vendido.redondea(), "ter" to cfg.ter?.redondea(4),
        "precioMedio" to p.medio, "desde" to iso(p.desde),
        "alquiler" to if (cfg.tipo == "inmueble") p.alquiler(eje.last) else null,
        "ventanas" to ventanas, "serie" to serie, "dentro" to null)
}
