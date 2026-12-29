package com.mipatrimonio.app.domain.notifications

private val changingParts = Regex(
    """\p{Nd}+(?:[.,:/\- ]\p{Nd}+)*|\b(?:enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|setiembre|octubre|noviembre|diciembre|lunes|martes|miercoles|jueves|viernes|sabado|domingo)\b"""
)
private val abbreviatedMonth = Regex("""(?<=\d)(?: de |[ /-])(?:ene|feb|mar|abr|may|jun|jul|ago|sep|sept|oct|nov|dic)\b\.?""")
private val zeroAmount = Regex("""(?:[€$£]\s*[+-]?0+(?:[.,]0+)?(?!\d|[.,]\d)|(?<!\d)[+-]?0+(?:[.,]0+)?\s*(?:[€$£]|eur(?:os?)?\b|usd\b|gbp\b|dolar(?:es)?\b|libras?\b))""")
private val signedMark = Regex("""[+\-−] *¤""")
private val repeatedMarks = Regex("""¤(?:[ .,:/\-]*¤)+""")
private val spaces = Regex("""[\s\p{Z}]+""")
private val trailingPunctuation = Regex("""[\p{P}\s]+$""")

fun notificationSkeleton(text: String): String {
    val ranges = mutableListOf<IntRange>()
    for ((_, _, range) in NotificationAmountRecognizer.findAll(text)) {
        val previous = ranges.lastOrNull()
        if (previous != null && range.first <= previous.last) {
            ranges[ranges.lastIndex] = previous.first..maxOf(previous.last, range.last)
        } else {
            ranges.add(range)
        }
    }
    val masked = StringBuilder(text)
    for (range in ranges.asReversed()) masked.replace(range.first, range.last + 1, "¤")
    val skeleton = normalizeNotificationText(masked.toString()).trim().replace(spaces, " ")
        .replace(zeroAmount, "¤").replace(signedMark, "¤")
        .replace(abbreviatedMonth, " ¤").replace(changingParts, "¤").replace(repeatedMarks, "¤").replace(trailingPunctuation, "")
    return if (skeleton.any(Char::isLetter)) skeleton else text
}
