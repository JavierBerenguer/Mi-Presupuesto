package com.mipatrimonio.app.domain.notifications

import org.junit.Assert.*
import org.junit.Test

internal fun remarkCases(): List<Pair<String, NotificationTemplate>> {
    fun sample(text: String, key: String, variable: String, amount: String? = null): Pair<String, NotificationTemplate> {
        fun range(value: String) = text.indexOf(value).let { it..it + value.lastIndex }
        return text to NotificationTemplateBuilder.build(text, range(key), range(variable),
            amount?.let { text.lastIndexOf(it)..text.lastIndexOf(it) + it.lastIndex })
    }
    return listOf(
        sample("Pago de 4 € al comercio Sol", "Pago", "Sol"),
        sample("Pago de 4 € al comercio Sol", "al comercio", "Sol"),
        sample("Gastaste 3,75 € en CHANGLONET, S.L.", "Gastaste 3,75 € en", "CHANGLONET,"),
        sample("Dividendo recibido\nASML ha pagado hoy un dividendo de 1,88 € por acción. Has recibido 0,01 €.",
            "Dividendo recibido", "ASML", "0,01 €"),
        sample("Has recibido 0,01 € de ASML: 1,88 € por acción.", "por acción", "ASML:"),
        sample("Pago de 2,00 € con comisión de 0,10 € en BAR PEPE", "Pago de 2,00 € con comisión de 0,10 € en", "BAR PEPE"),
        sample("Has pagado 1,60 € a LOOMISP*CAFETERIA PARA", "Has pagado", "LOOMISP*CAFETERIA PARA"),
        sample("Tu plan de inversión en MSCI World 2x de 150 € se va a ejecutar", "Tu plan de inversión en", "MSCI World 2x"),
        sample("Gastaste 3,75 € en Tienda", "Gastaste", "Tienda"),
        sample("3,75 € gastados en Tienda", "3,75 € gastados", "Tienda"),
        sample("Gastaste 3,75 € en Tienda", "75 € en", "Tienda"),
        sample("Saldo +3,75 €; después 9,00 € en Tienda", "Saldo", "Tienda"),
        sample("Ana cobra 2 € y 2 € hoy", "hoy", "Ana", "2 €"),
        sample("Pago a Javier Sabater de 5 €", "Pago a", "Javier"),
        sample("Pago a Javier Sabater de 5 €", "Pago a", "Javier Sabater"),
    )
}

class NotificationTemplateEngineTest {
    @Test fun reconstruyeCadaPlantillaDesdeLosRangosCapturados() {
        for ((text, template) in remarkCases()) {
            val marks = requireNotNull(NotificationTemplateMatcher.marks(template, text)) { text }
            val rebuilt = NotificationTemplateBuilder.build(text, marks.key, marks.variable, marks.amount)
            val expected = requireNotNull(NotificationTemplateMatcher.match(template, text))
            assertEquals(text, expected, NotificationTemplateMatcher.match(rebuilt, text))
            assertEquals(text, template.segments.count { it == TemplateSegment.OtherAmount },
                rebuilt.segments.count { it == TemplateSegment.OtherAmount })
        }
    }


    @Test fun dosEspaciosNoFormanUnaVariable() {
        val template = NotificationTemplate(listOf(
            TemplateSegment.Literal("Pago "), TemplateSegment.Variable, TemplateSegment.Amount,
        ))
        assertNull(NotificationTemplateMatcher.match(template, "Pago  5 €"))
    }

    @Test fun marcaLiteralInicialOInteriorMasLargo() {
        val text = "Pago de 4 € al comercio Sol"
        val first = NotificationTemplateBuilder.build(text, 0..3, 24..26)
        assertEquals("Pago de", text.substring(requireNotNull(NotificationTemplateMatcher.marks(first, text)).key).trim())
        val middle = NotificationTemplateBuilder.build(text, 12..22, 24..26)
        assertEquals("al comercio", text.substring(requireNotNull(NotificationTemplateMatcher.marks(middle, text)).key).trim())
    }

    @Test fun `clave que contiene importe construye plantilla y reconoce comercios`() {
        val text = "Gastaste 3,75 € en CHANGLONET, S.L."
        val template = NotificationTemplateBuilder.build(
            text,
            text.indexOf("Gastaste")..(text.indexOf(" en ") + " en".lastIndex),
            text.indexOf("CHANGLONET,")..(text.indexOf("CHANGLONET,") + "CHANGLONET,".lastIndex),
        )

        assertEquals(
            listOf(
                TemplateSegment.Literal("Gastaste "),
                TemplateSegment.Amount,
                TemplateSegment.Literal(" en "),
                TemplateSegment.Variable,
            ),
            template.segments,
        )
        val mercadona = NotificationTemplateMatcher.match(template, "Gastaste 12,40 € en MERCADONA")
        assertEquals("MERCADONA", mercadona?.variableText)
        assertEquals(1_240L, mercadona?.amount?.amountMinor)
        assertEquals("EUR", mercadona?.amount?.currency)
        val original = NotificationTemplateMatcher.match(template, text)
        assertEquals("CHANGLONET, S.L.", original?.variableText)
        assertEquals(375L, original?.amount?.amountMinor)
        assertNull(NotificationTemplateMatcher.match(template, "Has recibido 5,00 € de Ana"))
    }

    @Test fun `dividendo con varios importes usa el elegido y el otro coincide con cualquier importe`() {
        val text = "Dividendo recibido\nASML ha pagado hoy un dividendo de 1,88 € por acción. Has recibido 0,01 €."
        val received = text.indexOf("0,01")
        val template = NotificationTemplateBuilder.build(
            text,
            0..text.indexOf("recibido") + "recibido".lastIndex,
            text.indexOf("ASML")..text.indexOf("ASML") + 3,
            received..received + 3,
        )

        assertEquals(
            listOf(
                TemplateSegment.Literal("Dividendo recibido\n"), TemplateSegment.Variable,
                TemplateSegment.Literal(" ha pagado hoy un dividendo de "), TemplateSegment.OtherAmount,
                TemplateSegment.Literal(" por acción. Has recibido "), TemplateSegment.Amount,
            ),
            template.segments,
        )
        val original = NotificationTemplateMatcher.match(template, text)
        assertEquals("ASML", original?.variableText)
        assertEquals(1L, original?.amount?.amountMinor)
        val other = NotificationTemplateMatcher.match(
            template, "Dividendo recibido\nApple ha pagado hoy un dividendo de 0,22 € por acción. Has recibido 3,40 €.",
        )
        assertEquals("Apple", other?.variableText)
        assertEquals(340L, other?.amount?.amountMinor)
        assertNull(NotificationTemplateMatcher.match(template, "Dividendo recibido\nApple ha pagado hoy. Has recibido 3,40 €."))
    }

    @Test fun `sin elegir importe usa el primero y los demas no quedan fijos en el patron`() {
        val text = "Has recibido 0,01 € de ASML: 1,88 € por acción."
        val withOther = NotificationTemplateBuilder.build(text, text.indexOf("por")..text.lastIndex - 1, text.indexOf("ASML:")..text.indexOf("ASML:") + 4)
        assertEquals(1L, NotificationTemplateMatcher.match(withOther, text)?.amount?.amountMinor)
        assertEquals(listOf(TemplateSegment.Amount, TemplateSegment.Literal(" de "), TemplateSegment.Variable,
            TemplateSegment.Literal(" "), TemplateSegment.OtherAmount, TemplateSegment.Literal(" por acción")), withOther.segments)
        val match = NotificationTemplateMatcher.match(withOther, "Has recibido 2,00 € de KO: 0,51 € por acción.")
        assertEquals(200L, match?.amount?.amountMinor)
        assertEquals("KO", match?.variableText)
    }

    @Test fun `texto clave que incluye otro importe lo convierte en otro importe`() {
        val text = "Pago de 2,00 € con comisión de 0,10 € en BAR PEPE"
        val template = NotificationTemplateBuilder.build(
            text, 0..text.indexOf(" en") + 2, text.indexOf("BAR")..text.lastIndex, text.indexOf("2,00")..text.indexOf("2,00"),
        )
        assertEquals(
            listOf(
                TemplateSegment.Literal("Pago de "), TemplateSegment.Amount, TemplateSegment.Literal(" con comisión de "),
                TemplateSegment.OtherAmount, TemplateSegment.Literal(" en "), TemplateSegment.Variable,
            ),
            template.segments,
        )
        val match = NotificationTemplateMatcher.match(template, "Pago de 7,50 € con comisión de 0,25 € en KIOSKO")
        assertEquals(750L, match?.amount?.amountMinor)
        assertEquals("KIOSKO", match?.variableText)
    }

    @Test fun `importe elegido que no existe se rechaza`() {
        val text = "Has pagado 1,60 € a CAFE"
        assertThrows(IllegalArgumentException::class.java) {
            NotificationTemplateBuilder.build(text, 0..9, text.indexOf("CAFE")..text.lastIndex, 0..2)
        }
    }

    @Test fun `plantilla con otro importe se guarda y se recupera`() {
        val template = NotificationTemplate(listOf(
            TemplateSegment.Literal("de "), TemplateSegment.OtherAmount, TemplateSegment.Literal(" recibido "),
            TemplateSegment.Amount, TemplateSegment.Literal(" "), TemplateSegment.Variable,
        ))
        assertEquals(template, NotificationTemplateJson.decode(NotificationTemplateJson.encode(template)))
    }

    @Test fun `construye pago con conector y captura variable final`() {
        val text = "Has pagado 1,60 € a LOOMISP*CAFETERIA PARA"
        val template = NotificationTemplateBuilder.build(text, 0..9, text.indexOf("LOOM")..text.lastIndex)
        assertEquals(listOf(TemplateSegment.Literal("Has pagado "), TemplateSegment.Amount,
            TemplateSegment.Literal(" a "), TemplateSegment.Variable), template.segments)
        assertEquals("Loomisp*Cafeteria Para", NotificationTemplateMatcher.match(template, "Prefijo HAS PAGADO  1,60 € a Loomisp*Cafeteria Para!!!")?.variableText)
    }

    @Test fun `tolera sufijo cambiante y variable antes del importe`() {
        val text = "Tu plan de inversión en MSCI World 2x de 150 € se va a ejecutar"
        val variable = text.indexOf("MSCI")..text.indexOf(" de 150") - 1
        val template = NotificationTemplateBuilder.build(text, 0..text.indexOf("MSCI") - 2, variable)
        val match = NotificationTemplateMatcher.match(template, "Aviso: TU PLAN DE INVERSION EN  MSCI World 2x de 150 € mañana")
        assertEquals("MSCI World 2x", match?.variableText)
        assertEquals(15_000L, match?.amount?.amountMinor)
    }

    @Test fun `normaliza comercio y elige estructura mas especifica y antigua en empate`() {
        assertEquals(normalizeVariable("  CAFÉ   París "), normalizeVariable("cafe paris"))
        assertEquals(normalizeVariable("CHANGLONET, S.L"), normalizeVariable("CHANGLONET, S.L."))
        val generic = structure("g", 1, NotificationTemplate(listOf(TemplateSegment.Literal("pagado "), TemplateSegment.Amount, TemplateSegment.Literal(" "), TemplateSegment.Variable)))
        val specific = structure("s", 2, NotificationTemplate(listOf(TemplateSegment.Literal("has pagado "), TemplateSegment.Amount, TemplateSegment.Literal(" "), TemplateSegment.Variable)))
        assertEquals("s", NotificationTemplateMatcher.select(listOf(generic, specific), "has pagado 1 € Tienda")?.first?.id)
        assertEquals("g", NotificationTemplateMatcher.select(listOf(generic, generic.copy(id = "new", createdAt = 2)), "pagado 1 € Tienda")?.first?.id)
    }

    @Test fun `sentidos y signos se reconocen sin coma flotante`() {
        val plus = NotificationAmountRecognizer.first("Abono +10 EUR")!!
        val minus = NotificationAmountRecognizer.first("Cargo -10 EUR")!!
        val unsigned = NotificationAmountRecognizer.first("Cargo 10 EUR")!!
        assertTrue(plus.hasExplicitPlus); assertTrue(minus.hasExplicitMinus); assertFalse(unsigned.hasExplicitPlus)
        assertEquals(1_000L, plus.amountMinor)
        assertEquals(ProposalKind.INGRESO, NotificationDirection.SEGUN_SIGNO.kindFor(plus))
        assertEquals(ProposalKind.GASTO, NotificationDirection.SEGUN_SIGNO.kindFor(minus))
        assertEquals(ProposalKind.GASTO, NotificationDirection.SEGUN_SIGNO.kindFor(unsigned))
        assertEquals(ProposalKind.INGRESO, NotificationDirection.INGRESO.kindFor(unsigned))
    }

    @Test fun `json conserva segmentos y rechaza plantilla sin clave o importe`() {
        val template = NotificationTemplate(listOf(TemplateSegment.Literal("Pago "), TemplateSegment.Amount, TemplateSegment.Variable))
        assertEquals(template, NotificationTemplateJson.decode(NotificationTemplateJson.encode(template)))
        assertFalse(NotificationTemplate(listOf(TemplateSegment.Amount, TemplateSegment.Variable)).isValid)
        assertFalse(NotificationTemplate(listOf(TemplateSegment.Literal("Pago"), TemplateSegment.Variable)).isValid)
    }

    @Test fun `mantiene clave antes del importe y admite importe al principio o final`() {
        val text = "Gastaste 3,75 € en Tienda"
        val variable = text.indexOf("Tienda")..text.lastIndex

        assertEquals(
            listOf(
                TemplateSegment.Literal("Gastaste "), TemplateSegment.Amount,
                TemplateSegment.Literal(" en "), TemplateSegment.Variable,
            ),
            NotificationTemplateBuilder.build(text, 0.."Gastaste".lastIndex, variable).segments,
        )
        assertEquals(
            listOf(
                TemplateSegment.Literal("Gastaste "), TemplateSegment.Amount,
                TemplateSegment.Literal(" en "), TemplateSegment.Variable,
            ),
            NotificationTemplateBuilder.build(text, 0..text.indexOf(" €") + 1, variable).segments,
        )

        val amountFirst = "3,75 € gastados en Tienda"
        assertEquals(
            listOf(
                TemplateSegment.Amount, TemplateSegment.Literal(" gastados en "), TemplateSegment.Variable,
            ),
            NotificationTemplateBuilder.build(
                amountFirst,
                0..(amountFirst.indexOf(" gastados") + " gastados".lastIndex),
                amountFirst.indexOf("Tienda")..amountFirst.lastIndex,
            ).segments,
        )
    }

    @Test fun `amplia clave que corta el importe completo`() {
        val text = "Gastaste 3,75 € en Tienda"
        val amount = NotificationAmountRecognizer.first(text)!!
        val template = NotificationTemplateBuilder.build(
            text,
            (amount.range.first + 2)..(text.indexOf(" en ") + " en".lastIndex),
            text.indexOf("Tienda")..text.lastIndex,
        )

        assertEquals(
            listOf(TemplateSegment.Amount, TemplateSegment.Literal(" en "), TemplateSegment.Variable),
            template.segments,
        )
    }

    @Test fun `informa por separado ausencia de importe variable con importe y solapamiento`() {
        assertBuildError(
            "No se ha detectado ningún importe en la notificación",
            "Gastaste en Tienda",
            0..7,
            12..17,
        )
        val text = "Gastaste 3,75 € en Tienda"
        val amount = NotificationAmountRecognizer.first(text)!!.range
        assertBuildError("El texto variable no puede incluir el importe", text, 0..7, amount)
        assertBuildError("El texto clave y el variable no pueden solaparse", text, 0..7, 5..7)
    }

    @Test fun `usa el primer importe aunque tenga signo mas y haya varias cantidades`() {
        val text = "Saldo +3,75 €; después 9,00 € en Tienda"
        val template = NotificationTemplateBuilder.build(
            text,
            0.."Saldo".lastIndex,
            text.indexOf("Tienda")..text.lastIndex,
        )

        assertEquals(
            listOf(
                TemplateSegment.Literal("Saldo "), TemplateSegment.Amount,
                TemplateSegment.Literal("; después "), TemplateSegment.OtherAmount,
                TemplateSegment.Literal(" en "), TemplateSegment.Variable,
            ),
            template.segments,
        )
        val match = NotificationTemplateMatcher.match(template, text)
        assertTrue(match?.amount?.hasExplicitPlus == true)
        assertEquals(375L, match?.amount?.amountMinor)
    }

    @Test fun `json anterior sigue decodificando y coincidiendo`() {
        val json = """[{"type":"LITERAL","text":"Gastaste "},{"type":"IMPORTE"},{"type":"LITERAL","text":" en "},{"type":"VARIABLE"}]"""
        val template = NotificationTemplateJson.decode(json)

        val match = NotificationTemplateMatcher.match(template, "Gastaste 12,40 € en MERCADONA")

        assertEquals("MERCADONA", match?.variableText)
        assertEquals(1_240L, match?.amount?.amountMinor)
    }

    @Test fun esqueletoNormalizaFechasPeroConservaCifrasAisladas() {
        assertEquals(notificationSkeleton("Tu recibo de 45,30 € se cargará el miércoles 5 de enero."),
            notificationSkeleton("TU  RECIBO de 52,10 € se cargara el jueves 6 de febrero"))
        assertEquals(notificationSkeleton("Aviso 30/12/2026"), notificationSkeleton("Aviso 1-1-2027!"))
        assertNotEquals(notificationSkeleton("123"), notificationSkeleton("456"))
        assertNotEquals(notificationSkeleton("123."), notificationSkeleton("123"))
    }

    @Test fun importesSolapadosConservanDestinatario() {
        val prefix = "Pago 100,00 €\n100,00 € a "
        assertNotEquals(notificationSkeleton(prefix + "Ana"), notificationSkeleton(prefix + "Eva"))
    }

    @Test fun importeCeroTambienSeEnmascara() {
        assertEquals(notificationSkeleton("Saldo 0,00 €"), notificationSkeleton("Saldo 3,00 €"))
    }

    @Test fun mesAbreviadoSoloTrasNumero() {
        assertEquals(notificationSkeleton("Pago 5 ene 2027"), notificationSkeleton("Pago 5 feb 2027"))
        assertEquals(notificationSkeleton("Pago 05-ene-2027"), notificationSkeleton("Pago 5 de feb"))
        assertEquals(notificationSkeleton("Compra 5 €\n0,00 € de comisión"), notificationSkeleton("Compra 5 €\n1,00 € de comisión"))
        assertEquals(notificationSkeleton("Compra 5 €\n00:15 h"), notificationSkeleton("Compra −7 €\n10:15 h"))
        assertNotEquals(notificationSkeleton("Pago ene"), notificationSkeleton("Pago feb"))
    }

    @Test fun signoAntesDeDivisa() {
        assertEquals(notificationSkeleton("Pago -€5"), notificationSkeleton("Pago €5"))
    }

    @Test fun signoSeparadoDelImporte() {
        assertEquals(notificationSkeleton("Pago - 5 €"), notificationSkeleton("Pago 5 €"))
    }

    @Test fun marcaSegundoImporteRepetidoYClaveFinal() {
        val text = "Ana cobra 2 € y 2 € hoy"
        val template = NotificationTemplateBuilder.build(text, text.indexOf("hoy")..text.lastIndex,
            0..2, text.lastIndexOf("2 €")..text.lastIndex)
        val marks = requireNotNull(NotificationTemplateMatcher.marks(template, text))
        assertEquals("Ana", text.substring(marks.variable))
        assertEquals("hoy", text.substring(marks.key).trim())
        assertEquals(text.lastIndexOf("2 €"), marks.amount.first)
    }

    @Test fun previsualizaReglaDesactivadaYBloqueaColisionesYDivisiones() {
        val text = "Pago a Javier Sabater de 5 €"
        val original = NotificationTemplateBuilder.build(text, 0..5, 7..12)
        val updated = NotificationTemplateBuilder.build(text, 0..5, 7..20)
        val rule = NotificationRule("r", "s", "javier", "Javier", enabled = false, createdAt = 1, updatedAt = 1)
        val record = NotificationRecord("a", "bank", 1, text, 500, "EUR", "s", null, "Javier",
            NotificationRecordStatus.AUTOMATIZADA, "t", 1)
        val revision = TemplateRevision(structure("s", 1, original), listOf(rule), listOf(record))
        assertNull(revision.copy(records = emptyList()).example(null))
        assertEquals(record, revision.example(rule))
        assertEquals("Javier Sabater", revision.effect("a", updated).renames["r"])
        val other = rule.copy(id = "b", variableKey = "javier sabater", variableDisplay = "Javier Sabater")
        assertEquals(RevisionProblem.COLLISION, revision.copy(rules = listOf(rule, other)).effect("a", updated).problem)
        val second = record.copy(id = "b", text = text.replace("Sabater", "Soto"))
        assertEquals(RevisionProblem.SPLIT, revision.copy(records = listOf(record, second)).effect("a", updated).problem)
        assertEquals(RevisionProblem.EXAMPLE, revision.effect("missing", updated).problem)
    }

    private fun amazonRevision(): TemplateRevision {
        val template = NotificationTemplateBuilder.build("Pago 5 € a Amazon", 0..3, 11..16)
        val rule = NotificationRule("r", "s", "amazon", "Amazon", createdAt = 1, updatedAt = 1)
        val old = NotificationRecord("a", "bank", 3, "Pago 5 € a Amazon Mkt", 500, "EUR", "s", "r",
            "Amazon Mkt", NotificationRecordStatus.AUTOMATIZADA, "t", 3)
        val recent = old.copy(id = "b", text = "Pago 5 € a Amazon", postedAt = 2, variableText = "AMAZON", ruleId = null)
        return TemplateRevision(structure("s", 1, template), listOf(rule),
            listOf(old, recent, recent.copy(id = "c", postedAt = 1)))
    }

    @Test fun reglaEditadaDeAmazonMktAAmazonUsaSoloElNombreActual() {
        val revision = amazonRevision()
        assertEquals("b", revision.example(revision.rules.single())?.id)
        val effect = revision.effect("b", revision.structure.template)
        assertNull(effect.problem)
        assertTrue(effect.renames.isEmpty())
    }

    @Test fun nuevaReglaAmazonRecuperaRegistrosDeLaEditadaAPrime() {
        val base = amazonRevision()
        val prime = base.rules.single().copy(variableKey = "amazon prime", variableDisplay = "Amazon Prime")
        val amazon = base.rules.single().copy(id = "new")
        val revision = base.copy(rules = listOf(prime, amazon),
            records = base.records.drop(1).map { it.copy(ruleId = prime.id) })
        assertNull(revision.example(prime))
        assertEquals("b", revision.example(amazon)?.id)
        val effect = revision.effect("b", revision.structure.template)
        assertNull(effect.problem)
        assertTrue(effect.renames.isEmpty())
    }

    private fun assertBuildError(expected: String, text: String, keyRange: IntRange, variableRange: IntRange) {
        val error = assertThrows(IllegalArgumentException::class.java) {
            NotificationTemplateBuilder.build(text, keyRange, variableRange)
        }
        assertEquals(expected, error.message)
    }

    private fun structure(id: String, createdAt: Long, template: NotificationTemplate) = NotificationStructure(
        id, "bank", id, template, createdAt = createdAt, updatedAt = createdAt,
    )
}
