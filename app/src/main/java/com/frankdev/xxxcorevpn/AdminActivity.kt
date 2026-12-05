
package com.frankdev.xxxcorevpn

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class AdminActivity : Activity() {
    override fun attachBaseContext(newBase: android.content.Context) { super.attachBaseContext(AppLanguage.wrap(newBase)) }

    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var contentLayout: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var clientsCountText: TextView
    private lateinit var onlineCountText: TextView
    private lateinit var pendingCountText: TextView
    private lateinit var refreshButton: Button
    private lateinit var createClientButton: Button
    private lateinit var requestsContainer: LinearLayout
    private lateinit var clientsContainer: LinearLayout
    private lateinit var chatInboxContainer: LinearLayout

    private val backgroundColor = Color.rgb(12, 10, 35)
    private val accentColor = Color.rgb(0, 210, 255)
    private val purpleColor = Color.rgb(115, 65, 220)
    private val greenColor = Color.rgb(35, 155, 105)
    private val redColor = Color.rgb(170, 45, 75)
    private val orangeColor = Color.rgb(190, 110, 35)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildDashboard()
        verifyAdminSession()
    }

    private fun buildDashboard() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(backgroundColor)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(28), dp(20), dp(20))
        }

        val logo = TextView(this).apply {
            text = "XXX-CORE VPN"
            textSize = 27f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accentColor)
            setShadowLayer(dp(12).toFloat(), 0f, 0f, Color.MAGENTA)
        }

        val subtitle = TextView(this).apply {
            text = "FRANKDEV BUILD"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(210, 130, 255))
        }

        val adminTitle = TextView(this).apply {
            text = "ADMINISTRATEUR"
            textSize = 21f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }

        header.addView(logo, params(0, 48))
        header.addView(subtitle, params(0, 30))
        header.addView(adminTitle, params(0, 45))

        val backButton = createButton("‹  RETOUR AUX ACCÈS", purpleColor) {
            returnToAccessSelector()
        }
        header.addView(backButton, params(0, 48))
        root.addView(header)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
        }

        contentLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(24))
        }

        statusText = TextView(this).apply {
            text = "Vérification de la session..."
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
        }
        contentLayout.addView(statusText, params(0, 42))

        contentLayout.addView(sectionTitle("STATISTIQUES"))

        clientsCountText = statisticCard(
            "Clients enregistrés : --", Color.WHITE
        )
        contentLayout.addView(clientsCountText, params(0, 65))
        contentLayout.addView(space(10))

        onlineCountText = statisticCard(
            "Clients connectés : --", accentColor
        )
        contentLayout.addView(onlineCountText, params(0, 65))
        contentLayout.addView(space(10))

        pendingCountText = statisticCard(
            "Demandes en attente : --",
            Color.rgb(255, 190, 70)
        )
        contentLayout.addView(pendingCountText, params(0, 65))
        contentLayout.addView(space(22))

        contentLayout.addView(sectionTitle("GESTION"))

        refreshButton = createButton(
            "ACTUALISER LES DONNÉES",
            accentColor
        ) {
            loadDashboardData()
        }
        contentLayout.addView(refreshButton, params(0, 54))
        contentLayout.addView(space(12))

        val vpnButton = createButton(
            "OUVRIR L'ESPACE VPN CLIENT",
            purpleColor
        ) {
            startActivity(Intent(this, MainActivity::class.java).putExtra("from_admin", true))
        }
        contentLayout.addView(vpnButton, params(0, 54))
        contentLayout.addView(space(22))

        contentLayout.addView(
            sectionTitle("DEMANDES D'INSCRIPTION")
        )

        val requestDescription = TextView(this).apply {
            text = "Examine les nouvelles inscriptions avant d'autoriser l'accès au VPN."
            textSize = 12f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }
        contentLayout.addView(requestDescription, params(0, 48))

        requestsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        contentLayout.addView(requestsContainer)

        contentLayout.addView(space(22))

        contentLayout.addView(sectionTitle("GESTION DES COMPTES CLIENTS"))

        val clientDescription = TextView(this).apply {
            text = "Crée, suspends, réactive ou supprime les comptes utilisateurs."
            textSize = 12f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }
        contentLayout.addView(clientDescription, params(0, 48))

        createClientButton = createButton(
            "＋ CRÉER UN NOUVEAU CLIENT",
            greenColor
        ) {
            showCreateClientDialog()
        }
        contentLayout.addView(createClientButton, params(0, 54))
        contentLayout.addView(space(14))

        clientsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        contentLayout.addView(clientsContainer)

        contentLayout.addView(space(24))
        contentLayout.addView(sectionTitle("XXX-CORE CHAT — SUPPORT MONDIAL"))
        val chatDescription = TextView(this).apply {
            text = "Réponds aux messages des utilisateurs depuis ton espace administrateur."
            textSize = 12f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }
        contentLayout.addView(chatDescription, params(0, 48))
        val refreshChatButton = createButton("ACTUALISER LA MESSAGERIE", accentColor) {
            loadChatInbox()
        }
        contentLayout.addView(refreshChatButton, params(0, 50))
        contentLayout.addView(space(10))
        chatInboxContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        contentLayout.addView(chatInboxContainer)

        val logoutButton = createButton(
            "DÉCONNEXION ADMINISTRATEUR",
            redColor
        ) {
            confirmLogout()
        }

        contentLayout.addView(space(24))
        contentLayout.addView(logoutButton, params(0, 54))

        val copyright = TextView(this).apply {
            text = "© 2026 FRANKDEV. ALL RIGHTS RESERVED."
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(145, 135, 180))
        }

        contentLayout.addView(space(18))
        contentLayout.addView(copyright, params(0, 28))

        scroll.addView(contentLayout)

        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        setContentView(root)
    }

    private fun verifyAdminSession() {
        statusText.text = "Vérification de la session administrateur..."

        executor.execute {
            try {
                val valid = AdminAuthManager.verifySession(this)

                runOnUiThread {
                    if (valid) {
                        statusText.text = "SESSION ADMINISTRATEUR ACTIVE"
                        loadDashboardData()
                    } else {
                        returnToLogin("Session administrateur absente.")
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    returnToLogin(
                        error.message ?: "Session administrateur invalide."
                    )
                }
            }
        }
    }

    private fun loadDashboardData() {
        refreshButton.isEnabled = false
        createClientButton.isEnabled = false
        statusText.text = "Chargement des données..."

        executor.execute {
            try {
                val clients = AdminAuthManager.getClients(this)
                val onlineCount = AdminAuthManager.getOnlineCount(this)
                val requests =
                    AdminAuthManager.getRegistrationRequests(this)

                runOnUiThread {
                    clientsCountText.text =
                        "Clients enregistrés : ${clients.size}"

                    onlineCountText.text =
                        "Clients connectés : $onlineCount"

                    pendingCountText.text =
                        "Demandes en attente : ${requests.size}"

                    displayRequests(requests)
                    displayClients(clients)

                    statusText.text = "Données actualisées avec succès."
                    refreshButton.isEnabled = true
                    createClientButton.isEnabled = true
                }
            } catch (error: Exception) {
                runOnUiThread {
                    statusText.text =
                        error.message ?: "Chargement impossible."
                    refreshButton.isEnabled = true
                    createClientButton.isEnabled = true
                }
            }
        }
    }

    // XXX-CORE CHAT — ADMIN INBOX

    private fun loadChatInbox() {
        if (!::chatInboxContainer.isInitialized) return
        chatInboxContainer.removeAllViews()
        val loading = TextView(this).apply {
            text = "Chargement de XXX-CORE Chat..."
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        }
        chatInboxContainer.addView(loading)
        executor.execute {
            try {
                val conversations = AdminAuthManager.getChatInbox(this)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    chatInboxContainer.removeAllViews()
                    if (conversations.isEmpty()) {
                        chatInboxContainer.addView(TextView(this).apply {
                            text = "Aucun message pour le moment."
                            setTextColor(Color.LTGRAY)
                            gravity = Gravity.CENTER
                            setPadding(0, dp(12), 0, dp(12))
                        })
                    } else {
                        conversations.forEach { conversation ->
                            val item = createButton(
                                "👤 ${conversation.username}\n${conversation.lastMessage.take(100)}",
                                purpleColor
                            ) { openAdminChatConversation(conversation.id, conversation.username) }
                            item.isAllCaps = false
                            chatInboxContainer.addView(item, params(0, 66))
                            chatInboxContainer.addView(space(8))
                        }
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    chatInboxContainer.removeAllViews()
                    chatInboxContainer.addView(TextView(this).apply {
                        text = error.message ?: "Boîte XXX-CORE Chat indisponible."
                        setTextColor(Color.RED)
                        gravity = Gravity.CENTER
                    })
                }
            }
        }
    }

    private fun openAdminChatConversation(conversationId: String, username: String) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val history = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val historyScroll = ScrollView(this).apply {
            addView(history)
        }
        panel.addView(historyScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(300)
        ))
        val input = EditText(this).apply {
            hint = "Écrire à $username..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(accentColor))
        }
        panel.addView(input, params(0, 52))
        val dialog = AlertDialog.Builder(this)
            .setTitle("XXX-CORE Chat · $username")
            .setView(panel)
            .setNegativeButton("FERMER", null)
            .setNeutralButton("ACTUALISER", null)
            .setPositiveButton("ENVOYER", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val message = input.text.toString().trim()
                if (message.isEmpty()) {
                    input.error = "Écris un message."
                } else {
                    executor.execute {
                        try {
                            AdminAuthManager.sendChatMessage(this, conversationId, message)
                            runOnUiThread {
                                input.text.clear()
                                loadAdminChatMessages(conversationId, history, historyScroll)
                                loadChatInbox()
                            }
                        } catch (error: Exception) {
                            runOnUiThread {
                                Toast.makeText(this, error.message ?: "Envoi impossible.", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                loadAdminChatMessages(conversationId, history, historyScroll)
            }
        }
        dialog.show()
        loadAdminChatMessages(conversationId, history, historyScroll)
    }

    private fun loadAdminChatMessages(
        conversationId: String,
        history: LinearLayout,
        historyScroll: ScrollView
    ) {
        executor.execute {
            try {
                val messages = AdminAuthManager.getChatMessages(this, conversationId)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    history.removeAllViews()
                    messages.forEach { message ->
                        val bubble = TextView(this).apply {
                            text = "${message.sender}:\n${message.body}"
                            textSize = 14f
                            setTextColor(Color.WHITE)
                            setPadding(dp(12), dp(10), dp(12), dp(10))
                            background = GradientDrawable().apply {
                                cornerRadius = dp(12).toFloat()
                                setColor(if (message.isAdmin) purpleColor else Color.rgb(38, 42, 62))
                            }
                        }
                        val lp = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = dp(8)
                        }
                        history.addView(bubble, lp)
                    }
                    historyScroll.post { historyScroll.fullScroll(View.FOCUS_DOWN) }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this, error.message ?: "Lecture des messages impossible.", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    // DEMANDES D'INSCRIPTION

    private fun displayRequests(
        requests: List<AdminRegistrationRequest>
    ) {
        requestsContainer.removeAllViews()

        if (requests.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Aucune demande d'inscription en attente."
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(Color.LTGRAY)
                setPadding(0, dp(18), 0, dp(18))
            }
            requestsContainer.addView(empty)
            return
        }

        requests.forEach { request ->
            val card = createCard()

            val username = createText(
                "Utilisateur : ${request.username}",
                16f,
                Color.WHITE,
                true
            )

            val date = createText(
                "Demande reçue : ${formatDate(request.createdAt)}",
                11f,
                Color.LTGRAY
            )

            val pending = createText(
                "EN ATTENTE D'APPROBATION",
                11f,
                Color.rgb(255, 190, 70),
                true
            )

            card.addView(username)
            card.addView(date)
            card.addView(pending)
            card.addView(space(8))

            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }

            val approveButton = createButton(
                "APPROUVER", greenColor
            ) {
                confirmApproval(request)
            }

            val rejectButton = createButton(
                "REFUSER", redColor
            ) {
                confirmRejection(request)
            }

            actions.addView(
                approveButton,
                LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                    marginEnd = dp(5)
                }
            )

            actions.addView(
                rejectButton,
                LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                    marginStart = dp(5)
                }
            )

            card.addView(actions)
            requestsContainer.addView(card, params(0, -2))
            requestsContainer.addView(space(10))
        }
    }

    private fun confirmApproval(request: AdminRegistrationRequest) {
        AlertDialog.Builder(this)
            .setTitle("Approuver l'inscription")
            .setMessage(
                "Autoriser le compte ${request.username} à accéder au VPN ?"
            )
            .setNegativeButton("ANNULER", null)
            .setPositiveButton("APPROUVER") { _, _ ->
                processRegistration(request, true)
            }
            .show()
    }

    private fun confirmRejection(request: AdminRegistrationRequest) {
        AlertDialog.Builder(this)
            .setTitle("Refuser l'inscription")
            .setMessage(
                "Refuser définitivement la demande de ${request.username} ?"
            )
            .setNegativeButton("ANNULER", null)
            .setPositiveButton("REFUSER") { _, _ ->
                processRegistration(request, false)
            }
            .show()
    }

    private fun processRegistration(
        request: AdminRegistrationRequest,
        approve: Boolean
    ) {
        setManagementEnabled(false)

        statusText.text = if (approve) {
            "Approbation en cours..."
        } else {
            "Refus en cours..."
        }

        executor.execute {
            try {
                if (approve) {
                    AdminAuthManager.approveRegistration(
                        this, request.id
                    )
                } else {
                    AdminAuthManager.rejectRegistration(
                        this, request.id
                    )
                }

                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (approve) "Inscription approuvée."
                        else "Inscription refusée.",
                        Toast.LENGTH_LONG
                    ).show()

                    loadDashboardData()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    statusText.text =
                        error.message ?: "Opération impossible."
                    setManagementEnabled(true)
                }
            }
        }
    }

    // CRÉATION D'UN CLIENT

    private fun showCreateClientDialog() {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(4))
        }

        val usernameInput = EditText(this).apply {
            hint = "Identifiant (ex. client01)"
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
        }

        val passwordInput = EditText(this).apply {
            hint = "Mot de passe (10 caractères minimum)"
            setSingleLine(true)
            inputType = 129
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
        }

        form.addView(usernameInput, params(0, 55))
        form.addView(passwordInput, params(0, 55))

        val dialog = AlertDialog.Builder(this)
            .setTitle("Créer un compte client")
            .setMessage(
                "L'identifiant doit contenir 3 à 32 caractères. Le mot de passe doit contenir au moins 10 caractères."
            )
            .setView(form)
            .setNegativeButton("ANNULER", null)
            .setPositiveButton("CRÉER", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener {
                    val username = usernameInput.text.toString()
                        .trim().lowercase(Locale.ROOT)

                    val password = passwordInput.text.toString()

                    if (!username.matches(
                            Regex("[a-z0-9_.-]{3,32}")
                        )
                    ) {
                        usernameInput.error =
                            "Identifiant invalide."
                        return@setOnClickListener
                    }

                    if (password.length !in 10..128) {
                        passwordInput.error =
                            "10 à 128 caractères requis."
                        return@setOnClickListener
                    }

                    dialog.dismiss()
                    createClient(username, password)
                }
        }

        dialog.show()
    }

    private fun createClient(
        username: String,
        password: String
    ) {
        setManagementEnabled(false)
        statusText.text = "Création du compte client..."

        executor.execute {
            try {
                val client = AdminAuthManager.createClient(
                    this,
                    username,
                    password
                )

                runOnUiThread {
                    Toast.makeText(
                        this,
                        "Compte ${client.username} créé avec succès.",
                        Toast.LENGTH_LONG
                    ).show()

                    loadDashboardData()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    statusText.text =
                        error.message ?: "Création du compte impossible."
                    setManagementEnabled(true)
                }
            }
        }
    }

    // LISTE ET ACTIONS CLIENTS

    private fun displayClients(clients: List<AdminClient>) {
        clientsContainer.removeAllViews()

        if (clients.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Aucun client enregistré."
                setTextColor(Color.LTGRAY)
                gravity = Gravity.CENTER
                textSize = 13f
                setPadding(0, dp(18), 0, dp(18))
            }
            clientsContainer.addView(empty)
            return
        }

        clients.forEach { client ->
            val card = createCard()

            val username = createText(
                client.username,
                17f,
                Color.WHITE,
                true
            )

            val accountStatus = createText(
                if (client.active) "STATUT : ACTIF"
                else "STATUT : SUSPENDU",
                12f,
                if (client.active) Color.rgb(80, 220, 150)
                else Color.rgb(255, 100, 110),
                true
            )

            val created = createText(
                "Création : ${formatDate(client.createdAt)}",
                11f,
                Color.LTGRAY
            )

            card.addView(username)
            card.addView(accountStatus)
            card.addView(created)
            card.addView(space(10))

            val statusButton = createButton(
                if (client.active) "SUSPENDRE LE COMPTE"
                else "RÉACTIVER LE COMPTE",
                if (client.active) orangeColor else greenColor
            ) {
                confirmClientStatusChange(client)
            }

            card.addView(statusButton, params(0, 48))
            card.addView(space(7))

            val deleteButton = createButton(
                "SUPPRIMER DÉFINITIVEMENT",
                redColor
            ) {
                confirmClientDeletion(client)
            }

            card.addView(deleteButton, params(0, 48))

            clientsContainer.addView(card, params(0, -2))
            clientsContainer.addView(space(12))
        }
    }

    private fun confirmClientStatusChange(client: AdminClient) {
        val activate = !client.active

        AlertDialog.Builder(this)
            .setTitle(
                if (activate) "Réactiver le compte"
                else "Suspendre le compte"
            )
            .setMessage(
                if (activate) {
                    "Voulez-vous réactiver le compte ${client.username} ?"
                } else {
                    "Suspendre ${client.username} ? Ses sessions d'accès seront révoquées."
                }
            )
            .setNegativeButton("ANNULER", null)
            .setPositiveButton(
                if (activate) "RÉACTIVER" else "SUSPENDRE"
            ) { _, _ ->
                changeClientStatus(client, activate)
            }
            .show()
    }

    private fun changeClientStatus(
        client: AdminClient,
        active: Boolean
    ) {
        setManagementEnabled(false)

        statusText.text = if (active) {
            "Réactivation du compte..."
        } else {
            "Suspension du compte..."
        }

        executor.execute {
            try {
                AdminAuthManager.setClientActive(
                    this,
                    client.id,
                    active
                )

                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (active) "Compte réactivé."
                        else "Compte suspendu.",
                        Toast.LENGTH_LONG
                    ).show()

                    loadDashboardData()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    statusText.text =
                        error.message ?: "Modification impossible."
                    setManagementEnabled(true)
                }
            }
        }
    }

    private fun confirmClientDeletion(client: AdminClient) {
        AlertDialog.Builder(this)
            .setTitle("Suppression définitive")
            .setMessage(
                "Attention : le compte ${client.username}, ses abonnements et ses configurations seront supprimés définitivement. Cette action est irréversible."
            )
            .setNegativeButton("ANNULER", null)
            .setPositiveButton("SUPPRIMER") { _, _ ->
                deleteClient(client)
            }
            .show()
    }

    private fun deleteClient(client: AdminClient) {
        setManagementEnabled(false)
        statusText.text = "Suppression du compte client..."

        executor.execute {
            try {
                AdminAuthManager.deleteClient(
                    this,
                    client.id
                )

                runOnUiThread {
                    Toast.makeText(
                        this,
                        "Compte ${client.username} supprimé.",
                        Toast.LENGTH_LONG
                    ).show()

                    loadDashboardData()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    statusText.text =
                        error.message ?: "Suppression impossible."
                    setManagementEnabled(true)
                }
            }
        }
    }

    private fun setManagementEnabled(enabled: Boolean) {
        refreshButton.isEnabled = enabled
        createClientButton.isEnabled = enabled
    }

    // DÉCONNEXION ADMINISTRATEUR

    private fun confirmLogout() {
        AlertDialog.Builder(this)
            .setTitle("Déconnexion administrateur")
            .setMessage(
                "Voulez-vous vraiment fermer votre session administrateur ?"
            )
            .setNegativeButton("ANNULER", null)
            .setPositiveButton("DÉCONNECTER") { _, _ ->
                performLogout()
            }
            .show()
    }

    private fun performLogout() {
        statusText.text = "Déconnexion en cours..."

        executor.execute {
            val revoked = try {
                AdminAuthManager.logout(applicationContext)
            } catch (_: Exception) {
                false
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread

                if (revoked) {
                    returnToLogin("Session administrateur fermée.")
                } else {
                    // The encrypted token is retained for a later retry.
                    statusText.text =
                        "Révocation serveur non confirmée. Réessaie lorsque la connexion sera rétablie."
                }
            }
        }
    }

    private fun returnToAccessSelector() {
        val intent = Intent(this, LoginActivity::class.java).apply {
            putExtra("show_access_selector", true)
        }
        startActivity(intent)
        finish()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        returnToAccessSelector()
    }

    private fun returnToLogin(message: String) {
        Toast.makeText(
            this,
            message,
            Toast.LENGTH_LONG
        ).show()

        val intent = Intent(this, LoginActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TASK
        }

        startActivity(intent)
        finish()
    }

    // COMPOSANTS GRAPHIQUES

    private fun createCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = roundedBackground(
                Color.rgb(35, 29, 65),
                12
            )
        }
    }

    private fun createText(
        value: String,
        size: Float,
        color: Int,
        bold: Boolean = false
    ): TextView {
        return TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(3), 0, dp(3))
        }
    }

    private fun statisticCard(
        value: String,
        textColor: Int
    ): TextView {
        return TextView(this).apply {
            text = value
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textColor)
            gravity = Gravity.CENTER
            background = roundedBackground(
                Color.rgb(32, 27, 65),
                14
            )
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
    }

    private fun sectionTitle(value: String): TextView {
        return TextView(this).apply {
            text = value
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accentColor)
            setPadding(0, dp(12), 0, dp(12))
        }
    }

    private fun createButton(
        label: String,
        color: Int,
        action: () -> Unit
    ): Button {
        return Button(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            background = roundedBackground(color, 14)
            setOnClickListener {
                action()
            }
        }
    }

    private fun roundedBackground(
        color: Int,
        radius: Int
    ): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }
    }

    private fun formatDate(timestamp: Long): String {
        if (timestamp <= 0L) return "Date indisponible"

        return SimpleDateFormat(
            "dd/MM/yyyy HH:mm",
            Locale.getDefault()
        ).format(Date(timestamp * 1000L))
    }

    private fun params(
        width: Int,
        height: Int
    ): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            if (width == 0) {
                LinearLayout.LayoutParams.MATCH_PARENT
            } else {
                dp(width)
            },
            if (height == -2) {
                LinearLayout.LayoutParams.WRAP_CONTENT
            } else {
                dp(height)
            }
        )
    }

    private fun space(height: Int): View {
        return View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                1,
                dp(height)
            )
        }
    }

    private fun dp(value: Int): Int {
        return (
            value * resources.displayMetrics.density
        ).toInt()
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}
