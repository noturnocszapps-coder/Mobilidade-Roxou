package br.com.roxou.mobilidade

import br.com.roxou.mobilidade.domain.summary.Snapshot
import java.time.Duration
import java.util.Locale

/** Resumo mostrado ao encerrar a jornada: ganho, R$/km médio, horas e quanto falta para a meta da semana. */
data class ResumoJornada(val texto: String) {
    companion object {
        private val pt = Locale.forLanguageTag("pt-BR")

        fun de(s: Snapshot): ResumoJornada {
            val trips = s.tripsToday
            val ganho = s.financeToday.grossRevenueCents
            val km = trips.sumOf { it.totalKm ?: 0.0 }
            // Horas: do começo da primeira corrida (busca + viagem) até o fim da última.
            val inicio = trips.minOfOrNull { it.endedAt.minusSeconds(60L * ((it.pickupMinutes ?: 0) + (it.tripMinutes ?: 0))) }
            val fim = trips.maxOfOrNull { it.endedAt }
            val minutos = if (inicio != null && fim != null) Duration.between(inicio, fim).toMinutes().coerceAtLeast(0) else 0
            val faltamSemana = s.goals.remaining
            val texto = buildString {
                appendLine("Corridas: ${trips.size}")
                appendLine(String.format(pt, "Ganho: R$ %.2f", ganho / 100.0))
                if (km > 0) appendLine(String.format(pt, "R$/km médio: R$ %.2f (%.1f km)", ganho / 100.0 / km, km))
                if (minutos > 0) appendLine("Horas rodando: ${minutos / 60}h${"%02d".format(minutos % 60)}")
                if (s.goals.weeklyTarget > 0) {
                    append(if (faltamSemana == 0) "Meta da semana batida!" else "Faltam $faltamSemana corridas para a meta da semana (${s.goals.weeklyTarget})")
                }
            }.trim()
            return ResumoJornada(texto)
        }
    }
}
