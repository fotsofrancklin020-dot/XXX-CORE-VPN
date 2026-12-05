package com.frankdev.xxxcorevpn

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.graphics.Color
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

class ChatActivity : Activity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(AppLanguage.wrap(newBase)) }
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private var conversationId: String? = null

    private val translations = mapOf(
        "en" to mapOf("title" to "XXX-CORE CHAT", "username" to "Username", "password" to "Password (10 characters minimum)", "login" to "SIGN IN", "register" to "CREATE ACCOUNT", "back" to "BACK", "new" to "NEW CONVERSATION", "username_exact" to "Exact username", "new_title" to "New conversation", "cancel" to "Cancel", "open" to "Open", "refresh" to "REFRESH", "logout" to "CHAT LOGOUT", "conversation" to "CONVERSATION", "write" to "Write a message…", "send" to "SEND", "error" to "Unknown error"),
        "es" to mapOf("title" to "XXX-CORE CHAT", "username" to "Nombre de usuario", "password" to "Contraseña (mínimo 10 caracteres)", "login" to "INICIAR SESIÓN", "register" to "CREAR CUENTA", "back" to "VOLVER", "new" to "NUEVA CONVERSACIÓN", "username_exact" to "Nombre exacto", "new_title" to "Nueva conversación", "cancel" to "Cancelar", "open" to "Abrir", "refresh" to "ACTUALIZAR", "logout" to "CERRAR CHAT", "conversation" to "CONVERSACIÓN", "write" to "Escribe un mensaje…", "send" to "ENVIAR", "error" to "Error desconocido"),
        "pt" to mapOf("title" to "XXX-CORE CHAT", "username" to "Nome de usuário", "password" to "Senha (mínimo 10 caracteres)", "login" to "ENTRAR", "register" to "CRIAR CONTA", "back" to "VOLTAR", "new" to "NOVA CONVERSA", "username_exact" to "Nome exato", "new_title" to "Nova conversa", "cancel" to "Cancelar", "open" to "Abrir", "refresh" to "ATUALIZAR", "logout" to "SAIR DO CHAT", "conversation" to "CONVERSA", "write" to "Escreva uma mensagem…", "send" to "ENVIAR", "error" to "Erro desconhecido"),
        "de" to mapOf("title" to "XXX-CORE CHAT", "username" to "Benutzername", "password" to "Passwort (mindestens 10 Zeichen)", "login" to "ANMELDEN", "register" to "KONTO ERSTELLEN", "back" to "ZURÜCK", "new" to "NEUES GESPRÄCH", "username_exact" to "Exakter Benutzername", "new_title" to "Neues Gespräch", "cancel" to "Abbrechen", "open" to "Öffnen", "refresh" to "AKTUALISIEREN", "logout" to "CHAT ABMELDEN", "conversation" to "GESPRÄCH", "write" to "Nachricht schreiben…", "send" to "SENDEN", "error" to "Unbekannter Fehler"),
        "ar" to mapOf("title" to "XXX-CORE CHAT", "username" to "اسم المستخدم", "password" to "كلمة المرور (10 أحرف على الأقل)", "login" to "تسجيل الدخول", "register" to "إنشاء حساب", "back" to "رجوع", "new" to "محادثة جديدة", "username_exact" to "اسم المستخدم بالكامل", "new_title" to "محادثة جديدة", "cancel" to "إلغاء", "open" to "فتح", "refresh" to "تحديث", "logout" to "تسجيل الخروج", "conversation" to "المحادثة", "write" to "اكتب رسالة…", "send" to "إرسال", "error" to "خطأ غير معروف")
    )

    private fun t(key: String): String {
        val code = AppLanguage.currentCode(this)
        val french = mapOf("title" to "XXX-CORE CHAT", "username" to "Nom d'utilisateur", "password" to "Mot de passe (10 caractères minimum)", "login" to "SE CONNECTER", "register" to "CRÉER UN COMPTE", "back" to "RETOUR", "new" to "NOUVELLE CONVERSATION", "username_exact" to "Nom d'utilisateur exact", "new_title" to "Nouvelle conversation", "cancel" to "Annuler", "open" to "Ouvrir", "refresh" to "ACTUALISER", "logout" to "DÉCONNEXION CHAT", "conversation" to "CONVERSATION", "write" to "Écrire un message…", "send" to "ENVOYER", "error" to "Erreur inconnue")
        return translations[code]?.get(key) ?: french[key] ?: key
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 20, 20, 20)
            setBackgroundColor(Color.rgb(18, 18, 24))
        }
        scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(scroll)
        if (ChatAuthManager.hasSession(this)) inbox() else auth()
    }

    private fun title(value: String) {
        root.addView(TextView(this).apply {
            text = value
            textSize = 23f
            setTextColor(Color.rgb(190, 120, 255))
            setPadding(0, 16, 0, 20)
        })
    }

    private fun button(value: String, action: () -> Unit) {
        root.addView(Button(this).apply { text = value; setOnClickListener { action() } })
    }

    private fun auth() {
        root.removeAllViews()
        title(t("title"))
        val username = EditText(this).apply { hint = t("username") }
        val password = EditText(this).apply {
            hint = t("password")
            inputType = 129
        }
        root.addView(username)
        root.addView(password)
        button(t("login")) {
            task({ ChatAuthManager.login(this, username.text.toString(), password.text.toString()) }) { inbox() }
        }
        button(t("register")) {
            task({
                ChatAuthManager.register(this, username.text.toString(), password.text.toString())
                ChatAuthManager.login(this, username.text.toString(), password.text.toString())
            }) { inbox() }
        }
        button(t("back")) { finish() }
    }

    private fun inbox() {
        root.removeAllViews()
        title(t("title"))
        button(t("new")) {
            val input = EditText(this).apply { hint = t("username_exact") }
            AlertDialog.Builder(this).setTitle(t("new_title")).setView(input)
                .setNegativeButton(t("cancel"), null)
                .setPositiveButton(t("open")) { _, _ ->
                    task({ ChatAuthManager.open(this, input.text.toString()) }) {
                        conversationId = it
                        messages()
                    }
                }.show()
        }
        button(t("refresh")) { inbox() }
        button(t("logout")) {
            task({ ChatAuthManager.logout(this) }) { auth() }
        }
        task({ ChatAuthManager.conversations(this) }) { conversations ->
            conversations.forEach { item ->
                button(item.title + if (item.lastMessage.isBlank()) "" else "\n" + item.lastMessage) {
                    conversationId = item.id
                    messages()
                }
            }
        }
    }

    private fun messages() {
        root.removeAllViews()
        title(t("conversation"))
        button(t("back")) { inbox() }
        val messageList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(messageList)
        task({ ChatAuthManager.messages(this, conversationId ?: "") }) { items ->
            messageList.removeAllViews()
            items.forEach { item ->
                messageList.addView(TextView(this).apply {
                    text = (if (item.admin) "FRANKDEV" else item.sender) + "\n" + item.body
                    setTextColor(Color.WHITE)
                    setPadding(8, 10, 8, 10)
                })
            }
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
        val input = EditText(this).apply { hint = t("write") }
        root.addView(input)
        button(t("send")) {
            val id = conversationId ?: return@button
            val body = input.text.toString().trim()
            if (body.isNotEmpty()) task({ ChatAuthManager.send(this, id, body) }) { messages() }
        }
    }

    private fun <T> task(work: () -> T, done: (T) -> Unit) {
        executor.execute {
            try {
                val result = work()
                runOnUiThread { if (!isFinishing) done(result) }
            } catch (error: Exception) {
                runOnUiThread {
                    if (!isFinishing) AlertDialog.Builder(this).setTitle(t("title"))
                        .setMessage(error.message ?: t("error")).setPositiveButton("OK", null).show()
                }
            }
        }
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }
}
