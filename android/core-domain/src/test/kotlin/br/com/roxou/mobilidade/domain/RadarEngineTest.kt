package br.com.roxou.mobilidade.domain

import br.com.roxou.mobilidade.domain.model.Platform
import br.com.roxou.mobilidade.domain.offer.OcrLine
import br.com.roxou.mobilidade.domain.radar.RadarEngine
import br.com.roxou.mobilidade.domain.radar.RadarEngine.Effect
import br.com.roxou.mobilidade.domain.radar.RadarEngine.Mode
import br.com.roxou.mobilidade.domain.radar.RadarEngine.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Simulações do Radar com as telas reais já registradas pelo Fernando (prints e registros de 27 e 28/11).
 * Cada teste é uma situação da rua, do começo ao fim: oferta chega, sai, aceita ou recusa, corrida anda.
 * O GitHub roda tudo antes de gerar o APK: se uma situação quebrar, o APK não sai.
 */
class RadarEngineTest {

    // ----- Telas reais (texto como o OCR entrega) -----------------------------------------------

    private fun l(t: String, top: Int, left: Int = 196, h: Int = 45) = OcrLine(t, left, top, left + 600, top + h)

    /** UberX R$ 21,06 (print de 27/11, lido certo). */
    private val uberX = listOf(
        l("UberX", 1000), l("R$ 21,06", 1100, h = 120), l("* 4,95 (80)", 1260),
        l("10 min (5.9 km)", 1420), l("R. Luiz Antonio Chelse, 10, Presidente Prudente", 1480),
        l("15 minutos (8.5 km)", 1620), l("Av. Washington Luiz, 875, Presidente Prudente", 1680),
        l("Aceitar", 1990),
    )

    /** Comfort Exclusivo R$ 29,03 (print de 28/11): variante que às vezes vem sem a marca do cartão. */
    private val exclusivo = listOf(
        l("Comfort", 1060, left = 165), l("Exclusivo", 1060, left = 455), l("R$ 29,03", 1170, left = 96, h = 110),
        l("4,91 (389)", 1330, left = 190), l("1 min (0.1 km)", 1480), l("Presidente Prudente", 1550),
        l("14 minutos (9.3 km)", 1620), l("Rua Ribeiro de Barros, 860,", 1690), l("Presidente Prudente", 1750),
        l("Aceitar", 2000, left = 450),
    )

    /** 99 R$ 11,40 com parada (print de 27/11). */
    private val oferta99 = listOf(
        l("R$11,40 1,1x", 590, left = 67, h = 100), l("R$1,62/km", 720, left = 67),
        l("0% de Taxa99 semanal", 860, left = 130), l("4,94 · 768 corridas", 1160, left = 130),
        l("5 min (1,5 km)", 1370, left = 130), l("Rua São Sebastião, 517, Vila", 1420, left = 130), l("Machadinho", 1470, left = 130),
        l("11 min (5,5 km)", 1630, left = 130), l("Rua João da Silva Espinhosa, 12,", 1690, left = 130), l("Uep5-S.2", 1745, left = 130),
    )

    /** A mesma 99, relida com "910 min" (registro de 28/11 02:13). */
    private val oferta99Ruim = oferta99.map { if (it.text == "11 min (5,5 km)") it.copy(text = "911 min (5,5 km)") else it }

    private val uberOnline = listOf(l("Você está online", 300), l("Procurando viagens", 2000))
    private val noventaNoveBuscando = listOf(l("R$0,00", 100), l("Solicitações (4) Nova", 1800), l("Buscando", 2000))
    /** Uber indo buscar (par do "Destino de"). */
    private val uberIndoBuscar = listOf(l("Navegar", 1750), l("4 min", 2000), l("Embarque de Maria", 2080))
    private val uberDestino = listOf(l("Navegar", 1750), l("5 min", 2000), l("2,3 km", 2000, left = 600), l("Destino de Maria", 2080))
    private val uberFim = listOf(l("Avalie o passageiro", 900), l("Você ganhou R$ 21,06", 1100))
    /** Tela da corrida da Uber sem nenhuma palavra conhecida (mapa). */
    private val mapa = listOf(l("Navegar", 1750), l("12 min", 2000))
    /** Navegação da 99 até o embarque da oferta 99 acima (rua do embarque). */
    private val navegacaoAte99 = listOf(l("457 m", 180), l("Rua São Sebastião, 517", 420), l("Chegue antes de 19:48", 1800))
    /** Chat do WhatsApp por cima (não é a Uber/99 em tela cheia). */
    private val chat = listOf(l("Estou a caminho", 800), l("ok", 900))

    // ----- Celular de mentira: tela atual, tempo andando de 250 em 250 ms -----------------------

    private class Phone(settings: RadarEngine.Settings = RadarEngine.Settings()) {
        val engine = RadarEngine(settings)
        var now = 0L
        var screen = Screen()
        var lines: List<OcrLine> = emptyList()
        /** Print falha (Android recusou). */
        var shotFails = false
        /** Print nunca volta (travou). */
        var shotHangs = false
        val effects = mutableListOf<Effect>()
        private var pending: Pair<Long, Effect.Shoot>? = null
        var shots = 0

        fun show(app: Platform, lines: List<OcrLine>, mark: Boolean = false, full: Boolean = true) {
            screen = Screen(driverApp = app, cardMark = if (mark) app else null, bigWindow = true, fullScreen = full)
            this.lines = lines
            apply(engine.tick(now, screen, windowChanged = true))
        }

        fun otherApp(lines: List<OcrLine>) {
            screen = Screen()
            this.lines = lines
        }

        fun run(ms: Long) {
            val end = now + ms
            while (now < end) {
                now += 250
                val p = pending
                if (p != null && now >= p.first) {
                    pending = null
                    if (!shotHangs) {
                        val result = if (shotFails) null else lines
                        apply(engine.onLines(now, result, screen, p.second.why, p.second.app))
                    }
                }
                apply(engine.tick(now, screen))
            }
        }

        private fun apply(list: List<Effect>) {
            for (e in list) {
                effects += e
                if (e is Effect.Shoot) {
                    shots++
                    // O print leva uns 300 ms até o OCR devolver o texto.
                    pending = (now + e.delayMs + 300) to e
                }
            }
        }

        fun tap(f: (Long) -> List<Effect>) = apply(f(now))
        val view get() = engine.view(now)
        inline fun <reified T : Effect> count() = effects.count { it is T }
        fun reads() = effects.filterIsInstance<Effect.OfferRead>()
        fun accepted() = effects.filterIsInstance<Effect.Accepted>()
        fun rejected() = effects.filterIsInstance<Effect.Rejected>()
    }

    // ----- Situações ------------------------------------------------------------------------------

    @Test fun oferta_uber_pela_marca_aceita_e_corrida_ate_o_fim() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        assertEquals(1, p.reads().size)
        assertEquals(21_06L, p.reads()[0].offer.fareCents)
        assertEquals(Mode.OFFER, p.view.mode)

        p.show(Platform.UBER, uberIndoBuscar) // tocou em Aceitar na Uber: vai buscar
        p.run(8_000)
        assertEquals(1, p.accepted().size)
        assertEquals(0, p.rejected().size)
        assertEquals(Mode.RIDE, p.view.mode)
        assertFalse(p.view.toDropoff)

        p.show(Platform.UBER, uberDestino) // passageira a bordo
        p.run(10_000)
        assertEquals(Mode.RIDE, p.view.mode)
        assertTrue(p.view.toDropoff)

        p.show(Platform.UBER, uberFim)
        p.run(10_000)
        assertEquals(Mode.NONE, p.view.mode)
        assertEquals(1, p.count<Effect.RideOver>())
    }

    @Test fun recusou_e_voltou_para_procurando_viagens_nao_pergunta_nem_mostra_botao() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        p.show(Platform.UBER, uberOnline)
        p.run(20_000)
        assertEquals(0, p.accepted().size)
        assertEquals(1, p.rejected().size)
        assertEquals(Mode.NONE, p.view.mode)
    }

    @Test fun noventa_e_nove_recusada_volta_para_buscando() {
        val p = Phone()
        p.show(Platform.NINETY_NINE, oferta99, mark = true)
        p.run(3_000)
        assertEquals(11_40L, p.reads().single().offer.fareCents)
        p.show(Platform.NINETY_NINE, noventaNoveBuscando)
        p.run(30_000)
        assertEquals(0, p.accepted().size)
        assertEquals(1, p.rejected().size)
        assertEquals(Mode.NONE, p.view.mode)
    }

    @Test fun aceite_na_99_pela_rua_do_embarque() {
        val p = Phone()
        p.show(Platform.NINETY_NINE, oferta99, mark = true)
        p.run(3_000)
        p.show(Platform.NINETY_NINE, navegacaoAte99)
        p.run(6_000)
        assertEquals(1, p.accepted().size)
        assertEquals(Mode.RIDE, p.view.mode)
    }

    @Test fun tela_desconhecida_pergunta_uma_vez_e_some_em_10_s() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        p.show(Platform.UBER, mapa)
        p.run(16_000)
        assertEquals(1, p.rejected().size)
        assertEquals(Mode.ASK, p.view.mode)
        p.run(11_000)
        assertEquals(Mode.NONE, p.view.mode)
        assertEquals(0, p.accepted().size)
        // A mesma oferta não abre a pergunta de novo.
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        p.show(Platform.UBER, mapa)
        p.run(30_000)
        assertTrue(p.view.mode != Mode.ASK)
    }

    @Test fun sim_na_pergunta_grava_a_corrida() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        p.show(Platform.UBER, mapa)
        p.run(16_000)
        assertEquals(Mode.ASK, p.view.mode)
        p.tap { p.engine.onConfirm(it) }
        assertEquals(1, p.accepted().size)
        assertTrue(p.accepted().single().byButton)
        assertEquals(Mode.RIDE, p.view.mode)
    }

    @Test fun pergunta_desligada_nos_ajustes() {
        val p = Phone(RadarEngine.Settings(askAccept = false))
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        p.show(Platform.UBER, mapa)
        p.run(20_000)
        assertTrue(p.view.mode != Mode.ASK)
    }

    @Test fun pergunta_some_quando_volta_para_a_espera() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        p.show(Platform.UBER, mapa)
        p.run(16_000)
        assertEquals(Mode.ASK, p.view.mode)
        p.show(Platform.UBER, uberOnline)
        p.run(5_000)
        assertEquals(Mode.NONE, p.view.mode)
    }

    @Test fun exclusivo_sem_marca_do_cartao_e_lido_pela_tela() {
        val p = Phone()
        p.show(Platform.UBER, uberOnline)
        p.run(3_000)
        p.show(Platform.UBER, exclusivo)
        p.run(3_000)
        assertEquals(29_03L, p.reads().single().offer.fareCents)
        assertEquals(Mode.OFFER, p.view.mode)
    }

    @Test fun marca_do_cartao_presa_na_tela_da_corrida_nao_cega_o_radar() {
        // Causa raiz de 27/11: o ID do cartão fica na tela da corrida; a oferta nova vem minutos depois.
        val p = Phone()
        p.show(Platform.UBER, uberIndoBuscar, mark = true)
        p.run(5 * 60_000L)
        assertEquals(0, p.reads().size)
        p.show(Platform.UBER, exclusivo, mark = true)
        p.run(5_000)
        assertEquals(29_03L, p.reads().single().offer.fareCents)
    }

    @Test fun oferta_por_cima_da_corrida_a_caminho_da_corrida_atual_nao_e_aceite() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        p.show(Platform.UBER, uberIndoBuscar)
        p.run(6_000)
        assertEquals(1, p.accepted().size)
        // Nova oferta (99) por cima da corrida, recusada: a tela volta para a corrida da Uber ("Embarque de").
        p.show(Platform.NINETY_NINE, oferta99, mark = true)
        p.run(3_000)
        assertEquals(2, p.reads().size)
        p.show(Platform.UBER, uberIndoBuscar)
        p.run(30_000)
        assertEquals(1, p.accepted().size)
        assertEquals(1, p.rejected().size)
        assertEquals(Mode.RIDE, p.view.mode) // o botão da corrida da Uber continua
        assertEquals(21_06L, p.view.offer!!.fareCents)
    }

    @Test fun oferta_por_cima_da_corrida_aceita_pela_rua_do_embarque_entra_na_fila() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        p.show(Platform.UBER, uberIndoBuscar)
        p.run(6_000)
        assertEquals(1, p.accepted().size)
        p.show(Platform.UBER, uberDestino)
        p.run(10_000)
        p.show(Platform.NINETY_NINE, oferta99, mark = true)
        p.run(3_000)
        p.show(Platform.NINETY_NINE, navegacaoAte99)
        p.run(6_000)
        assertEquals(2, p.accepted().size)
        assertEquals(11_40L, p.view.offer!!.fareCents) // botão já é da próxima
        // Fim da 1ª corrida: o botão da 2ª continua.
        p.show(Platform.UBER, uberFim)
        p.run(20_000)
        assertEquals(Mode.RIDE, p.view.mode)
        assertEquals(11_40L, p.view.offer!!.fareCents)
        // Fim da 2ª (depois dos 90 s da troca).
        p.show(Platform.NINETY_NINE, mapa)
        p.run(90_000)
        p.show(Platform.UBER, uberFim)
        p.run(20_000)
        assertEquals(Mode.NONE, p.view.mode)
    }

    @Test fun recusou_por_cima_da_corrida_e_voltou_para_espera_apaga_tudo() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        p.show(Platform.UBER, uberIndoBuscar)
        p.run(6_000)
        p.show(Platform.UBER, uberOnline) // cancelou a corrida: voltou para a espera
        p.run(10_000)
        assertEquals(Mode.NONE, p.view.mode)
        assertEquals(1, p.count<Effect.RideOver>())
    }

    @Test fun releitura_pior_da_mesma_oferta_nao_troca_a_boa() {
        val p = Phone()
        p.show(Platform.NINETY_NINE, oferta99, mark = true)
        p.run(2_500)
        p.lines = oferta99Ruim
        p.run(8_000)
        assertEquals(1, p.reads().size)
        assertEquals(11, p.view.offer!!.tripMinutes)
    }

    @Test fun duas_ofertas_seguidas_a_primeira_fecha_como_recusada_uma_vez() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        p.show(Platform.UBER, exclusivo, mark = true)
        p.run(2_000)
        p.show(Platform.UBER, uberOnline)
        p.run(30_000)
        assertEquals(2, p.reads().size)
        assertEquals(2, p.rejected().size)
        assertEquals(setOf(21_06L, 29_03L), p.rejected().map { it.offer.fareCents }.toSet())
    }

    @Test fun lendo_o_chat_nao_marca_aceite_falso() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        // A Uber vira bolhinha e o chat ocupa a tela com "a caminho".
        p.screen = Screen(driverApp = Platform.UBER, bigWindow = false, fullScreen = false)
        p.lines = chat
        p.run(30_000)
        assertEquals(0, p.accepted().size)
    }

    @Test fun toque_em_aceitar_visto_pela_acessibilidade() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        p.tap { p.engine.onAcceptClick(it, "Recusar") }
        assertEquals(0, p.accepted().size)
        p.tap { p.engine.onAcceptClick(it, "Aceitar") }
        assertEquals(1, p.accepted().size)
    }

    @Test fun print_travado_e_liberado_e_a_leitura_continua() {
        val p = Phone()
        p.shotHangs = true
        p.show(Platform.UBER, uberX, mark = true)
        p.run(3_000)
        p.shotHangs = false
        p.run(10_000)
        assertTrue(p.effects.any { it is Effect.Log && "presa" in it.msg })
        assertEquals(1, p.reads().size)
    }

    @Test fun print_recusado_pelo_android_tenta_de_novo() {
        val p = Phone()
        p.shotFails = true
        p.show(Platform.UBER, uberX, mark = true)
        p.run(3_000)
        p.shotFails = false
        p.run(10_000)
        assertEquals(1, p.reads().size)
    }

    @Test fun corrida_sem_fim_visto_some_pelo_tempo() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        p.show(Platform.UBER, uberIndoBuscar)
        p.run(6_000)
        p.otherApp(chat)
        p.run(80 * 60_000L)
        assertEquals(Mode.NONE, p.view.mode)
    }

    @Test fun botao_fechar_esconde_e_a_proxima_oferta_aparece() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(1_500)
        p.engine.onClose(p.now)
        assertEquals(Mode.NONE, p.view.mode)
        p.show(Platform.UBER, uberOnline)
        p.run(20_000)
        p.show(Platform.NINETY_NINE, oferta99, mark = true)
        p.run(3_000)
        assertEquals(Mode.OFFER, p.view.mode)
    }

    @Test fun botao_ir_ao_embarque_depois_vira_ir_ao_destino() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        p.show(Platform.UBER, uberIndoBuscar)
        p.run(6_000)
        p.tap { p.engine.onMap(it, toDropoff = false) }
        val nav = p.effects.filterIsInstance<Effect.Navigate>().single()
        assertTrue(nav.address!!.startsWith("R. Luiz Antonio Chelse"))
        assertTrue(p.view.toDropoff)
    }

    @Test fun oferta_some_sozinha_depois_do_tempo() {
        val p = Phone(RadarEngine.Settings(offerSeconds = 5))
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        assertEquals(Mode.OFFER, p.view.mode)
        p.run(5_000)
        assertTrue(p.view.mode != Mode.OFFER)
    }

    @Test fun nao_le_a_tela_sem_parar_parado_na_espera() {
        // Espera longa na "Procurando viagens": lê de 4 em 4 s, não sem parar (bateria).
        val p = Phone()
        p.show(Platform.UBER, uberOnline)
        p.run(60_000)
        assertTrue("prints em 1 min: ${p.shots}", p.shots in 10..20)
    }

    @Test fun releitura_ilegivel_do_cartao_nao_e_saida_da_oferta() {
        // Registro de 28/11 18:03: "94min" numa releitura fez o app achar que a oferta tinha saído.
        val p = Phone()
        p.show(Platform.UBER, uberOnline)
        p.run(2_000)
        p.show(Platform.UBER, exclusivo)
        p.run(2_000)
        assertEquals(1, p.reads().size)
        p.lines = listOf(l("R$ 2?,0", 1170), l("1 rnin (0.1", 1480), l("Aceitar", 2000))
        p.run(8_000)
        assertFalse(p.effects.any { it is Effect.Log && "saiu" in it.msg })
        p.show(Platform.UBER, uberOnline)
        p.run(20_000)
        assertEquals(1, p.rejected().size)
        assertEquals(1, p.reads().size)
    }

    @Test fun cartao_animando_na_99_nao_conta_como_falha_se_a_leitura_seguinte_acerta() {
        val p = Phone()
        p.screen = Screen(driverApp = Platform.NINETY_NINE, cardMark = Platform.NINETY_NINE, bigWindow = true, fullScreen = true)
        p.lines = listOf(l("17:20 99", 50), l("97min (3,6 km)", 1330))
        p.tap { p.engine.tick(it, p.screen, windowChanged = true) }
        p.run(1_000)
        p.lines = oferta99
        p.run(3_000)
        assertEquals(1, p.reads().size)
        p.show(Platform.NINETY_NINE, noventaNoveBuscando)
        p.run(20_000)
        assertEquals(0, p.count<Effect.Discard>())
    }

    @Test fun cartao_que_nunca_le_registra_os_descartes() {
        val p = Phone()
        p.show(Platform.NINETY_NINE, listOf(l("97min (3,6 km)", 1330)), mark = true)
        p.run(4_000)
        p.show(Platform.NINETY_NINE, noventaNoveBuscando)
        p.run(5_000)
        assertTrue(p.count<Effect.Discard>() > 0)
    }

    @Test fun encerrar_jornada_apaga_o_botao_da_corrida() {
        val p = Phone()
        p.show(Platform.UBER, uberX, mark = true)
        p.run(2_000)
        p.show(Platform.UBER, uberIndoBuscar)
        p.run(6_000)
        assertEquals(Mode.RIDE, p.view.mode)
        p.engine.reset()
        assertEquals(Mode.NONE, p.view.mode)
    }
}
