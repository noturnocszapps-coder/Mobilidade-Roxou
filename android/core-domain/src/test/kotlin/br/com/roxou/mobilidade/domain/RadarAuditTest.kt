package br.com.roxou.mobilidade.domain

import br.com.roxou.mobilidade.domain.model.Platform
import br.com.roxou.mobilidade.domain.offer.OcrLine
import br.com.roxou.mobilidade.domain.offer.OfferEvaluator
import br.com.roxou.mobilidade.domain.offer.OfferParser
import br.com.roxou.mobilidade.domain.offer.OfferRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Casos do relatório de auditoria do radar (27/11/2026). */
class RadarAuditTest {
    private fun l(t: String, top: Int, left: Int = 196, h: Int = 45) = OcrLine(t, left, top, left + 600, top + h)

    private fun uber(pickup: String, trip: String, header: String = "UberX") = listOf(
        l("R$ 0,00", 120, left = 420, h = 40), // contador de ganhos do topo da Uber
        l(header, 1069),
        l("R$ 16,58", 1165, left = 100, h = 124),
        l("* 4,95 (120)", 1327, left = 132),
        l(pickup, 1486),
        l("R. Luiz Antonio Chelse, Presidente", 1561),
        l("Prudente", 1621),
        l(trip, 1687),
        l("Av. Washington Luiz, 875,", 1765),
        l("Presidente Prudente", 1826),
        l("Aceitar", 1993, left = 438),
    )

    @Test fun r_por_hora_conta_busca_e_viagem() {
        val o = OfferParser.parse(uber("13 min (12 km)", "10 min (3.6 km)"), Platform.UBER)!!
        assertEquals(16_58L, o.fareCents)
        assertFalse(o.timeSuspect)
        val e = OfferEvaluator.evaluate(o, OfferRules())
        assertEquals(23, e.totalMinutes)
        assertEquals(106L, e.perKmCents) // R$ 16,58 / 15,6 km
        assertEquals(43_25L, e.perHourCents) // R$ 16,58 em 23 min
        assertFalse(e.timeEstimated)
    }

    @Test fun tempo_lido_sem_sentido_vira_estimativa() {
        // O OCR perdeu o "1" de "13 min": 12 km em 3 min seria 240 km/h.
        val o = OfferParser.parse(uber("3 min (12 km)", "10 min (3.6 km)"), Platform.UBER)!!
        assertTrue(o.timeSuspect)
        val e = OfferEvaluator.evaluate(o, OfferRules())
        assertTrue(e.timeEstimated)
        assertEquals(24 + 10, e.totalMinutes) // 12 km a 30 km/h = 24 min
        assertTrue(e.perHourCents < 30_00)
    }

    @Test fun variantes_da_uber_sao_lidas() {
        listOf("UberX", "Comfort", "Business Comfort", "Exclusivo", "Uber Adolescente", "Black").forEach { h ->
            val o = OfferParser.parse(uber("13 min (12 km)", "10 minutos (3.6 km)", h), Platform.UBER)
            assertEquals(h, 16_58L, o?.fareCents)
        }
    }

    @Test fun cartao_com_aviso_de_incluido_e_valor_por_km() {
        val lines = uber("5 min (1.8 km)", "12 min (4.2 km)", "Exclusivo") + listOf(
            l("+R$ 2,00 incluído", 1250, left = 100, h = 40),
            l("R$ 2,74/km", 1290, left = 520, h = 40),
        )
        val o = OfferParser.parse(lines, Platform.UBER)!!
        assertEquals(16_58L, o.fareCents)
    }

    @Test fun descobre_o_app_pelo_texto() {
        assertEquals(Platform.UBER, OfferParser.platformHint(listOf(l("UberX", 1), l("Exclusivo", 2))))
        assertEquals(Platform.UBER, OfferParser.platformHint(listOf(l("Uber Adolescente", 1))))
        assertEquals(Platform.NINETY_NINE, OfferParser.platformHint(listOf(l("0% de Taxa99 semanal", 1))))
        assertEquals(Platform.UBER, OfferParser.platformHint(listOf(l("Business Comfort", 1))))
        assertNull(OfferParser.platformHint(listOf(l("Rua Tal, 10", 1))))
    }

    /** Tela real da 99 depois do aceite (print do Fernando, 27/11 19:43): navegação até o embarque. */
    private val navegacao99 = listOf(
        l("457 m", 180), l("Rotatória", 280),
        l("Shopping Pão, Avenida Ademar de", 420), l("Barros, 830, Jardim Aviação", 470),
        l("Ir", 590), l("Street View", 760), l("2 min · 662 m", 1740), l("Chegue antes de 19:48", 1800),
    )

    @Test fun aceite_na_99_pela_navegacao() {
        val d = br.com.roxou.mobilidade.domain.offer.AcceptDetector
        assertTrue(d.looksAccepted(navegacao99))
        assertTrue(d.mentionsStreet(navegacao99, "Shopping Pão, Avenida Ademar de Barros, 830"))
        assertTrue(d.mentionsStreet(listOf(l("Rua Bartira, 110, Vila Maristela", 400)), "Rua Bartira, 110 , Vila Maristela"))
        assertFalse(d.mentionsStreet(navegacao99, "Rua João da Silva Espinhosa, 12, Uep5-S.2"))
    }

    @Test fun oferta_da_99_com_parada_e_negocia() {
        val parada = listOf(
            l("Dinheiro", 470, left = 87), l("R$11,40 1,1x", 590, left = 67, h = 100), l("R$1,62/km", 720, left = 67),
            l("0% de Taxa99 semanal", 860, left = 130), l("R$1,97 Tarifa base dinâmica incl.", 940, left = 130),
            l("Taxa de parada de R$0,70 inclusa", 1020, left = 130), l("4,94 · 768 corridas", 1160, left = 130),
            l("5 min (1,5 km)", 1370, left = 130), l("Rua São Sebastião, 517, Vila", 1420, left = 130), l("Machadinho", 1470, left = 130),
            l("1 parada(s)", 1550, left = 130), l("11 min (5,5 km)", 1630, left = 130),
            l("Rua João da Silva Espinhosa, 12,", 1690, left = 130), l("Uep5-S.2", 1745, left = 130),
        )
        val o = OfferParser.parse(parada, Platform.NINETY_NINE)!!
        assertEquals(11_40L, o.fareCents)
        assertEquals(1.5 + 5.5, o.pickupKm + o.tripKm, 1e-9)
        assertEquals(4.94, o.passengerRating!!, 1e-9)
        val e = OfferEvaluator.evaluate(o, OfferRules())
        assertEquals(163L, e.perKmCents)
        assertEquals(16, e.totalMinutes)
        val negocia = listOf(
            l("Negocia · Dinheiro", 550, left = 87), l("R$9,67", 680, left = 67, h = 110),
            l("4,96 · 313 corridas", 1010, left = 130), l("8 min (2,7 km)", 1150, left = 130),
            l("José Rainho Teixeira, 109 , Vila", 1200, left = 130), l("Marcondes", 1255, left = 130),
            l("13 min (7,5 km)", 1330, left = 130), l("Rua Francisco dos Santos", 1380, left = 130),
            l("Cavalheiro, 63, Uep5-S.2", 1435, left = 130), l("Aceitar por R$9,67", 1560, left = 270),
            l("R$10,15 R$10,44 R$10,64", 1700, left = 70),
        )
        val n = OfferParser.parse(negocia, Platform.NINETY_NINE)!!
        assertEquals(9_67L, n.fareCents)
        assertEquals(95L, OfferEvaluator.evaluate(n, OfferRules()).perKmCents)
    }

    /** Print do Fernando (27/11): "4 min (1.5 km)" lido como "4 min (15 km)" deu R$ 0,62/km. */
    @Test fun uber_ponto_decimal_perdido_no_ocr() {
        val lines = listOf(
            l("UberX", 1000), l("R$ 12,02", 1100, h = 120), l("* 5,00 (117)", 1260),
            l("4 min (15 km)", 1420), l("R. Tal, 10, Presidente Prudente", 1480),
            l("10 minutos (4.5 km)", 1620), l("Av. Outra, 20, Presidente Prudente", 1680),
            l("Tenho interesse", 1990),
        )
        val o = OfferParser.parse(lines, Platform.UBER)!!
        assertEquals(1.5, o.pickupKm, 1e-9)
        assertEquals(4.5, o.tripKm, 1e-9)
        val e = OfferEvaluator.evaluate(o, OfferRules())
        assertEquals(6.0, e.totalKm, 1e-9)
        assertEquals(14, e.totalMinutes)
        assertEquals(200L, e.perKmCents)
        assertFalse(e.timeEstimated)
    }

    /** Print do Fernando (27/11): esta saiu certa e tem que continuar igual. */
    @Test fun uber_com_ponto_lido_certo_nao_muda() {
        val lines = listOf(
            l("UberX", 1000), l("R$ 21,06", 1100, h = 120), l("* 4,95 (80)", 1260),
            l("10 min (5.9 km)", 1420), l("R. Tal, 10, Presidente Prudente", 1480),
            l("15 minutos (8.5 km)", 1620), l("Av. Outra, 20, Presidente Prudente", 1680),
            l("Tenho interesse", 1990),
        )
        val e = OfferEvaluator.evaluate(OfferParser.parse(lines, Platform.UBER)!!, OfferRules())
        assertEquals(14.4, e.totalKm, 1e-9)
        assertEquals(25, e.totalMinutes)
        assertEquals(146L, e.perKmCents)
        assertEquals(50_54L, e.perHourCents)
    }

    /** Print do Fernando (27/11): Comfort + Exclusivo, botão "Aceitar", endereço em 3 linhas. */
    @Test fun uber_comfort_exclusivo_com_botao_aceitar() {
        val lines = listOf(
            l("Comfort", 950, left = 165), l("Exclusivo", 950, left = 455), l("R$ 9,08", 1050, left = 96, h = 110),
            l("4,95 (23)", 1205, left = 190), l("Verificado", 1205, left = 530),
            l("6 min (2.5 km)", 1360), l("Rua Miguel Verderezzi di Colla,", 1430), l("Jardim Everest, Presidente", 1490),
            l("Prudente", 1550), l("5 minutos (1.6 km)", 1625), l("Rua Ricardo Anderson Cristófano,", 1695),
            l("385, Parque Residencial Carandá,", 1755), l("Presidente Prudente", 1815), l("Aceitar", 1990, left = 545),
        )
        assertEquals(Platform.UBER, OfferParser.platformHint(lines))
        val o = OfferParser.parse(lines, Platform.UBER)!!
        assertEquals(9_08L, o.fareCents)
        assertEquals(2.5, o.pickupKm, 1e-9)
        assertEquals(1.6, o.tripKm, 1e-9)
        assertEquals(11, o.pickupMinutes + o.tripMinutes)
        assertTrue(o.dropoffAddress!!.startsWith("Rua Ricardo Anderson Cristófano, 385"))
    }

    /** Print do Fernando (27/11): Uber com a passageira a bordo mostra "Destino de <nome>". */
    @Test fun uber_destino_de_passageiro_e_viagem_em_andamento() {
        val lines = listOf(l("Navegar", 1750), l("5 min", 2000), l("2,3 km", 2000, left = 600), l("Destino de Maria", 2080))
        assertTrue(br.com.roxou.mobilidade.domain.offer.AcceptDetector.looksOnTrip(lines))
        assertFalse(br.com.roxou.mobilidade.domain.offer.AcceptDetector.looksOnTrip(listOf(l("Embarque de Maria", 2080))))
    }

    /** Print do Fernando (27/11): Comfort Exclusivo R$ 29,03, embarque só com a cidade, 0.1 km. */
    @Test fun uber_exclusivo_embarque_so_com_cidade() {
        val lines = listOf(
            l("Presidente", 180, left = 460), l("Prudente", 240, left = 470), l("270", 340, left = 270),
            l("Comfort", 1060, left = 165), l("Exclusivo", 1060, left = 455), l("R$ 29,03", 1170, left = 96, h = 110),
            l("4,91 (389)", 1330, left = 190), l("Verificado", 1330, left = 560),
            l("1 min (0.1 km)", 1480), l("Presidente Prudente", 1550), l("14 minutos (9.3 km)", 1620),
            l("Rua Ribeiro de Barros, 860,", 1690), l("Presidente Prudente, Presidente", 1750), l("Prudente", 1810),
            l("Aceitar", 2000, left = 450),
        )
        assertEquals(Platform.UBER, OfferParser.platformHint(lines))
        val o = OfferParser.parse(lines, Platform.UBER)!!
        assertEquals(29_03L, o.fareCents)
        assertEquals(9.4, o.pickupKm + o.tripKm, 1e-9)
        assertEquals(15, o.pickupMinutes + o.tripMinutes)
        assertEquals(4.91, o.passengerRating!!, 1e-9)
    }

    /** Registro exportado de 28/11: erros do OCR vistos na rua. */
    @Test fun erros_do_ocr_do_registro_de_28_11() {
        // "910 min": ícone lido como 9 na frente de "10 min".
        val a = OfferParser.parse(listOf(
            l("R$12,20", 1000, h = 110), l("3 min (0,7 km)", 1300), l("Rua A, 1", 1360), l("910 min (5,6 km)", 1500), l("Rua B, 2", 1560),
        ), Platform.NINETY_NINE)!!
        assertEquals(10, a.tripMinutes)
        // Linha repetida pelo OCR: a viagem não pode virar cópia da busca.
        val b = OfferParser.parse(listOf(
            l("R$ 30,03", 1000, h = 110), l("3 min (0.9 km)", 1300), l("3 min (0.9 km)", 1305), l("Rua A, 1", 1360),
            l("29 minutos (13.8 km)", 1500), l("Rua B, 2", 1560),
        ), Platform.UBER)!!
        assertEquals(13.8, b.tripKm, 1e-9)
        assertEquals(29, b.tripMinutes)
        // "R$ 12,0l" e "4.1l km": letra l no lugar do 1.
        val c = OfferParser.parse(listOf(
            l("R$ 13,0l", 1000, h = 110), l("8 min (4.1l km)", 1300), l("Rua A, 1", 1360), l("14 minutos (41 km)", 1500), l("Rua B, 2", 1560),
        ), Platform.UBER)!!
        assertEquals(13_01L, c.fareCents)
        assertEquals(4.11, c.pickupKm, 1e-9)
        assertEquals(4.1, c.tripKm, 1e-9) // ponto perdido: 41 km em 14 min é impossível
    }

    @Test fun uber_indo_buscar_e_aceite() {
        val d = br.com.roxou.mobilidade.domain.offer.AcceptDetector
        assertTrue(d.looksAccepted(listOf(l("4 min", 2000), l("Embarque de Maria", 2080))))
    }

    /** Registro de 28/11 18:03 (99 Negocia): ícone do relógio lido como 9 ("94min", "98min") e "(1,4" sem km. */
    @Test fun noventa_e_nove_relogio_lido_como_9() {
        val lines = listOf(
            l("X Não afeta a TA", 400), l("R$ 8,26", 560, left = 67, h = 110), l("R$1,77/km", 720, left = 67),
            l("0% de Taxa99 semanal", 860, left = 130), l("t 4,90 · 210 corridas", 1000, left = 130),
            l("94min (1,4", 1150, left = 130), l("Rua Tal, 10, Vila", 1200, left = 130),
            l("98min (3,3 km)", 1330, left = 130), l("Rua Outra, 20, Centro", 1380, left = 130),
            l("Aceitar por R$8,26", 1560, left = 270),
        )
        val o = OfferParser.parse(lines, Platform.NINETY_NINE)!!
        assertEquals(8_26L, o.fareCents)
        assertEquals(4, o.pickupMinutes)
        assertEquals(1.4, o.pickupKm, 1e-9)
        assertEquals(8, o.tripMinutes)
        assertEquals(3.3, o.tripKm, 1e-9)
        assertFalse(o.timeSuspect)
        // Viagem longa de verdade (92 min, 60 km) não muda.
        val longa = lines.map { if (it.text.startsWith("98min")) it.copy(text = "92 min (60 km)") else it }
        assertEquals(92, OfferParser.parse(longa, Platform.NINETY_NINE)!!.tripMinutes)
    }

    /** Registro de 28/11 17:20 (99 Negocia): valor grande ilegível, "$" lido como "S"; vale o "Aceitar por". */
    @Test fun noventa_e_nove_valor_pelo_botao_aceitar_por() {
        val lines = listOf(
            l("RST42/km", 720, left = 67), l("0 0% de Taxa 99 semanal", 860, left = 130), l("4,96 116 corr", 1000, left = 130),
            l("4 min (1,0 km)", 1150, left = 130), l("Rua Tal, 10, Vila", 1200, left = 130),
            l("6 min (2,2 km)", 1330, left = 130), l("Rua Outra, 20, Centro", 1380, left = 130),
            l("Aceitar por R$8,27", 1560, left = 270), l("l RS8,68 RS9,10 R$951", 1700, left = 70),
        )
        val o = OfferParser.parse(lines, Platform.NINETY_NINE)!!
        assertEquals(8_27L, o.fareCents)
        assertEquals(3.2, o.pickupKm + o.tripKm, 1e-9)
        assertEquals("R$8,68 R$9,10", OfferParser.fixOcr("RS8,68 RS9,10"))
    }
}
