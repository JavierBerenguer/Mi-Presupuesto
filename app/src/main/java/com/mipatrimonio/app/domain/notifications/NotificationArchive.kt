package com.mipatrimonio.app.domain.notifications

private val changingParts = Regex(
    """\p{Nd}+(?:[.,:/\- ]\p{Nd}+)*|\b(?:enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|setiembre|octubre|noviembre|diciembre|lunes|martes|miercoles|jueves|viernes|sabado|domingo)\b"""
)
private val spaces = Regex("""[\s\p{Z}]+""")
private val trailingPunctuation = Regex("""[\p{P}\s]+$""")

fun notificationSkeleton(text: String): String {
    val masked = StringBuilder(text)
    NotificationAmountRecognizer.findAll(text).asReversed().forEach {
        masked.replace(it.range.first, it.range.last + 1, "¤")
    }
    val normalized = normalizeNotificationText(masked.toString()).trim().replace(spaces, " ")
    val skeleton = normalized.replace(changingParts, "¤").replace(trailingPunctuation, "")
    return if (skeleton.any(Char::isLetter)) skeleton else text
}
