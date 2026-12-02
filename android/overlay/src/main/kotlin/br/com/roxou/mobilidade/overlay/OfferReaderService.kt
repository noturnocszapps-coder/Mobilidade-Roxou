package br.com.roxou.mobilidade.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import androidx.annotation.RequiresApi
import br.com.roxou.mobilidade.data.AppState
import br.com.roxou.mobilidade.data.RoxouRepository
import br.com.roxou.mobilidade.data.conta.LicencaStore
import br.com.roxou.mobilidade.data.conta.RoxouApi
import br.com.roxou.mobilidade.licenca.Modulo
import br.com.roxou.mobilidade.domain.model.Platform
import br.com.roxou.mobilidade.domain.offer.AreaFilter
import br.com.roxou.mobilidade.domain.offer.OcrLine
import br.com.roxou.mobilidade.domain.offer.OfferEvaluation
import br.com.roxou.mobilidade.domain.offer.OfferEvaluator
import br.com.roxou.mobilidade.domain.offer.OfferOutcome
import br.com.roxou.mobilidade.domain.offer.OfferRecord
import br.com.roxou.mobilidade.domain.offer.OfferParser
import br.com.roxou.mobilidade.domain.radar.RadarEngine
import br.com.roxou.mobilidade.domain.radar.RadarEngine.Effect
import br.com.roxou.mobilidade.domain.offer.ParsedOffer
import br.com.roxou.mobilidade.domain.offer.TierContext
import br.com.roxou.mobilidade.domain.rental.VehicleOwnership
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Lê o cartão de oferta da Uber e da 99 e mostra a avaliação na janela flutuante.
 *
 * - A 99 (Flutter) não entrega texto à acessibilidade, então o cartão é lido por imagem:
 *   print só em memória, OCR no celular, imagem apagada na hora (decisão de 27/11/2026).
 * - Guarda só os números da oferta. Os endereços ficam só na memória, para o Waze e o filtro de bairros.
 * - Nunca clica, nunca aceita nem recusa corrida.
 */
class OfferReaderService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private lateinit var repo: RoxouRepository
    private lateinit var licencas: LicencaStore
    private var avisoProDia = -1L
    private var panel: FloatingPanel? = null
    @Volatile private var state: AppState? = null

    /** Toda a decisão (ler, oferta, aceite, recusa, corrida, janelinha) fica no motor, testado no GitHub. */
    private var engine = RadarEngine()
    private var lastCheck = 0L
    private var lastShot = 0L
    private var screen = RadarEngine.Screen()

    /** Registro de cada oferta no histórico (id e hora), pela chave da oferta. */
    private val offerIds = LinkedHashMap<String, Pair<String, java.time.Instant>>()
    private val evaluations = LinkedHashMap<String, OfferEvaluation>()

    /** Resumo a cada 5 min no registro: mostra se o Radar está vendo a Uber/99 mesmo quando nenhuma oferta é lida. */
    private var beatAt = 0L
    private var beatEvents = 0
    private var beatDriverScreens = 0
    private var beatIdHits = 0
    private var beatScans = 0
    private var beatNoShot = 0
    private var beatOfferLike = 0
    private var lastOfferLikeLog = 0L
    private var lastShotError = 0L

    private val loop = object : Runnable {
        override fun run() {
            try {
                if (Radar.isOn(this@OfferReaderService)) step(SystemClock.uptimeMillis(), windowChanged = false)
            } catch (t: Throwable) {
                Diag.error("relógio", t)
            }
            handler.postDelayed(this, 1_000)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Diag.init(this)
        repo = RoxouRepository.get(this)
        licencas = LicencaStore.get(this)
        scope.launch { RoxouApi(licencas).renovarSePreciso() }
        if (licencas.testador) scope.launch { licencas.sincronizarHora() }
        instance = this
        panel = FloatingPanel(
            this,
            onConfirm = { run(engine.onConfirm(SystemClock.uptimeMillis())) },
            onMap = { toDropoff -> run(engine.onMap(SystemClock.uptimeMillis(), toDropoff)) },
            onClose = { engine.onClose(SystemClock.uptimeMillis()); refreshPanel() },
            onPin = { engine.onPin(SystemClock.uptimeMillis()) },
        )
        scope.launch { repo.state.collect { state = it } }
        handler.post(loop)
        Diag.update { it.copy(serviceConnectedAt = System.currentTimeMillis(), serviceAlive = true) }
        Diag.log("Serviço de leitura conectado")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Um erro aqui não pode derrubar o serviço: o Android desliga a acessibilidade de app que cai.
        try {
            handleEvent(event ?: return)
        } catch (t: Throwable) {
            Diag.error("evento", t)
        }
    }

    private fun handleEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        if (!Radar.isOn(this)) {
            panel?.setDriverAppOnScreen(false)
            return
        }
        // Leitura automática e janela flutuante são do plano Pro.
        if (!licencas.liberado(Modulo.LEITURA)) {
            panel?.setDriverAppOnScreen(false)
            if (pkg in DRIVER_APPS) avisarPro()
            return
        }
        val type = event.eventType
        val now = SystemClock.uptimeMillis()
        // Toque no botão "Aceitar" da Uber/99 (quando o app entrega esse evento): registra o aceite na hora.
        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED && pkg in DRIVER_APPS) {
            run(engine.onAcceptClick(now, event.text.joinToString(" ") + " " + (event.contentDescription ?: "")))
            return
        }
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg !in IGNORED && pkg != packageName) {
            panel?.setDriverAppOnScreen(pkg in DRIVER_APPS)
        }
        // TYPE_WINDOWS_CHANGED não traz pacote confiável: a oferta da Uber por cima da 99 (ou do Waze)
        // chega assim. Então qualquer mudança de janelas também conta.
        val windowsChanged = type == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        if (pkg !in DRIVER_APPS && !windowsChanged) return
        if (pkg in DRIVER_APPS) {
            Diag.update { it.copy(lastEventAt = System.currentTimeMillis(), lastEventApp = appName(pkg), eventsCount = it.eventsCount + 1) }
            beatEvents++
        }
        val changed = windowsChanged || type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (now - lastCheck < 250 && !changed) return
        step(now, changed)
    }

    /** Olha a tela (sem print), passa ao motor e executa o que ele pedir. */
    private fun step(now: Long, windowChanged: Boolean) {
        lastCheck = now
        heartbeat(now)
        screen = readScreen()
        if (screen.driverApp != null) {
            panel?.setDriverAppOnScreen(true)
            beatDriverScreens++
        }
        if (screen.cardMark != null) beatIdHits++
        run(engine.tick(now, screen, windowChanged))
    }

    private fun readScreen(): RadarEngine.Screen {
        val screenH = resources.displayMetrics.heightPixels
        // A oferta pode vir numa janela por cima (a da Uber aparece por cima da 99 e do Waze),
        // então olha todas as janelas visíveis, não só a ativa.
        val roots = runCatching { windows.mapNotNull { w -> w.root?.let { it to w } } }.getOrDefault(emptyList())
        if (roots.isEmpty()) {
            // Sem a lista de janelas (alguns Android): usa só a janela ativa.
            val r = rootInActiveWindow ?: return RadarEngine.Screen()
            val pkg = r.packageName?.toString() ?: return RadarEngine.Screen()
            if (pkg !in DRIVER_APPS) return RadarEngine.Screen()
            val p = if (pkg == UBER) Platform.UBER else Platform.NINETY_NINE
            val mark = TRIGGERS.getValue(pkg).any { id -> r.findAccessibilityNodeInfosByViewId("$pkg:id/$id").isNotEmpty() }
            return RadarEngine.Screen(p, if (mark) p else null, bigWindow = true, fullScreen = true)
        }
        var driverApp: Platform? = null
        var mark: Platform? = null
        var big = false
        var full = false
        for ((r, w) in roots) {
            val pkg = r.packageName?.toString() ?: continue
            if (pkg !in DRIVER_APPS) continue
            val p = if (pkg == UBER) Platform.UBER else Platform.NINETY_NINE
            val h = Rect().also { w.getBoundsInScreen(it) }.height()
            if (driverApp == null || h > screenH / 4) driverApp = p
            if (h > screenH / 4) big = true
            if (h > screenH * 0.6) full = true
            if (mark == null && TRIGGERS.getValue(pkg).any { id -> r.findAccessibilityNodeInfosByViewId("$pkg:id/$id").isNotEmpty() }) mark = p
        }
        return RadarEngine.Screen(driverApp, mark, big, full)
    }

    private fun heartbeat(now: Long) {
        if (beatAt == 0L) { beatAt = now; return }
        if (now - beatAt < 300_000) return
        if (beatEvents + beatDriverScreens > 0) {
            Diag.log(
                "Radar ativo (5 min): $beatEvents eventos da Uber/99, $beatDriverScreens com o app na tela, " +
                    "$beatIdHits com marca de cartão, $beatScans leituras da tela, $beatNoShot sem print, $beatOfferLike com cara de oferta"
            )
        }
        beatAt = now
        beatEvents = 0; beatDriverScreens = 0; beatIdHits = 0; beatScans = 0; beatNoShot = 0; beatOfferLike = 0
    }

    private fun run(effects: List<Effect>) {
        for (e in effects) {
            try {
                apply(e)
            } catch (t: Throwable) {
                Diag.error("efeito", t)
            }
        }
        refreshPanel()
    }

    private fun refreshPanel() {
        engine.settings = RadarEngine.Settings(
            askAccept = PanelPrefs.askAccept(this),
            rideButton = PanelPrefs.wazeAfterAccept(this),
            offerSeconds = PanelPrefs.seconds(this),
        )
        val v = engine.view(SystemClock.uptimeMillis())
        panel?.render(v, v.offer?.let { evaluations[it.key] })
    }

    private fun apply(e: Effect) {
        when (e) {
            is Effect.Log -> Diag.log(e.msg)
            is Effect.Discard -> Diag.discard(e.msg)
            is Effect.Lines -> Diag.log("Linhas: " + e.lines.sortedBy { it.top }.joinToString(" | ") { Diag.mask(it.text) }.take(900))
            is Effect.Shoot -> shoot(e)
            is Effect.OfferRead -> showOffer(e.offer, e.isNew)
            is Effect.Rejected -> record(e.offer, OfferOutcome.REJECTED)
            is Effect.Accepted -> logAccepted(e.offer, e.byButton)
            is Effect.Navigate -> navigate(e.address, e.toDropoff)
            Effect.RideOver -> RideNotification.hide(this)
        }
    }

    private fun shoot(req: Effect.Shoot) {
        if (req.why == RadarEngine.Why.SCAN) beatScans++
        handler.postDelayed({
            // Tela inteira: o recorte pelo cartão cortava o valor em variantes da Uber
            // (Exclusivo, Adolescente) e saía vazio enquanto o cartão animava.
            screenshotText(null) { lines ->
                try {
                    if (lines == null) beatNoShot++ else noteOfferLike(lines)
                    val now = SystemClock.uptimeMillis()
                    run(engine.onLines(now, lines, readScreen(), req.why, req.app))
                } catch (t: Throwable) {
                    Diag.error("leitura", t)
                }
            }
        }, req.delayMs)
    }

    /** Leitura com valor e tempo que não virou oferta: antes não deixava rastro nenhum. */
    private fun noteOfferLike(lines: List<OcrLine>) {
        val legs = lines.count { Regex("""\d+\s*min""").containsMatchIn(it.text) }
        val money = lines.count { it.text.contains("R$") }
        if (legs < 1 || money < 1) return
        val platform = OfferParser.platformHint(lines) ?: Platform.UBER
        if (OfferParser.parse(lines, platform) != null) return
        beatOfferLike++
        val t = SystemClock.uptimeMillis()
        if (t - lastOfferLikeLog > 30_000) {
            lastOfferLikeLog = t
            Diag.log("Leitura da tela com valor e tempo, sem oferta montada: " +
                lines.sortedBy { it.top }.joinToString(" | ") { Diag.mask(it.text) }.take(900))
        }
    }

    private fun appName(pkg: String) = when (pkg) {
        UBER -> "Uber"
        NINETY_NINE -> "99"
        else -> pkg
    }

    private fun showOffer(offer: ParsedOffer, isNew: Boolean) {
        val s = state
        val todas = s?.settings?.offer ?: br.com.roxou.mobilidade.domain.offer.OfferRules()
        // Filtro de bairros é do plano Pro.
        val rules = if (licencas.liberado(Modulo.BAIRROS)) todas else todas.copy(blockedAreas = emptyList())
        val tier = s?.let {
            TierContext(it.settings.ownership == VehicleOwnership.RENTED, it.settings.rental.tierPlatforms, it.snapshot.tiers)
        }
        val e = OfferEvaluator.evaluate(offer, rules, tier)
        evaluations[offer.key] = e
        if (evaluations.size > 50) evaluations.remove(evaluations.keys.first())
        if (isNew || offer.key !in offerIds) {
            offerIds[offer.key] = repo.newId() to repo.now()
            if (offerIds.size > 200) offerIds.remove(offerIds.keys.first())
        }

        val app = if (offer.platform == Platform.UBER) "Uber" else "99"
        val parse = String.format(
            java.util.Locale.ROOT, "%s R$ %.2f · busca %d min %.1f km · viagem %d min %.1f km · nota %s%s",
            app, offer.fareCents / 100.0, offer.pickupMinutes, offer.pickupKm, offer.tripMinutes, offer.tripKm,
            offer.passengerRating?.toString() ?: "-", if (offer.timeSuspect) " · TEMPO DUVIDOSO" else "",
        )
        val result = String.format(
            java.util.Locale.ROOT, "%s · R$ %.2f/km · R$ %.2f/h · %d min no total%s",
            e.verdict.name, e.perKmCents / 100.0, e.perHourCents / 100.0, e.totalMinutes, if (e.timeEstimated) " (tempo estimado)" else "",
        )
        Diag.update { it.copy(lastParse = parse, lastResult = result, offersRead = it.offersRead + 1, lastOfferSeenAt = System.currentTimeMillis(), lastOfferApp = app) }
        Diag.log("LIDA: $parse")
        Diag.log("CÁLCULO: $result")

        listOfNotNull(e.pickupArea.unknownCode, e.dropoffArea.unknownCode).forEach { code ->
            scope.launch { repo.updateSettings { it.copy(offer = AreaFilter.learnCode(it.offer, code)) } }
        }
    }

    /** Histórico de todas as ofertas (aceitas e recusadas). Aceite depois de recusa troca o registro (mesmo id). */
    private fun record(offer: ParsedOffer, outcome: OfferOutcome) {
        val e = evaluations[offer.key] ?: return
        val (id, at) = offerIds[offer.key] ?: (repo.newId() to repo.now())
        val rec = OfferRecord.from(id, at, e, outcome)
        scope.launch(Dispatchers.IO) { OfferLog.append(this@OfferReaderService, rec) }
    }

    /** Grava a corrida aceita no histórico (já confirmada). Se estiver errada, o motorista apaga em Corridas. */
    private fun logAccepted(offer: ParsedOffer, byButton: Boolean) {
        val trip = br.com.roxou.mobilidade.domain.offer.AcceptDetector.toTrip(repo.newId(), offer, repo.now(), byButton)
        scope.launch { repo.saveTrip(trip) }
        scope.launch(Dispatchers.IO) {
            TripDetails.salvar(this@OfferReaderService, TripDetails.Detalhe(
                trip.id, offer.passengerRating, offer.pickupMinutes, offer.pickupKm, offer.tripMinutes, offer.tripKm,
                offer.pickupAddress, offer.dropoffAddress,
            ))
        }
        record(offer, OfferOutcome.ACCEPTED)
        if (PanelPrefs.rideNotification(this) && (offer.pickupAddress != null || offer.dropoffAddress != null)) {
            RideNotification.show(this, listOfNotNull(offer.pickupAddress, offer.dropoffAddress).joinToString(" → "))
        }
        toast("Corrida aceita registrada")
    }

    private fun navigate(address: String?, toDropoff: Boolean) {
        if (address != null) { go(address); return }
        // Sem endereço guardado: lê a tela da corrida agora.
        screenshotText(null) { lines ->
            val found = lines?.let(OfferParser::findAddresses).orEmpty()
            val addr = if (toDropoff) found.lastOrNull() else found.firstOrNull()
            if (addr != null) go(addr) else toast("Não achei o endereço na tela")
        }
    }

    private fun go(address: String) {
        if (!Waze.navigate(this, address)) toast("Waze não instalado")
    }

    /** Uma vez por dia, para não incomodar. */
    private fun avisarPro() {
        val dia = System.currentTimeMillis() / 86_400_000
        if (dia == avisoProDia) return
        avisoProDia = dia
        Toast.makeText(this, "Leitura automática bloqueada. Abra o Roxou para ver o seu plano.", Toast.LENGTH_LONG).show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    /** Fila única de prints: o Android recusa prints muito seguidos (erro 3). */
    private fun screenshotText(crop: Rect?, done: (List<OcrLine>?) -> Unit) {
        if (Build.VERSION.SDK_INT < 30) { done(null); return }
        val wait = (lastShot + 1_100 - SystemClock.uptimeMillis()).coerceAtLeast(0)
        handler.postDelayed({
            lastShot = SystemClock.uptimeMillis()
            shot(crop, done)
        }, wait)
    }

    @RequiresApi(30)
    private fun shot(crop: Rect?, done: (List<OcrLine>?) -> Unit) {
        val exclude = panel?.screenRect()
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    try {
                        onShot(result)
                    } catch (t: Throwable) {
                        Diag.error("print", t)
                        done(null)
                    }
                }

                private fun onShot(result: ScreenshotResult) {
                    val hb = result.hardwareBuffer
                    val hw = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                    hb.close()
                    if (hw == null) { done(null); return }
                    val full = hw.copy(Bitmap.Config.ARGB_8888, false)
                    hw.recycle()
                    var offX = 0
                    var offY = 0
                    val bmp = if (crop != null && !crop.isEmpty) {
                        val l = crop.left.coerceIn(0, full.width - 1)
                        val t = crop.top.coerceIn(0, full.height - 1)
                        val w = (crop.right.coerceAtMost(full.width) - l).coerceAtLeast(1)
                        val h = (crop.bottom.coerceAtMost(full.height) - t).coerceAtLeast(1)
                        offX = l; offY = t
                        Bitmap.createBitmap(full, l, t, w, h).also { if (it != full) full.recycle() }
                    } else full
                    recognizer.process(InputImage.fromBitmap(bmp, 0))
                        .addOnSuccessListener { text ->
                            val lines = text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                                val r = line.boundingBox ?: return@mapNotNull null
                                val abs = Rect(r.left + offX, r.top + offY, r.right + offX, r.bottom + offY)
                                if (exclude != null && Rect.intersects(exclude, abs)) return@mapNotNull null
                                OcrLine(line.text, abs.left, abs.top, abs.right, abs.bottom)
                            }
                            bmp.recycle() // a imagem nunca é gravada
                            done(lines)
                        }
                        .addOnFailureListener { bmp.recycle(); done(null) }
                }

                override fun onFailure(errorCode: Int) {
                    val t = SystemClock.uptimeMillis()
                    if (t - lastShotError > 60_000) { lastShotError = t; Diag.log("Print recusado pelo Android (código $errorCode)") }
                    done(null)
                }
            })
        } catch (_: Exception) {
            done(null)
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        Diag.update { it.copy(serviceAlive = false) }
        Diag.log("Serviço de leitura desligado pelo Android ou pelo usuário")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        Diag.update { it.copy(serviceAlive = false) }
        if (instance === this) instance = null
        handler.removeCallbacksAndMessages(null)
        panel?.destroy()
        panel = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        @Volatile private var instance: OfferReaderService? = null

        /** Chamado pelos botões da notificação. Sem o serviço ligado, os endereços não existem mais. */
        /** "Encerrar jornada" no Início: zera oferta, pergunta, fila e botão da corrida. */
        fun encerrarJornada(context: Context) {
            RideNotification.hide(context)
            val s = instance ?: return
            s.handler.post {
                s.engine.reset()
                s.refreshPanel()
                Diag.log("Jornada encerrada pelo motorista")
            }
        }

        fun openMapFromOutside(context: Context, toDropoff: Boolean) {
            val s = instance
            if (s == null) {
                Toast.makeText(context, "Ligue o Radar para abrir o mapa", Toast.LENGTH_SHORT).show()
                RideNotification.hide(context)
            } else {
                s.handler.post { s.run(s.engine.onMap(SystemClock.uptimeMillis(), toDropoff, fromOutside = true)) }
            }
        }

        const val UBER = "com.ubercab.driver"
        const val NINETY_NINE = "com.app99.driver"
        val DRIVER_APPS = setOf(UBER, NINETY_NINE)
        /** IDs do cartão de oferta vistos na Etapa 1. Variante sem eles cai na leitura da tela (plano B). */
        private val TRIGGERS = mapOf(
            UBER to listOf("primary_touch_area", "ub_driver_offers_browse_pill_container"),
            NINETY_NINE to listOf("broad_order_container"),
        )
        /** Janelas que aparecem por cima sem tirar o app de motorista da frente. */
        private val IGNORED = setOf("com.android.systemui", "com.samsung.android.honeyboard", "com.google.android.inputmethod.latin")
    }
}
