package br.com.roxou.mobilidade.data.conta

import android.content.Context
import android.os.Build
import br.com.roxou.mobilidade.data.BuildConfig
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class VersaoNova(val versionCode: Long, val versionName: String, val notas: String, val urlDownload: String)

/**
 * Atualização pela internet: pergunta à API do Roxou se há APK mais novo no canal deste app
 * ("testador" ou "completo"). Sem servidor configurado ou sem internet, não faz nada.
 */
object Atualizacao {
    suspend fun verificar(context: Context): VersaoNova? = withContext(Dispatchers.IO) {
        val base = BuildConfig.API_URL.trimEnd('/')
        if (base.isBlank()) return@withContext null
        val testador = LicencaStore.get(context).testador
        val canal = if (testador) "testador" else "completo"
        val chave = if (testador) "" else BuildConfig.CANAL_CHAVE
        if (canal == "completo" && chave.isBlank()) return@withContext null
        runCatching {
            val con = (URL("$base/v1/app/$canal/versao").openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000; readTimeout = 10_000
                if (chave.isNotBlank()) setRequestProperty("X-Canal-Chave", chave)
            }
            val json = con.inputStream.bufferedReader().use { JSONObject(it.readText()) }
            con.disconnect()
            val atual = context.packageManager.getPackageInfo(context.packageName, 0).let {
                if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
            }
            val nova = json.getLong("versionCode")
            if (nova <= atual) return@runCatching null
            val q = if (chave.isNotBlank()) "?chave=" + URLEncoder.encode(chave, "UTF-8") else ""
            VersaoNova(nova, json.optString("versionName", nova.toString()), json.optString("notas"), base + json.getString("url") + q)
        }.getOrNull()
    }
}
