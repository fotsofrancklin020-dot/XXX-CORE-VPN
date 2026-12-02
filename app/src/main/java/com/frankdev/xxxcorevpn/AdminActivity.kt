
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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class AdminActivity : Activity() {

    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var contentLayout: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var clientsCountText: TextView
    private lateinit var onlineCountText: TextView
    private lateinit var refreshButton: Button

    private val backgroundColor = Color.rgb(12, 10, 35)
    private val accentColor = Color.rgb(0, 210, 255)
    private val purpleColor = Color.rgb(115, 65, 220)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        buildDashboard()
        verifyAdminSession()
    }

    // ==============================
    // ADMIN DASHBOARD
    // ==============================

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

        // STATISTICS

        val statisticsTitle = sectionTitle("STATISTIQUES")

        contentLayout.addView(statisticsTitle)

        clientsCountText = TextView(this).apply {
            text = "Clients enregistrés : --"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = roundedBackground(
                Color.rgb(32, 27, 65),
                14
            )
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        contentLayout.addView(clientsCountText, params(0, 65))
        contentLayout.addView(space(12))

        onlineCountText = TextView(this).apply {
            text = "Clients connectés : --"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accentColor)
            gravity = Gravity.CENTER
            background = roundedBackground(
                Color.rgb(20, 38, 65),
                14
            )
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        contentLayout.addView(onlineCountText, params(0, 65))
        contentLayout.addView(space(22))

        // ADMIN ACTIONS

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
            startActivity(
                Intent(this, MainActivity::class.java)
            )
        }

        contentLayout.addView(vpnButton, params(0, 54))
        contentLayout.addView(space(22))

        // CLIENT LIST

        contentLayout.addView(sectionTitle("LISTE DES CLIENTS"))

        val clientsInfo = TextView(this).apply {
            text = "Les comptes clients enregistrés sur le serveur apparaîtront ici."
            textSize = 12f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }

        contentLayout.addView(clientsInfo, params(0, 48))

        val logoutButton = createButton(
            "DÉCONNEXION ADMINISTRATEUR",
            Color.rgb(170, 45, 75)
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

    // ==============================
    // SESSION VERIFICATION
    // ==============================

    private fun verifyAdminSession() {

        statusText.text = "Vérification de la session administrateur..."

        executor.execute {
            try {
                val valid = AdminAuthManager.verifySession(this)

                runOnUiThread {
                    if (valid) {
                        statusText.text =
                            "SESSION ADMINISTRATEUR ACTIVE"

                        loadDashboardData()
                    } else {
                        returnToLogin(
                            "Session administrateur absente."
                        )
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

    // ==============================
    // LOAD DASHBOARD DATA
    // ==============================

    private fun loadDashboardData() {

        refreshButton.isEnabled = false
        statusText.text = "Chargement des données..."

        executor.execute {
            try {
                val clients = AdminAuthManager.getClients(this)
                val onlineCount = AdminAuthManager.getOnlineCount(this)

                runOnUiThread {
                    clientsCountText.text =
                        "Clients enregistrés : ${clients.size}"

                    onlineCountText.text =
                        "Clients connectés : $onlineCount"

                    displayClients(clients)

                    statusText.text =
                        "Données actualisées avec succès."

                    refreshButton.isEnabled = true
                }

            } catch (error: Exception) {
                runOnUiThread {
                    statusText.text =
                        error.message ?: "Chargement impossible."

                    refreshButton.isEnabled = true
                }
            }
        }
    }

    // ==============================
    // DISPLAY CLIENTS
    // ==============================

    private fun displayClients(clients: List<AdminClient>) {

        val oldTitle = contentLayout.findViewWithTag<View>(
            "client_list_title"
        )

        val oldContainer = contentLayout.findViewWithTag<View>(
            "client_list_container"
        )

        if (oldTitle != null) {
            contentLayout.removeView(oldTitle)
        }

        if (oldContainer != null) {
            contentLayout.removeView(oldContainer)
        }

        val title = sectionTitle("COMPTES ENREGISTRÉS").apply {
            tag = "client_list_title"
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "client_list_container"
        }

        if (clients.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Aucun client enregistré."
                setTextColor(Color.LTGRAY)
                gravity = Gravity.CENTER
                textSize = 13f
            }

            container.addView(empty, params(0, 55))
        } else {
            clients.forEach { client ->

                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    background = roundedBackground(
                        Color.rgb(32, 27, 65),
                        12
                    )
                }

                val username = TextView(this).apply {
                    text = client.username
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                }

                val accountStatus = TextView(this).apply {
                    text = if (client.active) {
                        "STATUT : ACTIF"
                    } else {
                        "STATUT : SUSPENDU"
                    }

                    textSize = 12f
                    setTextColor(
                        if (client.active) {
                            Color.rgb(80, 220, 150)
                        } else {
                            Color.rgb(255, 100, 110)
                        }
                    )
                }

                val date = SimpleDateFormat(
                    "dd/MM/yyyy HH:mm",
                    Locale.getDefault()
                ).format(Date(client.createdAt * 1000L))

                val created = TextView(this).apply {
                    text = "Création : $date"
                    textSize = 11f
                    setTextColor(Color.LTGRAY)
                }

                card.addView(username)
                card.addView(accountStatus)
                card.addView(created)

                container.addView(card, params(0, 88))
                container.addView(space(8))
            }
        }

        val index = contentLayout.indexOfChild(refreshButton) + 2

        contentLayout.addView(
            title,
            index.coerceAtMost(contentLayout.childCount)
        )

        contentLayout.addView(
            container,
            (index + 1).coerceAtMost(contentLayout.childCount)
        )
    }

    // ==============================
    // LOGOUT
    // ==============================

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
            try {
                AdminAuthManager.logout(this)

                runOnUiThread {
                    returnToLogin(
                        "Session administrateur fermée."
                    )
                }

            } catch (error: Exception) {
                runOnUiThread {
                    statusText.text =
                        error.message ?: "Déconnexion impossible."
                }
            }
        }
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

    // ==============================
    // UI HELPERS
    // ==============================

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
            textSize = 13f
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
            dp(height)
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
