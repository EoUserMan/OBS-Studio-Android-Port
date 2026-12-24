package com.eouser.obs.capture
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView

class AccountsActivity : Activity() {
    private val bg = Color.rgb(12, 14, 19)
    private val panel = Color.rgb(22, 25, 33)
    private val panel2 = Color.rgb(30, 34, 44)
    private val white = Color.rgb(241, 244, 250)
    private val muted = Color.rgb(147, 157, 176)
    private val accent = Color.rgb(83, 139, 255)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(16)); setBackgroundColor(bg) }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val heading = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        heading.addView(txt("Contas e destinos", 23, white, true))
        heading.addView(txt("CONECTE SUAS PLATAFORMAS DE TRANSMISSÃO", 9, muted, true))
        header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(btn("VOLTAR", panel2, white) { finish() })
        root.addView(header, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(12) })
        root.addView(section("YOUTUBE"))
        root.addView(card("YouTube", "Login dedicado do YouTube", "Autorizar o canal e os recursos de transmissão.", "CONECTAR COM YOUTUBE") { setup("YouTube", "Configure OAuth Client ID e habilite YouTube Data API v3 e YouTube Live Streaming API no Google Cloud Console.") })
        root.addView(card("Google", "Entrar com sua conta Google", "Autenticação Google separada; o YouTube exige consentimento próprio.", "ENTRAR COM GOOGLE") { setup("Google", "Configure Google Identity Services e um OAuth Client ID para com.eouser.obs. O acesso ao YouTube exige escopos e consentimento explícito.") })
        root.addView(section("OUTRAS PLATAFORMAS").apply { setPadding(0, dp(16), 0, dp(7)) })
        root.addView(card("Twitch", "Conectar conta Twitch", "OAuth para identificar o canal e autorizar recursos.", "CONFIGURAR TWITCH") { setup("Twitch", "Registre o app no Twitch Developer Console e configure Client ID, redirect URI e escopos.") })
        root.addView(card("Facebook Live", "Conectar conta Meta", "Permissões de transmissão dependem da aprovação da Meta.", "CONFIGURAR META") { setup("Facebook Live", "É necessário aplicativo Meta aprovado, OAuth redirect URI e permissões de Live Video.") })
        root.addView(card("Kick", "Conectar conta Kick", "Integração depende da API e das permissões oficiais disponíveis.", "CONFIGURAR KICK") { setup("Kick", "A integração depende de credenciais oficiais e endpoints de transmissão disponibilizados pela Kick.") })
        root.addView(card("RTMP personalizado", "Servidor próprio", "Destino RTMP/RTMPS para um servidor compatível.", "CONFIGURAR RTMP") { setup("RTMP", "O formulário de destino será conectado ao encoder quando o pipeline de transmissão estiver pronto. Não insira chaves nesta versão.") })
        root.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        root.addView(txt("Nenhuma conta conectada. O estado só muda após autenticação real.", 10, muted, false))
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(root) }
        setContentView(scroll)
    }

    private fun section(value: String) = txt(value, 11, accent, true).apply { setPadding(0, dp(8), 0, dp(8)) }
    private fun card(name: String, subtitle: String, detail: String, action: String, callback: () -> Unit): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(13), dp(10), dp(13), dp(10)); background = rounded(panel, 13) }
        box.addView(txt(name, 15, white, true))
        box.addView(txt(subtitle, 10, white, true))
        box.addView(txt(detail, 9, muted, false).apply { setPadding(0, dp(4), 0, dp(7)) })
        box.addView(btn(action, panel2, white, callback), LinearLayout.LayoutParams(-1, dp(36)))
        box.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) }
        return box
    }
    private fun setup(provider: String, detail: String) {
        AlertDialog.Builder(this).setTitle(provider + " ainda não configurado").setMessage(detail + "\n\nA tela está preparada, mas a conexão não será simulada. São necessárias credenciais oficiais e o fluxo OAuth de retorno.").setPositiveButton("ENTENDI", null).show()
    }
    private fun txt(value: String, size: Int, color: Int, bold: Boolean) = TextView(this).apply { text = value; textSize = size.toFloat(); setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD) }
    private fun btn(value: String, color: Int, textColor: Int, callback: () -> Unit) = Button(this).apply { text = value; textSize = 9f; isAllCaps = false; setTextColor(textColor); typeface = Typeface.DEFAULT_BOLD; background = rounded(color, 9); stateListAnimator = null; setOnClickListener { callback() } }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}