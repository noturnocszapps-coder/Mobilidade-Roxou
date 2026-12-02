package br.com.roxou.mobilidade

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.roxou.mobilidade.design.RoxouColors
import br.com.roxou.mobilidade.design.RoxouDesignTheme

private const val PREFS = "roxou_app"
private const val CHAVE = "divulgacao_acessibilidade_v1"
const val POLITICA_URL = "https://api-mobilidade.roxou.com.br/privacidade"

/**
 * Abre a acessibilidade do Android. Na primeira vez, mostra antes a divulgação (o que o app lê e
 * o que não lê) e só segue se o motorista tocar em "Concordo". Exigência da Play Store e do
 * Play Protect para apps com serviço de acessibilidade.
 */
fun abrirLeituraDeOfertas(context: Context) {
    val aceitou = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(CHAVE, false)
    val intent = if (aceitou) Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS) else Intent(context, DivulgacaoActivity::class.java)
    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

class DivulgacaoActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RoxouDesignTheme {
                DivulgacaoScreen(
                    onConcordo = {
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(CHAVE, true).apply()
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        finish()
                    },
                    onAgoraNao = { finish() },
                )
            }
        }
    }
}

@Composable
private fun DivulgacaoScreen(onConcordo: () -> Unit, onAgoraNao: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(RoxouColors.Background).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Antes de ligar a leitura", color = RoxouColors.TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(
            "O Roxou usa o serviço de acessibilidade do Android para ler as ofertas de corrida e mostrar, na janela flutuante, se a corrida compensa.",
            color = RoxouColors.TextSecondary, fontSize = 15.sp,
        )
        Bloco(
            "O que o Roxou lê",
            "Só os apps Uber Driver e 99 Motorista: valor, km, tempos, nota do passageiro e bairros da oferta, e se a corrida foi aceita.",
        )
        Bloco(
            "Print da oferta",
            "Quando a oferta não tem texto, o Roxou tira um print só na memória, lê os números no próprio celular e apaga a imagem na hora. Nenhuma imagem é salva ou enviada.",
        )
        Bloco(
            "O que o Roxou NÃO faz",
            "Não lê bancos, mensagens, senhas, navegador nem nenhum outro app (o Android bloqueia). Não clica, não digita e nunca aceita nem recusa corridas.",
        )
        Bloco(
            "Onde ficam os dados",
            "No seu celular. A internet é usada só para a conta, a licença e as atualizações do app. Você pode desligar a leitura quando quiser em Acessibilidade.",
        )
        Spacer(Modifier.height(6.dp))
        Button(
            onClick = onConcordo,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = RoxouColors.Purple),
        ) { Text("Concordo, ligar a leitura", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        val context = androidx.compose.ui.platform.LocalContext.current
        TextButton(onClick = {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(POLITICA_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }, modifier = Modifier.fillMaxWidth()) {
            Text("Ler a política de privacidade", color = RoxouColors.PurpleSoft)
        }
        TextButton(onClick = onAgoraNao, modifier = Modifier.fillMaxWidth()) {
            Text("Agora não", color = RoxouColors.TextSecondary)
        }
    }
}

@Composable
private fun Bloco(titulo: String, texto: String) {
    Column(
        Modifier.fillMaxWidth().background(RoxouColors.SurfaceCard, androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(titulo, color = RoxouColors.PurpleSoft, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(texto, color = RoxouColors.TextPrimary, fontSize = 14.sp)
    }
}
