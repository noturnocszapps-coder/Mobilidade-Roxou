package br.com.roxou.mobilidade.overlay

import android.content.Context
import java.io.File

/**
 * Detalhes das corridas ACEITAS (nota, busca, viagem, embarque e destino), para a aba Corridas.
 * Fica só no celular, num arquivo do app. Ofertas recusadas nunca guardam endereço.
 */
object TripDetails {
    data class Detalhe(
        val tripId: String,
        val nota: Double?,
        val buscaMin: Int, val buscaKm: Double,
        val viagemMin: Int, val viagemKm: Double,
        val embarque: String?, val destino: String?,
    )

    private const val FILE = "corridas_detalhe.txt"
    private const val SEP = "\u001F"

    private fun clean(s: String?) = s?.replace(SEP, " ")?.replace("\n", " ")?.trim().orEmpty()

    @Synchronized
    fun salvar(c: Context, d: Detalhe) {
        runCatching {
            val f = File(c.filesDir, FILE)
            f.appendText(listOf(d.tripId, d.nota?.toString().orEmpty(), d.buscaMin, d.buscaKm, d.viagemMin, d.viagemKm, clean(d.embarque), clean(d.destino)).joinToString(SEP) + "\n")
            if (f.length() > 1_000_000) f.writeText(f.readLines().takeLast(3_000).joinToString("\n", postfix = "\n"))
        }
    }

    @Synchronized
    fun ler(c: Context): Map<String, Detalhe> = runCatching {
        val f = File(c.filesDir, FILE)
        if (!f.exists()) return emptyMap()
        f.readLines().mapNotNull { linha ->
            val p = linha.split(SEP)
            if (p.size < 8) return@mapNotNull null
            Detalhe(p[0], p[1].toDoubleOrNull(), p[2].toIntOrNull() ?: 0, p[3].toDoubleOrNull() ?: 0.0,
                p[4].toIntOrNull() ?: 0, p[5].toDoubleOrNull() ?: 0.0, p[6].ifBlank { null }, p[7].ifBlank { null })
        }.associateBy { it.tripId }
    }.getOrDefault(emptyMap())
}
