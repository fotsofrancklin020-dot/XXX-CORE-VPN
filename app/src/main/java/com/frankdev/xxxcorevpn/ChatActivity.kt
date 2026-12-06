package com.frankdev.xxxcorevpn

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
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
    private var showingInbox = false
    private var messagePolling = false
    private var messageRequestInFlight = false
    private var messageListView: LinearLayout? = null
    private var messageInputView: EditText? = null
    private var lastRenderedMessages: List<ChatMessage>? = null
    private val messageHandler = Handler(Looper.getMainLooper())
    private val messageTask = object : Runnable {
        override fun run() {
            if (!messagePolling || isFinishing || conversationId == null) return
            requestMessages()
            messageHandler.postDelayed(this, 7_000L)
        }
    }

    private val presenceHandler = Handler(Looper.getMainLooper())
    private var presencePolling = false
    private var onlineCountView: TextView? = null
    private val presenceAnimations = mutableMapOf<TextView, ValueAnimator>()
    private val conversationDots = mutableMapOf<String, TextView>()
    private val presenceTask = object : Runnable {
        override fun run() {
            if (!presencePolling || isFinishing) return
            task({ ChatAuthManager.presence(this@ChatActivity) }) { presence ->
                if (presencePolling && !isFinishing) {
                    onlineCountView?.text = "● ${presence.onlineCount} en ligne"
                    onlineCountView?.alpha = 1f
                    updatePresenceDots(presence.onlineUsers.toSet())
                }
            }
            presenceHandler.postDelayed(this, 30_000L)
        }
    }

    private fun startPresence() {
        presencePolling = true
        presenceHandler.removeCallbacks(presenceTask)
        presenceTask.run()
    }

    private fun stopPresence() {
        presencePolling = false
        presenceHandler.removeCallbacks(presenceTask)
        presenceAnimations.values.forEach { it.cancel() }
        presenceAnimations.clear()
    }

    private fun addOnlineIndicator(parent: LinearLayout): TextView {
        val dot = TextView(this).apply {
            text = "●"
            textSize = 17f
            setTextColor(Color.rgb(0, 230, 118))
            alpha = 0f
            setPadding(8, 8, 8, 8)
        }
        parent.addView(dot)
        return dot
    }

    private fun updatePresenceDots(onlineUsers: Set<String>) {
        val online = onlineUsers.map { it.trim().lowercase(java.util.Locale.ROOT) }.toSet()
        conversationDots.forEach { (username, dot) ->
            val isOnline = username in online
            val running = presenceAnimations[dot]
            if (isOnline && running == null) {
                dot.alpha = 0.25f
                presenceAnimations[dot] = ValueAnimator.ofFloat(0.25f, 1f).apply {
                    duration = 1300L
                    repeatCount = ValueAnimator.INFINITE
                    repeatMode = ValueAnimator.REVERSE
                    interpolator = LinearInterpolator()
                    addUpdateListener { dot.alpha = it.animatedValue as Float }
                    start()
                }
            } else if (!isOnline) {
                running?.cancel()
                presenceAnimations.remove(dot)
                dot.alpha = 0f
            }
        }
    }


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

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun surface() = GradientDrawable().apply {
        cornerRadius = dp(15).toFloat()
        setColor(Color.rgb(27, 25, 48))
        setStroke(dp(1), Color.rgb(67, 55, 112))
    }
    private fun title(value: String) {
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(22))
            addView(TextView(this@ChatActivity).apply {
                text = "XXX-CORE"; textSize = 12f; gravity = Gravity.CENTER
                setTextColor(Color.rgb(0, 210, 255)); typeface = Typeface.DEFAULT_BOLD
            })
            addView(TextView(this@ChatActivity).apply {
                text = value; textSize = 25f; gravity = Gravity.CENTER
                setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(5), 0, dp(5))
            })
            addView(TextView(this@ChatActivity).apply {
                text = "FRANKDEV BUILD  ·  SUPPORT MONDIAL"; textSize = 10f
                gravity = Gravity.CENTER; setTextColor(Color.rgb(170, 150, 210))
            })
        })
    }
    private fun button(value: String, action: () -> Unit) {
        root.addView(Button(this).apply {
            text = value; isAllCaps = false; textSize = 14f
            typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.rgb(91, 48, 190), Color.rgb(0, 145, 210))).apply { cornerRadius = dp(14).toFloat() }
            setOnClickListener { action() }
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8); bottomMargin = dp(5) } })
    }
    private fun styleInput(input: EditText) {
        input.setTextColor(Color.WHITE); input.setHintTextColor(Color.rgb(150, 145, 175))
        input.textSize = 15f; input.background = surface()
        input.setPadding(dp(16), dp(12), dp(16), dp(12))
    }
    private fun sectionLabel(value: String) {
        root.addView(TextView(this).apply {
            text = value; textSize = 11f; letterSpacing = 0.12f
            typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.rgb(0, 210, 255))
            setPadding(dp(4), dp(18), dp(4), dp(8))
        })
    }

    private fun auth() {
        showingInbox = false
        stopPresence()
        root.removeAllViews()
        title(t("title"))
        sectionLabel("ACCÈS SÉCURISÉ")
        val username = EditText(this).apply { hint = t("username"); styleInput(this) }
        val password = EditText(this).apply {
            hint = t("password")
            inputType = 129
            styleInput(this)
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
        showingInbox = true
        presenceAnimations.values.forEach { it.cancel() }
        presenceAnimations.clear()
        conversationDots.clear()
        root.removeAllViews()
        title(t("title"))
        onlineCountView = TextView(this).apply { text = "● Présence en ligne…"; textSize = 14f; setTextColor(Color.rgb(0, 230, 118)); setPadding(4, 4, 4, 12) }
        root.addView(onlineCountView)
        startPresence()
        button(t("new")) {
            val input = EditText(this).apply { hint = t("username_exact"); styleInput(this) }
            AlertDialog.Builder(this).setTitle(t("new_title")).setView(input)
                .setNegativeButton(t("cancel"), null)
                .setPositiveButton(t("open")) { _, _ ->
                    task({ ChatAuthManager.open(this, input.text.toString()) }) {
                        conversationId = it
                        messages()
                    }
                }.show()
        }
        button(t("refresh")) { stopPresence(); inbox() }
        button(t("logout")) {
            task({ ChatAuthManager.logout(this) }) { auth() }
        }
        task({ Pair(ChatAuthManager.conversations(this), ChatAuthManager.presence(this).onlineUsers.toSet()) }) { result ->
            val conversations = result.first
            val online = result.second
            conversationDots.clear()
            conversations.forEach { item ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    background = surface()
                }
                val dot = addOnlineIndicator(row)
                conversationDots[item.title.trim().lowercase(java.util.Locale.ROOT)] = dot
                val entry = TextView(this).apply {
                    text = item.title + "\n" + (item.lastMessage.ifBlank { "Démarrer la conversation" })
                    textSize = 13f
                    maxLines = 2
                    setTextColor(Color.WHITE)
                    setPadding(dp(10), dp(7), dp(8), dp(7))
                    setOnClickListener {
                        stopPresence()
                        conversationId = item.id
                        messages()
                    }
                    isClickable = true
                    isFocusable = true
                }
                row.addView(entry, LinearLayout.LayoutParams(0, dp(58), 1f))
                root.addView(row, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(76)).apply { bottomMargin = dp(8) })
            }
            updatePresenceDots(online)
        }
    }

    private fun messages() {
        showingInbox = false
        stopPresence()
        stopMessagePolling()
        lastRenderedMessages = null
        root.removeAllViews()
        title(t("conversation"))
        button(t("back")) {
            stopMessagePolling()
            conversationId = null
            inbox()
        }
        val messageList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        messageListView = messageList
        root.addView(messageList)
        sectionLabel("VOTRE MESSAGE")
        val input = EditText(this).apply {
            hint = t("write")
            styleInput(this)
            minLines = 2
            gravity = Gravity.TOP
        }
        messageInputView = input
        root.addView(input)
        button(t("send")) {
            val id = conversationId ?: return@button
            val body = input.text.toString().trim()
            if (body.isNotEmpty()) {
                task({ ChatAuthManager.send(this, id, body) }) {
                    input.setText("")
                    requestMessages(forceRender = true)
                }
            }
        }
        requestMessages(forceRender = true)
        startMessagePolling()
    }

    private fun startMessagePolling() {
        if (conversationId == null || isFinishing) return
        messagePolling = true
        messageHandler.removeCallbacks(messageTask)
        messageHandler.postDelayed(messageTask, 7_000L)
    }

    private fun stopMessagePolling() {
        messagePolling = false
        messageHandler.removeCallbacks(messageTask)
    }

    private fun requestMessages(forceRender: Boolean = false) {
        val id = conversationId ?: return
        if (messageRequestInFlight || isFinishing) return
        messageRequestInFlight = true
        executor.execute {
            try {
                val items = ChatAuthManager.messages(this@ChatActivity, id)
                runOnUiThread {
                    messageRequestInFlight = false
                    if (isFinishing || conversationId != id || showingInbox) return@runOnUiThread
                    if (forceRender || items != lastRenderedMessages) {
                        val wasNearBottom = scroll.height + scroll.scrollY >=
                            (scroll.getChildAt(0)?.height ?: 0) - dp(80)
                        renderMessages(items)
                        lastRenderedMessages = items.toList()
                        if (forceRender || wasNearBottom) {
                            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                        }
                    }
                }
            } catch (_: Exception) {
                runOnUiThread { messageRequestInFlight = false }
            }
        }
    }

    private fun renderMessages(items: List<ChatMessage>) {
        val messageList = messageListView ?: return
        messageList.removeAllViews()
        items.forEach { item ->
            val bubble = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(if (item.sender == "FRANKDEV" || item.admin) Color.rgb(45, 37, 83) else Color.rgb(28, 48, 69))
                    setStroke(dp(1), Color.rgb(68, 61, 110))
                }
            }
            bubble.addView(TextView(this).apply {
                text = if (item.admin) "FRANKDEV" else item.sender
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(0, 210, 255))
            })
            bubble.addView(TextView(this).apply {
                text = item.body
                textSize = 14f
                setTextColor(Color.WHITE)
                setPadding(0, dp(4), 0, dp(4))
            })
            bubble.addView(TextView(this).apply {
                text = if (item.createdAt > 0) java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(item.createdAt * 1000L)) else ""
                textSize = 10f
                gravity = Gravity.END
                setTextColor(Color.rgb(170, 165, 190))
            })
            val wrap = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = if (item.admin) Gravity.START else Gravity.END
                setPadding(0, dp(3), 0, dp(3))
                addView(bubble, LinearLayout.LayoutParams(
                    (resources.displayMetrics.widthPixels * 0.76f).toInt(),
                    LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            messageList.addView(wrap)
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

    override fun onStart() {
        super.onStart()
        if (showingInbox) startPresence()
        else if (conversationId != null) startMessagePolling()
    }

    override fun onStop() {
        stopPresence()
        stopMessagePolling()
        super.onStop()
    }

    override fun onDestroy() {
        stopPresence()
        stopMessagePolling()
        executor.shutdown()
        super.onDestroy()
    }
}
