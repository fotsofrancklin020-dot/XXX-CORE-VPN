package com.frankdev.xxxcorevpn

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.graphics.Color
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

class ChatActivity : Activity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(AppLanguage.wrap(newBase)) }
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var root: LinearLayout
    private var conversationId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 20, 20, 20)
            setBackgroundColor(Color.rgb(18, 18, 24))
        }
        setContentView(root)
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
        title("XXX-CORE CHAT")
        val username = EditText(this).apply { hint = "Nom d'utilisateur" }
        val password = EditText(this).apply {
            hint = "Mot de passe (10 caractères minimum)"
            inputType = 129
        }
        root.addView(username)
        root.addView(password)
        button("SE CONNECTER") {
            task({ ChatAuthManager.login(this, username.text.toString(), password.text.toString()) }) { inbox() }
        }
        button("CRÉER UN COMPTE") {
            task({
                ChatAuthManager.register(this, username.text.toString(), password.text.toString())
                ChatAuthManager.login(this, username.text.toString(), password.text.toString())
            }) { inbox() }
        }
        button("RETOUR") { finish() }
    }

    private fun inbox() {
        root.removeAllViews()
        title("XXX-CORE CHAT")
        button("NOUVELLE CONVERSATION") {
            val input = EditText(this).apply { hint = "Nom d'utilisateur exact" }
            AlertDialog.Builder(this).setTitle("Nouvelle conversation").setView(input)
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Ouvrir") { _, _ ->
                    task({ ChatAuthManager.open(this, input.text.toString()) }) {
                        conversationId = it
                        messages()
                    }
                }.show()
        }
        button("ACTUALISER") { inbox() }
        button("DÉCONNEXION CHAT") {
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
        title("CONVERSATION")
        button("RETOUR") { inbox() }
        task({ ChatAuthManager.messages(this, conversationId ?: "") }) { items ->
            items.forEach { item ->
                root.addView(TextView(this).apply {
                    text = (if (item.admin) "FRANKDEV" else item.sender) + "\n" + item.body
                    setTextColor(Color.WHITE)
                    setPadding(8, 10, 8, 10)
                })
            }
        }
        val input = EditText(this).apply { hint = "Écrire un message…" }
        root.addView(input)
        button("ENVOYER") {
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
                    if (!isFinishing) AlertDialog.Builder(this).setTitle("XXX-CORE Chat")
                        .setMessage(error.message ?: "Erreur inconnue").setPositiveButton("OK", null).show()
                }
            }
        }
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }
}