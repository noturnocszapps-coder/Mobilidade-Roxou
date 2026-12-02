package br.com.roxou.mobilidade.domain.radar

import br.com.roxou.mobilidade.domain.model.Platform
import br.com.roxou.mobilidade.domain.offer.AcceptDetector
import br.com.roxou.mobilidade.domain.offer.OcrLine
import br.com.roxou.mobilidade.domain.offer.OfferParser
import br.com.roxou.mobilidade.domain.offer.ParsedOffer
import br.com.roxou.mobilidade.domain.offer.ReadPlan

/**
 * O "cérebro" do Radar, sem nada de Android: decide quando ler a tela, o que é oferta, se o motorista
 * aceitou ou recusou, em que etapa está a corrida e o que a janelinha mostra.
 *
 * Por que existe (28/11): a lógica estava espalhada pelo serviço e pela janela, com vários caminhos
 * de leitura diferentes. Cada correção abria outro problema. Agora tudo passa por aqui, e cada tela
 * real já registrada (Uber, 99, oferta por cima da corrida, Exclusivo, telas de espera, aceite e
 * recusa) vira um teste que roda no GitHub antes de qualquer APK.
 *
 * O serviço só faz três coisas: conta o que está na tela ([Screen]), tira o print quando o motor
 * pede ([Effect.Shoot]) e executa os outros efeitos. O app nunca aceita nem recusa corrida.
 */
class RadarEngine(var settings: Settings = Settings()) {

    data class Settings(
        /** Pergunta "Aceitou esta corrida?" quando o aceite não foi visto. */
        val askAccept: Boolean = true,
        /** Depois do aceite, fica o botão "Ir ao embarque / Ir ao destino". */
        val rideButton: Boolean = true,
        /** Quanto tempo a oferta fica na janelinha. */
        val offerSeconds: Int = 10,
    )

    /** O que o serviço vê na tela agora (pela acessibilidade, sem print). */
    data class Screen(
        /** Uber ou 99 tem alguma janela na tela (até a bolhinha conta). */
        val driverApp: Platform? = null,
        /** A marca do cartão de oferta (ID da view) está na tela. */
        val cardMark: Platform? = null,
        /** A janela do app de motorista ocupa mais de 1/4 da tela (dá para ler oferta). */
        val bigWindow: Boolean = false,
        /** O app de motorista ocupa a tela (mais de 60%): só assim vale ler aceite e etapa da corrida. */
        val fullScreen: Boolean = false,
    )

    enum class Why { OFFER, SCAN, ACCEPT_CHECK }

    sealed interface Effect {
        data class Log(val msg: String) : Effect
        data class Discard(val msg: String) : Effect
        /** Linhas lidas numa leitura que falhou (o serviço esconde os dados do passageiro antes de gravar). */
        data class Lines(val lines: List<OcrLine>) : Effect
        /** Tirar um print daqui a [delayMs] e devolver o texto em [onLines] (ou null se falhar). */
        data class Shoot(val delayMs: Long, val why: Why, val app: Platform) : Effect
        /** Oferta lida. [isNew] = oferta diferente da anterior (ganha um registro novo no histórico). */
        data class OfferRead(val offer: ParsedOffer, val isNew: Boolean) : Effect
        data class Rejected(val offer: ParsedOffer) : Effect
        data class Accepted(val offer: ParsedOffer, val byButton: Boolean) : Effect
        /** Abrir o mapa. Sem endereço guardado, o serviço lê a tela da corrida. */
        data class Navigate(val address: String?, val toDropoff: Boolean) : Effect
        /** Não há mais corrida em andamento: apaga a notificação da corrida. */
        data object RideOver : Effect
    }

    enum class Mode { NONE, OFFER, ASK, RIDE }

    /** O que a janelinha mostra. */
    data class View(
        val mode: Mode = Mode.NONE,
        val offer: ParsedOffer? = null,
        /** No modo RIDE: o botão leva ao destino (passageiro a bordo). */
        val toDropoff: Boolean = false,
        /** A oferta já foi gravada como aceita (some o ✔). */
        val logged: Boolean = false,
    )

    private class Ride(val offer: ParsedOffer, var onBoard: Boolean, val endsBy: Long)

    // Sessão da oferta na tela.
    private var visible = false
    /** Descartes das primeiras leituras (cartão animando): só vão ao registro se a oferta nunca for lida. */
    private val held = mutableListOf<Effect>()
    private var sessionRead = false
    private var visibleByScan = false
    private var app: Platform? = null
    private var tries = 0
    private var rereads = 0
    private var readKey: String? = null
    private var readAt = 0L
    private var lastSeen = 0L
    private var windowChangeAt = -1_000_000L
    private var shotPending = false
    private var shotAt = 0L
    private var lastShotAt = -1_000_000L

    // Última oferta lida.
    private var offer: ParsedOffer? = null
    private var shownAt = 0L
    private var hideAt = 0L
    private var pinned = false
    private var dismissed = false
    private val logged = LinkedHashSet<String>()
    private var closedKey: String? = null

    // Conferência do aceite depois que a oferta sai.
    private var checkKey: String? = null
    private var checkedOnce: String? = null
    private var checks = 0
    private var nextCheckAt = 0L
    private var watchUntil = 0L
    private var askUntil = 0L
    private var askedKey: String? = null

    // Corridas aceitas (a última é a do botão; o fim de viagem tira a primeira).
    private val rides = ArrayDeque<Ride>()
    private var switchAt = -1_000_000L

    val inRide: Boolean get() = rides.isNotEmpty()

    /** "Encerrar jornada": esquece oferta, pergunta, fila e corridas, como se o app acabasse de abrir. */
    fun reset() {
        visible = false; visibleByScan = false; app = null; tries = 0; rereads = 0; readKey = null
        held.clear(); sessionRead = false; shotPending = false
        offer = null; hideAt = 0; pinned = false; dismissed = false; closedKey = null
        checkKey = null; checkedOnce = null; checks = 0; watchUntil = 0; askUntil = 0; askedKey = null
        rides.clear()
    }

    /**
     * Chamado a cada evento da acessibilidade e de segundo em segundo.
     * [windowChanged] = janela nova da Uber/99 (lê mais rápido logo depois).
     */
    fun tick(now: Long, s: Screen, windowChanged: Boolean = false): List<Effect> {
        val out = mutableListOf<Effect>()
        if (windowChanged) windowChangeAt = now
        if (shotPending && now - shotAt > 8_000) {
            shotPending = false
            out += Effect.Log("Leitura presa há mais de 8 s: liberada")
        }
        if (askUntil in 1..now) askUntil = 0
        expireRides(now, out)

        if (s.driverApp == null) {
            if (visible && now - lastSeen > 2_000) endOffer(now, "app de motorista saiu da tela", out)
        } else if (s.cardMark != null) {
            if (!visible || app != s.cardMark) startOffer(s.cardMark, "ID do cartão", out)
            lastSeen = now
        } else if (visible && !visibleByScan && now - lastSeen > 2_000) {
            endOffer(now, "cartão sumiu", out)
        }
        if (shotPending) return out

        val checkApp = s.driverApp ?: offer?.platform ?: Platform.UBER
        when {
            // 1º: a conferência do aceite tem hora marcada.
            checkKey != null && now >= nextCheckAt -> shoot(now, 0, Why.ACCEPT_CHECK, checkApp, out)
            s.cardMark != null -> {
                val plan = ReadPlan.decide(
                    offerRead = readKey != null, tries = tries, msSinceRead = now - readAt, rereads = rereads,
                    msSinceLastShot = now - lastShotAt, recentWindowChange = now - windowChangeAt < 4_000,
                )
                when (plan) {
                    ReadPlan.Action.FIRST_TRIES -> shoot(now, if (tries == 0) 400L else 1_100L, Why.OFFER, s.cardMark, out)
                    ReadPlan.Action.GIVE_UP_NOTICE -> {
                        tries++
                        out += held
                        held.clear()
                        out += Effect.Discard("${name(s.cardMark)}: marca de cartão na tela sem oferta (tela da corrida?). Sigo lendo de tempos em tempos.")
                    }
                    ReadPlan.Action.REREAD -> { rereads++; shoot(now, 0, Why.OFFER, s.cardMark, out) }
                    ReadPlan.Action.KEEP_WATCHING -> shoot(now, 0, Why.SCAN, s.cardMark, out)
                    ReadPlan.Action.WAIT -> Unit
                }
            }
            // Plano B: oferta sem a marca conhecida (variantes novas) e oferta por cima da corrida.
            s.driverApp != null && s.bigWindow -> {
                val interval = if (now - windowChangeAt < 4_000) 1_500L else 4_000L
                if (now - lastShotAt > interval) shoot(now, 0, Why.SCAN, s.driverApp, out)
            }
        }
        return out
    }

    /** Resultado do print pedido em [Effect.Shoot]. [lines] = null quando o Android não entregou o print. */
    fun onLines(now: Long, lines: List<OcrLine>?, s: Screen, why: Why, app: Platform): List<Effect> {
        val out = mutableListOf<Effect>()
        shotPending = false
        if (why == Why.OFFER) tries++
        if (lines == null) {
            if (why == Why.OFFER) out += Effect.Discard("${name(app)}: o Android não entregou o print da tela")
            if (why == Why.ACCEPT_CHECK) advanceCheck(now, out)
            return out
        }
        val platform = OfferParser.platformHint(lines) ?: app
        val parsed = OfferParser.parse(lines, platform)
        if (parsed != null) {
            onParsed(now, parsed, why, out)
            return out
        }
        if (why == Why.OFFER) {
            val legs = lines.count { Regex("""\d+\s*min""").containsMatchIn(it.text) && it.text.contains("(") }
            val money = lines.count { it.text.contains("R$") }
            // A 99 anima o cartão: as 1ªs leituras saem cortadas e a seguinte lê certo. Isso não é falha.
            if (sessionRead || held.size >= 6) return out
            held += Effect.Discard("${name(app)}: leitura $tries: $legs linha(s) de tempo, $money de valor (precisa 2 de tempo e 1 de valor)")
            held += Effect.Lines(lines)
            return out
        }
        // Leitura ruim do cartão que ainda está na tela ("94min", valor ilegível; registro de 28/11):
        // não é sinal de que a oferta saiu. Antes isso abria a conferência de aceite cedo demais.
        if (visible && looksLikeOffer(lines)) {
            lastSeen = now
            return out
        }
        // Leitura sem oferta: a oferta lida saiu (inclusive a que veio por cima da corrida).
        if (visible && (visibleByScan || readKey != null)) {
            endOffer(now, "leitura não achou mais a oferta", out)
            return out
        }
        checkAccept(now, lines, s, why, out)
        rideStage(now, lines, s, out)
        return out
    }

    /** A acessibilidade viu um toque em "Aceitar" na Uber/99. */
    fun onAcceptClick(now: Long, text: String): List<Effect> {
        val out = mutableListOf<Effect>()
        val t = text.lowercase()
        val refuse = Regex("recusar|rejeitar|ignorar|nao aceitar|não aceitar|decline|reject").containsMatchIn(t)
        val o = offer
        if (("aceitar" in t || "accept" in t) && !refuse && o != null && now - shownAt < 60_000) {
            out += Effect.Log("Toque em Aceitar visto pela acessibilidade")
            accept(now, o, byButton = false, out)
        }
        return out
    }

    /** ✔ na oferta ou "Sim" na pergunta. */
    fun onConfirm(now: Long): List<Effect> {
        val out = mutableListOf<Effect>()
        val v = view(now)
        if ((v.mode == Mode.OFFER || v.mode == Mode.ASK) && v.offer != null) accept(now, v.offer, byButton = true, out)
        return out
    }

    /** Botão de mapa da janelinha (ou da notificação, com [fromOutside]). */
    fun onMap(now: Long, toDropoff: Boolean, fromOutside: Boolean = false): List<Effect> {
        val out = mutableListOf<Effect>()
        val v = view(now)
        if (v.mode == Mode.ASK && v.offer != null) accept(now, v.offer, byButton = true, out)
        val ride = rides.lastOrNull()
        val address = if (ride != null && (fromOutside || view(now).mode == Mode.RIDE)) {
            if (!toDropoff) ride.onBoard = true // foi buscar: o próximo botão é o do destino
            if (toDropoff) ride.offer.dropoffAddress else ride.offer.pickupAddress
        } else {
            val o = offer?.takeIf { now - shownAt < 60 * 60_000 }
            if (toDropoff) o?.dropoffAddress else o?.pickupAddress
        }
        out += Effect.Navigate(address, toDropoff)
        return out
    }

    /** ✕: esconde a janelinha até a próxima oferta ou corrida. */
    fun onClose(now: Long) {
        dismissed = true
        askUntil = 0
    }

    /** Um toque na oferta segura ela na tela até sair do app. */
    fun onPin(now: Long) {
        if (view(now).mode == Mode.OFFER) pinned = true
    }

    fun view(now: Long): View {
        if (dismissed) return View()
        val o = offer
        if (o != null && (now < hideAt || (pinned && visible))) return View(Mode.OFFER, o, logged = o.key in logged)
        if (o != null && now < askUntil) return View(Mode.ASK, o)
        val ride = rides.lastOrNull()
        if (ride != null && settings.rideButton && hasAddress(ride.offer)) return View(Mode.RIDE, ride.offer, toDropoff = ride.onBoard, logged = true)
        return View()
    }

    // ---------------------------------------------------------------------------------------------

    private fun shoot(now: Long, delay: Long, why: Why, app: Platform, out: MutableList<Effect>) {
        shotPending = true
        shotAt = now
        lastShotAt = now + delay
        out += Effect.Shoot(delay, why, app)
    }

    private fun startOffer(p: Platform, how: String, out: MutableList<Effect>) {
        visible = true
        visibleByScan = how == "leitura da tela"
        app = p
        tries = 0
        rereads = 0
        readKey = null
        held.clear()
        sessionRead = false
        out += Effect.Log("Cartão de oferta na tela: ${name(p)} ($how)")
    }

    private fun endOffer(now: Long, why: String, out: MutableList<Effect>) {
        visible = false
        visibleByScan = false
        readKey = null
        watchUntil = now + 60_000
        pinned = false
        if (hideAt > now + 1_000) hideAt = now + 1_000
        out += Effect.Log("Oferta saiu da tela: $why")
        if (!sessionRead) out += held
        held.clear()
        val o = offer ?: return
        if (o.key in logged || o.key == closedKey || checkedOnce == o.key) return
        if (now - shownAt > 90_000) { close(o, out); return }
        checkedOnce = o.key
        checkKey = o.key
        checks = 0
        nextCheckAt = now + 1_200
    }

    private fun onParsed(now: Long, p: ParsedOffer, why: Why, out: MutableList<Effect>) {
        val prev = offer
        // Releitura da MESMA oferta não troca a leitura boa por uma pior ("10 min" lido como "910 min", 28/11).
        if (visible && readKey != null && prev != null && prev.platform == p.platform && prev.fareCents == p.fareCents &&
            now - shownAt < 60_000 && !(prev.timeSuspect && !p.timeSuspect)
        ) {
            if (p.key != prev.key) out += Effect.Log("Releitura da mesma oferta ignorada (mantida a 1ª leitura)")
            readKey = prev.key
            readAt = now
            if (why != Why.OFFER) lastSeen = now
            return
        }
        // Já gravada como aceita: é a mesma oferta ainda na tela (o cartão saindo), não mostra de novo.
        if (p.key in logged) return
        if (!visible) startOffer(p.platform, if (why == Why.OFFER) "ID do cartão" else "leitura da tela", out)
        if (why != Why.OFFER) lastSeen = now
        sessionRead = true
        held.clear()
        val changed = p.key != readKey
        readKey = p.key
        readAt = now
        if (!changed) return

        val isNew = p.key != prev?.key
        if (isNew && prev != null && prev.key !in logged) close(prev, out)
        if (isNew) {
            askUntil = 0
            closedKey = null
        }
        if (!isNew) {
            // A mesma oferta voltou para a tela (o cartão ainda saindo): confere o aceite de novo quando sair.
            checkKey = null
            if (closedKey != p.key) checkedOnce = null
        }
        offer = p
        shownAt = now
        hideAt = now + settings.offerSeconds * 1_000L
        if (isNew) pinned = false
        dismissed = false
        out += Effect.OfferRead(p, isNew)
    }

    private fun checkAccept(now: Long, lines: List<OcrLine>, s: Screen, why: Why, out: MutableList<Effect>) {
        val o = offer ?: return
        if (o.key in logged) return
        val checking = checkKey == o.key
        if (!checking && now > watchUntil) return
        // Lendo outro app (chat, navegador): palavras como "a caminho" não valem.
        if (!s.fullScreen) {
            if (checking && why == Why.ACCEPT_CHECK) advanceCheck(now, out)
            return
        }
        if (AcceptDetector.looksIdle(lines)) {
            if (checking || askUntil > now) out += Effect.Log("Oferta recusada/expirada: a tela voltou para a espera")
            checkKey = null
            watchUntil = 0
            askUntil = 0
            close(o, out)
            return
        }
        // Com outra corrida em andamento, "a caminho" e afins são da corrida atual: só vale a rua do embarque nova.
        val accepted = (rides.isEmpty() && AcceptDetector.looksAccepted(lines)) || AcceptDetector.mentionsStreet(lines, o.pickupAddress)
        if (accepted) {
            out += Effect.Log("Aceite visto na tela depois que a oferta saiu")
            accept(now, o, byButton = false, out)
        } else if (checking && why == Why.ACCEPT_CHECK) {
            advanceCheck(now, out)
        }
    }

    private fun advanceCheck(now: Long, out: MutableList<Effect>) {
        val o = offer
        if (o == null || checkKey != o.key) { checkKey = null; return }
        checks++
        if (checks < 4) {
            nextCheckAt = now + when (checks) { 1 -> 2_000L; 2 -> 3_000L; else -> 5_000L }
            return
        }
        checkKey = null
        out += Effect.Log("Aceite não detectado depois que a oferta saiu (4 leituras)")
        close(o, out)
        // Pode ter aceitado numa tela que o app não conhece: pergunta uma vez só por oferta.
        if (settings.askAccept && hasAddress(o) && askedKey != o.key) {
            askedKey = o.key
            askUntil = now + 10_000
            dismissed = false
        }
    }

    /** Fecha a oferta como recusada (uma vez só). Um aceite depois disso ainda vale. */
    private fun close(o: ParsedOffer, out: MutableList<Effect>) {
        if (o.key in logged || closedKey == o.key) return
        closedKey = o.key
        out += Effect.Rejected(o)
    }

    private fun accept(now: Long, o: ParsedOffer, byButton: Boolean, out: MutableList<Effect>) {
        if (o.key in logged) return
        logged += o.key
        if (logged.size > 200) logged.remove(logged.first())
        if (checkKey == o.key) checkKey = null
        askUntil = 0
        watchUntil = 0
        dismissed = false
        val minutes = maxOf(45, (o.pickupMinutes + o.tripMinutes) * 2 + 15)
        rides.addLast(Ride(o, onBoard = false, endsBy = now + minutes * 60_000L))
        if (settings.rideButton && hasAddress(o)) hideAt = 0
        out += Effect.Accepted(o, byButton)
    }

    private fun rideStage(now: Long, lines: List<OcrLine>, s: Screen, out: MutableList<Effect>) {
        if (rides.isEmpty() || visible || !s.fullScreen) return
        val current = rides.last()
        when {
            AcceptDetector.looksIdle(lines) -> {
                rides.clear()
                out += Effect.Log("Tela de espera da Uber/99: botão e pergunta apagados")
                out += Effect.RideOver
            }
            AcceptDetector.looksEnded(lines) -> {
                // A tela de fim fica alguns segundos: por 90 s depois de trocar de corrida, ignora.
                if (now - switchAt < 90_000) return
                rides.removeFirst()
                switchAt = now
                out += Effect.Log(if (rides.isEmpty()) "Fim da corrida" else "Fim da corrida: segue a próxima da fila")
                if (rides.isEmpty()) out += Effect.RideOver
            }
            // Com corrida na fila, "finalizar viagem" é da corrida atual, não da nova.
            AcceptDetector.looksOnTrip(lines) -> if (rides.size == 1) current.onBoard = true
            AcceptDetector.mentionsStreet(lines, current.offer.dropoffAddress) &&
                !AcceptDetector.mentionsStreet(lines, current.offer.pickupAddress) -> if (rides.size == 1) current.onBoard = true
        }
    }

    private fun expireRides(now: Long, out: MutableList<Effect>) {
        if (rides.isEmpty()) return
        if (rides.removeAll { it.endsBy < now } && rides.isEmpty()) {
            out += Effect.Log("Corrida sem fim visto: botão apagado pelo tempo")
            out += Effect.RideOver
        }
    }

    /** Texto de cartão de oferta: botão "Aceitar" ou valor junto com tempo de trajeto. */
    private fun looksLikeOffer(lines: List<OcrLine>): Boolean {
        val legs = lines.count { Regex("""\d+\s*min\w*\s*\(""").containsMatchIn(it.text) }
        val money = lines.any { Regex("""R[${'$'}S]\s?\d""").containsMatchIn(it.text) }
        val acceptButton = lines.any { Regex("""(?i)^\s*aceitar\b""").containsMatchIn(it.text) }
        return (legs >= 1 && money) || (acceptButton && (legs >= 1 || money))
    }

    private fun hasAddress(o: ParsedOffer) = o.pickupAddress != null || o.dropoffAddress != null

    private fun name(p: Platform) = if (p == Platform.UBER) "Uber" else "99"
}
