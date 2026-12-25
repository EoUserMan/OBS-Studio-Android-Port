package com.eouser.obs.capture

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException

class AccountsActivity : Activity() {
    companion object {
        private const val WEB_CLIENT_ID = "879481206611-2f4bdjsjhooivli4adj8t43kt540i3bt.apps.googleusercontent.com"
        private const val YOUTUBE_SCOPE = "https://www.googleapis.com/auth/youtube"
        private const val REQUEST_GOOGLE = 7101
        private const val REQUEST_YOUTUBE = 7102
        private const val PREFS = "obs_google_accounts"
    }

    private val bg = Color.rgb(9, 12, 18)
    private val panel = Color.rgb(17, 23, 34)
    private val panel2 = Color.rgb(25, 33, 48)
    private val white = Color.rgb(241, 244, 250)
    private val muted = Color.rgb(147, 157, 176)
    private val accent = Color.rgb(91, 142, 255)
    private lateinit var googleStatus: TextView
    private lateinit var youtubeStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(bg)
        }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val heading = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        heading.addView(txt("Contas e destinos", 20, white, true))
        heading.addView(txt("AUTENTICAÇÃO E SAÍDA DE TRANSMISSÃO", 9, muted, true))
        header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(btn("VOLTAR", panel2, white) { finish() })
        root.addView(header, LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(5) })

        root.addView(section("CONTAS GOOGLE"))
        val accountsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val googleCard = card("Conta Google", "Login independente", "Identifica a conta no aplicativo. Não autoriza o canal do YouTube.", "ENTRAR COM GOOGLE") { startGoogleLogin(false) }
        googleStatus = txt("", 10, muted, false)
        googleCard.addView(googleStatus)
        accountsRow.addView(googleCard, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })

        val youtubeCard = card("YouTube", "Acesso ao canal", "Consentimento OAuth separado para recursos do YouTube.", "CONECTAR YOUTUBE") { startGoogleLogin(true) }
        youtubeStatus = txt("", 10, muted, false)
        youtubeCard.addView(youtubeStatus)
        accountsRow.addView(youtubeCard, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(6) })
        root.addView(accountsRow)

        root.addView(section("DESTINOS DE TRANSMISSÃO").apply { setPadding(0, dp(10), 0, dp(6)) })
        val destinationsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val rtmpCard = card("RTMP / RTMPS", "Servidor personalizado", "Inicie a transmissão pelo botão TRANSMITIR no estúdio principal.", "VOLTAR AO ESTÚDIO") { finish() }
        destinationsRow.addView(rtmpCard, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
        val twitchCard = card("Twitch", "Próxima etapa", "A integração com Twitch ainda está em desenvolvimento.", "EM BREVE") { }.apply {
            getChildAt(childCount - 1).isEnabled = false
        }
        destinationsRow.addView(twitchCard, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(6) })
        root.addView(destinationsRow)
        root.addView(txt("Kick e Facebook Live não fazem parte dos destinos deste projeto.", 9, muted, false).apply { setPadding(0, dp(5), 0, 0) })
        root.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        root.addView(txt("A autorização do YouTube é armazenada no servidor seguro. O login Google independente não concede acesso ao canal.", 9, muted, false))

        setContentView(ScrollView(this).apply { isFillViewport = true; addView(root) })
        refreshStatuses()
    }

    private fun startGoogleLogin(forYouTube: Boolean) {
        val builder = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
        if (forYouTube) {
            builder.requestScopes(com.google.android.gms.common.api.Scope(YOUTUBE_SCOPE))
            builder.requestIdToken(WEB_CLIENT_ID)
            builder.requestServerAuthCode(WEB_CLIENT_ID, true)
        }
        val client = GoogleSignIn.getClient(this, builder.build())
        startActivityForResult(client.signInIntent, if (forYouTube) REQUEST_YOUTUBE else REQUEST_GOOGLE)
    }

    @Deprecated("Google Play Services sign-in result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_GOOGLE && requestCode != REQUEST_YOUTUBE) return
        if (data == null) {
            showAuthError(if (resultCode == RESULT_CANCELED)
                "O fluxo de login foi cancelado antes de retornar uma resposta do Google. Se você não cancelou, confira a conexão e tente novamente."
            else "O Google não retornou os dados de autenticação (resultado $resultCode).")
            return
        }
        try {
            val account = GoogleSignIn.getSignedInAccountFromIntent(data)
                .getResult(ApiException::class.java)
            if (requestCode == REQUEST_GOOGLE) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("google_email", account.email ?: "")
                    .putString("google_name", account.displayName ?: "")
                    .apply()
                refreshStatuses()
                AlertDialog.Builder(this).setTitle("Google conectado")
                    .setMessage("Conta autenticada: ${account.email ?: account.displayName ?: "Conta Google"}\n\nEste login não concede acesso ao YouTube.")
                    .setPositiveButton("OK", null).show()
            } else {
                handleYouTubeAuthorization(account)
            }
        } catch (e: ApiException) {
            val detail = when (e.statusCode) {
                10 -> "Erro de configuração OAuth (DEVELOPER_ERROR). Confira o package name com.eouser.obs, o SHA-1 do certificado usado nesta compilação e o cliente OAuth Android no Google Cloud."
                12501 -> "O login foi cancelado na tela do Google (SIGN_IN_CANCELLED)."
                7 -> "Sem conexão com os serviços do Google (NETWORK_ERROR)."
                8 -> "Erro interno dos serviços do Google. Tente novamente."
                12500 -> "Falha interna no login Google. Confira a configuração OAuth e tente novamente."
                else -> "O Google recusou a autenticação. Código de status: ${e.statusCode}."
            }
            showAuthError(detail)
        } catch (e: Exception) {
            showAuthError("Não foi possível concluir a autenticação: ${e.localizedMessage ?: "erro desconhecido"}")
        }
    }

    private fun handleYouTubeAuthorization(account: GoogleSignInAccount) {
        val authCode = account.serverAuthCode
        if (authCode.isNullOrBlank()) {
            showAuthError("O Google não retornou o código de autorização do YouTube. Confira o Web Client ID e tente novamente.")
            return
        }
        val progress = ProgressDialog.show(this, "Conectando YouTube", "Trocando autorização com o servidor seguro...", true, false)
        Thread {
            try {
                val result = YouTubeMetadataClient.exchangeCode(authCode)
                val sessionToken = result.optString("session_token")
                val email = result.optString("email")
                if (sessionToken.isBlank() || email.isBlank()) throw IllegalStateException("O servidor não retornou uma sessão válida.")
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("youtube_email", email)
                    .putString("youtube_session_token", sessionToken)
                    .putBoolean("youtube_consent_granted", true)
                    .apply()
                runOnUiThread {
                    progress.dismiss()
                    refreshStatuses()
                    AlertDialog.Builder(this).setTitle("YouTube conectado")
                        .setMessage("Conta autorizada: $email\\n\\nO OBS Android já pode atualizar título, descrição e miniatura das transmissões do canal.")
                        .setPositiveButton("OK", null).show()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    progress.dismiss()
                    showAuthError(error.message ?: "Falha ao concluir a conexão segura com o YouTube.")
                }
            }
        }.start()
    }

    private fun refreshStatuses() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val googleEmail = prefs.getString("google_email", null)
        val youtubeEmail = prefs.getString("youtube_email", null)
        googleStatus.text = if (!googleEmail.isNullOrBlank()) "Conectado: $googleEmail" else "Não conectado"
        youtubeStatus.text = if (!youtubeEmail.isNullOrBlank() && prefs.getBoolean("youtube_consent_granted", false))
            "Conectado: $youtubeEmail" else "YouTube não autorizado"
    }

    private fun showAuthError(message: String) {
        AlertDialog.Builder(this).setTitle("Não foi possível conectar")
            .setMessage(message).setPositiveButton("OK", null).show()
    }

    private fun section(value: String) = txt(value, 11, accent, true).apply {
        setPadding(0, dp(8), 0, dp(8))
    }

    private fun card(name: String, subtitle: String, detail: String, action: String, callback: () -> Unit): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = rounded(panel, 13)
        }
        box.addView(txt(name, 14, white, true))
        box.addView(txt(subtitle, 10, white, true))
        box.addView(txt(detail, 9, muted, false).apply { setPadding(0, dp(4), 0, dp(7)) })
        box.addView(btn(action, panel2, white, callback), LinearLayout.LayoutParams(-1, dp(32)))
        box.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        return box
    }

    private fun txt(value: String, size: Int, color: Int, bold: Boolean) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun btn(value: String, color: Int, textColor: Int, callback: () -> Unit) = Button(this).apply {
        text = value
        textSize = 9f
        isAllCaps = false
        setTextColor(textColor)
        typeface = Typeface.DEFAULT_BOLD
        background = rounded(color, 9)
        stateListAnimator = null
        setOnClickListener { callback() }
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
