package com.mipatrimonio.app.domain.calc.motor

/** Sectores y países de Morningstar, con los mismos nombres que la web. */
internal val SECTORES = mapOf(
    "101" to "Materiales", "102" to "Consumo discrecional", "103" to "Financiero", "104" to "Inmobiliario",
    "205" to "Consumo básico", "206" to "Salud", "207" to "Utilities", "308" to "Comunicaciones", "309" to "Energía",
    "310" to "Industrial", "311" to "Tecnología")

internal val PAISES = mapOf(
    "USA" to "Estados Unidos", "JPN" to "Japón", "GBR" to "Reino Unido", "CAN" to "Canadá", "FRA" to "Francia",
    "CHE" to "Suiza", "DEU" to "Alemania", "AUS" to "Australia", "NLD" to "Países Bajos", "ESP" to "España",
    "ITA" to "Italia", "SWE" to "Suecia", "DNK" to "Dinamarca", "HKG" to "Hong Kong", "SGP" to "Singapur",
    "BEL" to "Bélgica", "FIN" to "Finlandia", "NOR" to "Noruega", "IRL" to "Irlanda", "ISR" to "Israel",
    "AUT" to "Austria", "PRT" to "Portugal", "NZL" to "Nueva Zelanda", "LUX" to "Luxemburgo", "TWN" to "Taiwán",
    "KOR" to "Corea del Sur", "CHN" to "China", "IND" to "India", "BRA" to "Brasil", "ZAF" to "Sudáfrica",
    "MEX" to "México", "SAU" to "Arabia Saudí", "IDN" to "Indonesia", "THA" to "Tailandia", "MYS" to "Malasia",
    "ARE" to "Emiratos Árabes", "QAT" to "Catar", "POL" to "Polonia", "CHL" to "Chile", "TUR" to "Turquía",
    "PHL" to "Filipinas", "GRC" to "Grecia", "PER" to "Perú", "HUN" to "Hungría", "KWT" to "Kuwait",
    "COL" to "Colombia", "CZE" to "Chequia", "EGY" to "Egipto", "ARG" to "Argentina", "RUS" to "Rusia",
    "VNM" to "Vietnam", "NGA" to "Nigeria", "PAK" to "Pakistán", "BMU" to "Bermudas", "CYM" to "Islas Caimán",
    "JEY" to "Jersey", "GGY" to "Guernsey", "IMN" to "Isla de Man", "CUW" to "Curazao", "PAN" to "Panamá",
    "URY" to "Uruguay", "ROU" to "Rumanía", "SVN" to "Eslovenia", "SVK" to "Eslovaquia", "HRV" to "Croacia",
    "EST" to "Estonia", "LVA" to "Letonia", "LTU" to "Lituania", "ISL" to "Islandia", "MAC" to "Macao",
    "KAZ" to "Kazajistán", "MAR" to "Marruecos", "KEN" to "Kenia", "BGR" to "Bulgaria", "CYP" to "Chipre",
    "MLT" to "Malta", "BHR" to "Baréin", "OMN" to "Omán", "JOR" to "Jordania", "LKA" to "Sri Lanka")

internal val PAISES_POR_REGION = mapOf(
    "Norteamérica" to listOf(
        "Estados Unidos", "Canadá"),
    "Iberoamérica" to listOf(
        "México", "Brasil", "Chile", "Argentina", "Colombia", "Perú", "Bermudas", "Islas Caimán", "Curazao",
        "Panamá", "Uruguay", "Puerto Rico", "Guatemala", "Costa Rica", "Ecuador", "Venezuela", "Bahamas",
        "Islas Vírgenes Británicas", "PRI", "GTM", "CRI", "ECU", "VEN", "BHS", "VGB"),
    "Europa" to listOf(
        "Reino Unido", "Francia", "Suiza", "Alemania", "Países Bajos", "España", "Italia", "Suecia", "Dinamarca",
        "Bélgica", "Finlandia", "Noruega", "Irlanda", "Austria", "Portugal", "Luxemburgo", "Polonia", "Turquía",
        "Grecia", "Hungría", "Chequia", "Rusia", "Jersey", "Guernsey", "Isla de Man", "Rumanía", "Eslovenia",
        "Eslovaquia", "Croacia", "Estonia", "Letonia", "Lituania", "Islandia", "Bulgaria", "Chipre", "Malta",
        "Liechtenstein", "Mónaco", "Serbia", "Ucrania", "LIE", "MCO", "SRB", "UKR"),
    "Asia desarrollada" to listOf(
        "Japón", "Hong Kong", "Singapur"),
    "Asia emergente" to listOf(
        "Taiwán", "Corea del Sur", "China", "India", "Indonesia", "Tailandia", "Malasia", "Filipinas", "Vietnam",
        "Pakistán", "Macao", "Kazajistán", "Sri Lanka"),
    "Oceanía" to listOf(
        "Australia", "Nueva Zelanda"),
    "Oriente Medio y África" to listOf(
        "Israel", "Sudáfrica", "Arabia Saudí", "Emiratos Árabes", "Catar", "Kuwait", "Egipto", "Nigeria",
        "Marruecos", "Kenia", "Baréin", "Omán", "Jordania", "Mauricio", "MUS"))

private val regionPorPais = PAISES_POR_REGION.flatMap { (region, paises) -> paises.map { it to region } }.toMap()
private const val SIN_CLASIFICAR = "Sin clasificar"

private fun fracciones(filas: List<*>, rv: Double, nombre: (String) -> String): List<List<Any>>? {
    val pesos = linkedMapOf<String, Double>()
    for (fila in filas) {
        val (etiqueta, porcentaje) = (fila as? List<*>)?.takeIf { it.size == 2 } ?: return null
        val peso = rv * (porcentaje.numero() ?: return null) / 100
        if (peso == 0.0) continue
        val clave = if (etiqueta == "Resto") "Otros" else nombre(etiqueta.toString())
        pesos[clave] = (pesos[clave] ?: 0.0) + peso
    }
    if (pesos.values.any { it < 0 || !it.isFinite() }) return null
    val total = pesos.values.suma { it }
    if (1 - total > 1e-6) pesos[SIN_CLASIFICAR] = (pesos[SIN_CLASIFICAR] ?: 0.0) + (1 - total)
    return pesos.entries.sortedByDescending { it.value }.map { listOf(it.key, it.value / maxOf(total, 1.0)) }
}

/** Fracciones por región, país y sector sobre el valor completo del producto; null si no tiene sentido o no es válida. */
internal fun Posicion.composicion(): Campos? {
    if (cfg.tipo == "efectivo" || cfg.tipo == "deuda") return null
    val manual = cfg.expoManual as? Map<*, *>
    val datos = manual ?: cfg.exposicion as? Map<*, *>
    val paises = datos?.get("paises") as? List<*> ?: emptyList<Any>()
    val sectores = datos?.get("sectores") as? List<*> ?: emptyList<Any>()
    if (paises.isEmpty() && sectores.isEmpty()) {
        val materias = Regex("materias primas|commodit", RegexOption.IGNORE_CASE)
        val naturaleza = when {
            cfg.tipo == "cripto" -> "Criptoactivos"
            cfg.tipo == "commodity" || materias.containsMatchIn("$clase $tipo ${cfg.tipoDetalle}") -> "Materias primas"
            else -> null
        }
        val lugar = listOf(listOf(if (naturaleza == null) SIN_CLASIFICAR else "Global", 1))
        return mapOf("regiones" to lugar, "paises" to lugar, "sectores" to listOf(listOf(naturaleza ?: SIN_CLASIFICAR, 1)))
    }
    val rv = if (manual != null || datos?.get("rv") == null) 1.0 else datos["rv"].numero() ?: return null
    return mapOf(
        "regiones" to (fracciones(paises, rv) { if (it in PAISES_POR_REGION) it else regionPorPais[it] ?: "Otros" } ?: return null),
        "paises" to (fracciones(paises, rv) { if (manual != null && it in PAISES_POR_REGION) "$it (sin detallar)" else it } ?: return null),
        "sectores" to (fracciones(sectores, rv) { it } ?: return null))
}
