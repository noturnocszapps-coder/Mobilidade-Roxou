package br.com.roxou.mobilidade.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import br.com.roxou.mobilidade.domain.offer.OfferEvaluation
import br.com.roxou.mobilidade.domain.offer.Verdict
import br.com.roxou.mobilidade.domain.radar.RadarEngine
import java.util.Locale
import kotlin.math.abs

/**
 * Janela flutuante pequena. Na oferta mostra só: cor/veredito, R$/km total (busca + viagem),
 * R$/h e a nota do passageiro, mais um alerta quando há bairro evitado ou nota baixa.
 * Some sozinha depois do tempo escolhido (2, 3, 5 ou 10 s). Depois do aceite pode ficar
 * só um botãozinho do Waze (opcional). Arrasta para cima/baixo; a posição na largura
 * (esquerda, centro, direita) vem dos ajustes.
 * Usa a camada da acessibilidade (TYPE_ACCESSIBILITY_OVERLAY): não precisa de permissão extra.
 */
class FloatingPanel(
    private val context: Context,
    private val onConfirm: () -> Unit,
    private val onMap: (toDropoff: Boolean) -> Unit,
    private val onClose: () -> Unit,
    private val onPin: () -> Unit,
) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = context.getSharedPreferences("roxou_overlay", Context.MODE_PRIVATE)
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private val pt = Locale.forLanguageTag("pt-BR")

    // Cores bem vivas: dá para entender o veredito de relance, dirigindo (pedido de 29/11).
    private val green = Color.parseColor("#00E676")
    private val yellow = Color.parseColor("#FFD600")
    private val red = Color.parseColor("#FF1744")
    private val purple = Color.parseColor("#8E44AD")

    private val panelBg = GradientDrawable().apply {
        cornerRadius = dp(14).toFloat()
        setColor(Color.parseColor("#EE141414"))
    }

    private fun text(size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
    }

    private val verdictView = text(13f, bold = true)
    private val mainView = text(22f, bold = true)
    private val detailView = text(13f, Color.parseColor("#DDDDDD"))
    private val alertView = text(13f, Color.WHITE, bold = true).apply {
        setPadding(dp(6), dp(2), dp(6), dp(2))
        background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(red) }
    }
    // Área de toque de 44 dp, mas o desenho do botão continua pequeno (a margem invisível fica
    // em volta da pílula), para não mudar a estética do balão (Fernando, 27/11).
    private fun pill(label: String, bg: Int, fg: Int = Color.BLACK) = text(13f, fg, bold = true).apply {
        text = label
        gravity = Gravity.CENTER
        minHeight = dp(44)
        background = android.graphics.drawable.InsetDrawable(
            GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(bg) }, 0, dp(7), 0, dp(7),
        )
        // O padding vem DEPOIS do fundo: trocar o fundo zera o padding (o texto encostava nas bordas).
        setPadding(dp(12), dp(7), dp(12), dp(7))
    }
    /** Etapa 1: até o passageiro (ponto A). Etapa 2: do ponto A até o destino (ponto B). */
    private val pickupButton = pill("Embarque", Color.parseColor("#33CCFF"))
    private val dropoffButton = pill("Destino", Color.parseColor("#33CCFF"))
    /** Plano B do aceite automático: um toque grava a corrida no histórico. Não aceita nada na Uber/99. */
    private val acceptButton = pill("✔", green)
    /** Fechar: grande e longe do ✔, para não marcar aceite sem querer. */
    private val hideView = text(18f, Color.parseColor("#AAAAAA"), bold = true).apply {
        text = "✕"
        gravity = Gravity.CENTER
        minHeight = dp(44)
        minWidth = dp(44)
    }
    private val buttons = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(pickupButton)
        addView(dropoffButton, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) })
        addView(acceptButton, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) })
        addView(hideView, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(18) })
    }

    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(10), dp(6), dp(10), dp(8))
        background = panelBg
        alpha = 0.95f
        addView(verdictView)
        addView(mainView)
        addView(detailView)
        addView(alertView, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(3) })
        addView(buttons, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(0) })
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply { y = prefs.getInt("y", dp(32)) }

    private var attached = false
    private var view = RadarEngine.View()
    private var evaluation: OfferEvaluation? = null
    private var driverAppOnScreen = false

    init {
        acceptButton.setOnClickListener { onConfirm() }
        pickupButton.setOnClickListener { onMap(false) }
        dropoffButton.setOnClickListener { onMap(true) }
        hideView.setOnClickListener { onClose() }
        setupDrag()
    }

    /**
     * Mostra o que o motor do Radar decidiu ([RadarEngine.view]). A janela não tem lógica própria:
     * oferta, pergunta e botão da corrida vêm todos do motor, que é testado no GitHub.
     */
    fun render(v: RadarEngine.View, e: OfferEvaluation?) {
        if (v == view && e == evaluation) return
        view = v
        evaluation = e
        Diag.update {
            it.copy(panel = when (v.mode) {
                RadarEngine.Mode.NONE -> "escondida"
                RadarEngine.Mode.OFFER -> "mostrando a oferta"
                RadarEngine.Mode.ASK -> "perguntando se aceitou"
                RadarEngine.Mode.RIDE -> "botão do mapa (corrida aceita)"
            })
        }
        draw()
        refreshVisibility()
    }

    fun setDriverAppOnScreen(onScreen: Boolean) {
        if (driverAppOnScreen == onScreen) return
        driverAppOnScreen = onScreen
        refreshVisibility()
    }

    /** Área da janela na tela, para o OCR ignorar o que é nosso. */
    fun screenRect(): Rect? {
        if (!attached) return null
        val loc = IntArray(2)
        root.getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + root.width, loc[1] + root.height)
    }

    fun destroy() {
        if (attached) runCatching { wm.removeView(root) }
        attached = false
    }

    private fun applyPosition() {
        when (PanelPrefs.position(context)) {
            PanelPrefs.Position.LEFT -> { params.gravity = Gravity.TOP or Gravity.START; params.x = dp(8) }
            PanelPrefs.Position.CENTER -> { params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; params.x = 0 }
            PanelPrefs.Position.RIGHT -> { params.gravity = Gravity.TOP or Gravity.END; params.x = dp(8) }
        }
    }

    private fun refreshVisibility() {
        val show = driverAppOnScreen && view.mode != RadarEngine.Mode.NONE && view.offer != null
        if (view.mode == RadarEngine.Mode.OFFER && !driverAppOnScreen) Diag.update { it.copy(panel = "oferta lida, mas escondida: Uber/99 não estava na frente") }
        if (show && !attached) {
            applyPosition()
            runCatching { wm.addView(root, params) }
                .onSuccess { attached = true }
                .onFailure { Diag.error("janela", it) }
        } else if (!show && attached) {
            runCatching { wm.removeView(root) }
            attached = false
        }
    }

    private fun draw() {
        val e = evaluation
        val mode = view.mode
        val offerMode = mode == RadarEngine.Mode.OFFER && e != null
        val color = when {
            e == null || mode != RadarEngine.Mode.OFFER -> purple
            e.blocked -> red
            e.verdict == Verdict.GOOD -> green
            e.verdict == Verdict.BORDERLINE -> yellow
            else -> red
        }
        panelBg.setStroke(dp(if (offerMode) 3 else 1), color)
        if (offerMode && e != null) {
            verdictView.setTextColor(color)
            verdictView.text = when {
                e.blocked -> "⛔ BAIRRO EVITADO"
                e.verdict == Verdict.GOOD -> "COMPENSA"
                e.verdict == Verdict.BORDERLINE -> "NO LIMITE"
                else -> "NÃO COMPENSA"
            } + if (!e.blocked && e.shortReason.isNotBlank()) " · ${e.shortReason}" else ""
            mainView.text = String.format(pt, "R$ %.2f/km", e.perKmCents / 100.0)
            val rating = e.offer.passengerRating?.let { String.format(pt, " · ★ %.2f", it) }.orEmpty()
            // R$/h já conta a busca + a viagem; o total de minutos fica à vista para conferir.
            val approx = if (e.timeEstimated) "≈" else ""
            detailView.text = String.format(pt, "%sR$ %.0f/h · %s%d min", approx, e.perHourCents / 100.0, approx, e.totalMinutes) + rating

            val blockedArea = listOf(e.pickupArea, e.dropoffArea).firstOrNull { it.blocked }
            val unknown = listOf(e.pickupArea, e.dropoffArea).firstOrNull { it.unknownCode != null }
            val alertBg = alertView.background as GradientDrawable
            when {
                blockedArea != null -> {
                    alertView.text = "${if (blockedArea === e.pickupArea) "Embarque" else "Destino"}: ${blockedArea.area}"
                    alertBg.setColor(red)
                    alertView.visibility = View.VISIBLE
                }
                e.lowRating -> {
                    alertView.text = "⚠ Atenção: nota do passageiro"
                    alertBg.setColor(Color.parseColor("#C0392B"))
                    alertView.visibility = View.VISIBLE
                }
                unknown != null -> {
                    alertView.text = "Código ${unknown.unknownCode}: traduza nos Ajustes"
                    alertBg.setColor(Color.parseColor("#444444"))
                    alertView.visibility = View.VISIBLE
                }
                else -> alertView.visibility = View.GONE
            }
        } else {
            alertView.visibility = View.GONE
        }
        val vis = { show: Boolean -> if (show) View.VISIBLE else View.GONE }
        verdictView.visibility = vis(offerMode)
        mainView.visibility = vis(offerMode)
        detailView.visibility = vis(offerMode)

        val o = view.offer
        val hasAddress = o != null && (o.pickupAddress != null || o.dropoffAddress != null)
        val map = PanelPrefs.mapApp(context).label
        when (mode) {
            RadarEngine.Mode.OFFER -> {
                pickupButton.text = "Embarque"
                dropoffButton.text = "Destino"
                pickupButton.textSize = 13f
                dropoffButton.textSize = 13f
                pickupButton.visibility = vis(hasAddress)
                dropoffButton.visibility = vis(hasAddress)
                acceptButton.text = "✔"
                acceptButton.textSize = 15f
                acceptButton.visibility = vis(!view.logged)
            }
            // Sem aceite visto, a janela só PERGUNTA (o botão do mapa parecia aceite; Fernando, 27/11).
            RadarEngine.Mode.ASK -> {
                pickupButton.visibility = View.GONE
                dropoffButton.visibility = View.GONE
                acceptButton.text = "Aceitou esta corrida? ✔ Sim"
                acceptButton.textSize = 14f
                acceptButton.visibility = View.VISIBLE
            }
            // Corrida aceita: só o botão do passo atual.
            RadarEngine.Mode.RIDE -> {
                pickupButton.text = "➜ Ir ao embarque · $map"
                dropoffButton.text = "➜ Ir ao destino · $map"
                pickupButton.textSize = 14f
                dropoffButton.textSize = 14f
                pickupButton.visibility = vis(!view.toDropoff)
                dropoffButton.visibility = vis(view.toDropoff)
                acceptButton.visibility = View.GONE
            }
            RadarEngine.Mode.NONE -> Unit
        }
        pickupButton.alpha = 1f
        dropoffButton.alpha = 1f
        root.requestLayout()
        if (attached) runCatching { wm.updateViewLayout(root, params) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupDrag() {
        var startY = 0
        var touchY = 0f
        var moved = false
        root.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    startY = params.y
                    touchY = ev.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.rawY - touchY
                    if (abs(dy) > dp(8)) moved = true
                    if (moved) {
                        params.y = (startY + dy.toInt()).coerceAtLeast(0)
                        if (attached) runCatching { wm.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        prefs.edit().putInt("y", params.y).apply()
                    } else if (view.mode == RadarEngine.Mode.OFFER) {
                        // Um toque segura a oferta na tela até ela sumir do app.
                        onPin()
                    }
                    true
                }
                else -> false
            }
        }
    }
}
