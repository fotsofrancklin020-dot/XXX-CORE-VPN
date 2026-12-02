
package com.frankdev.xxxcorevpn

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.ProgressBar
import android.animation.ObjectAnimator
import java.util.concurrent.Executors

class LoginActivity : Activity() {

    private val executor = Executors.newSingleThreadExecutor()
    private val bootHandler = Handler(Looper.getMainLooper())

    private var bootAnimator: ObjectAnimator? = null
    private var bootLoadingText: TextView? = null
    private var bootStepIndex = 0

    private lateinit var usernameInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var loginButton: Button
    private lateinit var statusText: TextView

    private val bootMessages = arrayOf(
        "INITIALISATION DU SYSTÈME...",
        "CHARGEMENT DE L'INTERFACE...",
        "CHARGEMENT DU MOTEUR VPN...",
        "MISE EN PLACE DU PATCH DE SÉCURITÉ...",
        "PRÉPARATION DU TUNNEL SÉCURISÉ...",
        "CHARGEMENT DES PROTOCOLES...",
        "CHARGEMENT DES PROFILS DE CONNEXION...",
        "VÉRIFICATION DU SERVICE CLIENT...",
        "INITIALISATION TERMINÉE — BIENVENUE CHER CLIENT"
    )

    private val bootStepRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return

            if (bootStepIndex < bootMessages.size) {
                bootLoadingText?.text = bootMessages[bootStepIndex]
                bootStepIndex++

                if (bootStepIndex < bootMessages.size) {
                    bootHandler.postDelayed(this, 2200L)
                }
            }
        }
    }

    private val bootRunnable = Runnable {
        if (!isFinishing && !isDestroyed) {
            bootHandler.removeCallbacks(bootStepRunnable)
            buildLoginScreen()
            checkExistingSession()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.rgb(5, 5, 22)
        window.navigationBarColor = Color.rgb(5, 5, 22)

        showBootScreen()

        bootStepIndex = 0
        bootHandler.post(bootStepRunnable)

        // Durée totale du boot : 20 secondes
        bootHandler.postDelayed(bootRunnable, 20000L)
    }

    // ==============================
    // ULTRA CYBER BOOT SCREEN
    // ==============================

    private fun showBootScreen() {

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(30), dp(24), dp(30))

            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.rgb(4, 5, 25),
                    Color.rgb(18, 8, 55),
                    Color.rgb(5, 8, 30)
                )
            )
        }

        val symbol = TextView(this).apply {
            text = "X"
            textSize = 82f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(0, 220, 255))
            setShadowLayer(
                dp(24).toFloat(),
                0f,
                0f,
                Color.MAGENTA
            )
        }

        val logo = TextView(this).apply {
            text = "XXX-CORE VPN"
            textSize = 29f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setShadowLayer(
                dp(14).toFloat(),
                0f,
                0f,
                Color.rgb(0, 170, 255)
            )
        }

        val subtitle = TextView(this).apply {
            text = "ULTRA CYBER SECURITY"
            textSize = 12f
            letterSpacing = 0.18f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(210, 130, 255))
        }

        val description = TextView(this).apply {
            text = "PLUS RAPIDE • PLUS SÉCURISÉ"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
        }

        val progress = ProgressBar(
            this,
            null,
            android.R.attr.progressBarStyleHorizontal
        ).apply {
            isIndeterminate = true
            indeterminateTintList =
                android.content.res.ColorStateList.valueOf(
                    Color.rgb(0, 210, 255)
                )

            layoutParams = LinearLayout.LayoutParams(
                dp(190),
                dp(5)
            ).apply {
                topMargin = dp(30)
                bottomMargin = dp(18)
            }
        }

        bootLoadingText = TextView(this).apply {
            text = bootMessages.first()
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(180, 170, 255))
        }

        val brand = TextView(this).apply {
            text = "FRANKDEV BUILD"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(255, 90, 220))
        }

        val copyright = TextView(this).apply {
            text = "© 2026 FRANKDEV. ALL RIGHTS RESERVED."
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(150, 140, 190))
        }

        root.addView(symbol, params(0, 110))
        root.addView(logo, params(0, 55))
        root.addView(subtitle, params(0, 35))
        root.addView(space(18))
        root.addView(description, params(0, 30))
        root.addView(progress)
        root.addView(bootLoadingText, params(0, 30))
        root.addView(space(45))
        root.addView(brand, params(0, 35))
        root.addView(copyright, params(0, 25))

        setContentView(root)

        bootAnimator = ObjectAnimator.ofFloat(
            symbol,
            View.ALPHA,
            0.55f,
            1f
        ).apply {
            duration = 850L
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.REVERSE
            interpolator = LinearInterpolator()
            start()
        }
    }

    // ==============================
    // LOGIN SCREEN
    // ==============================

    private fun buildLoginScreen() {

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(30), dp(28), dp(30))
            setBackgroundColor(Color.rgb(12, 10, 35))
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.rgb(12, 10, 35))
        }

        scroll.addView(root)

        val logo = TextView(this).apply {
            text = "XXX-CORE VPN"
            textSize = 30f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        val brand = TextView(this).apply {
            text = "FRANKDEV BUILD"
            textSize = 13f
            setTextColor(Color.rgb(170, 140, 255))
            gravity = Gravity.CENTER
        }

        val title = TextView(this).apply {
            text = "CLIENT LOGIN"
            textSize = 21f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        usernameInput = createInput(
            "Nom d'utilisateur",
            InputType.TYPE_CLASS_TEXT
        )

        passwordInput = createInput(
            "Mot de passe",
            InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
        )

        loginButton = Button(this).apply {
            text = "SE CONNECTER"
            textSize = 15f
            setTextColor(Color.WHITE)
            background = roundedBackground(
                Color.rgb(105, 55, 210),
                14
            )
            setOnClickListener { performLogin() }
        }

        statusText = TextView(this).apply {
            text = "Connectez-vous à votre compte client."
            textSize = 13f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }

        val copyright = TextView(this).apply {
            text = "© 2026 FRANKDEV. ALL RIGHTS RESERVED."
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(150, 140, 190))
        }

        root.addView(logo, params(0, 55))
        root.addView(brand, params(0, 35))
        root.addView(space(35))
        root.addView(title, params(0, 45))
        root.addView(space(20))
        root.addView(usernameInput, params(0, 55))
        root.addView(space(14))
        root.addView(passwordInput, params(0, 55))
        root.addView(space(22))
        root.addView(loginButton, params(0, 55))
        root.addView(space(18))
        root.addView(statusText, params(0, 60))
        root.addView(space(12))
        root.addView(copyright, params(0, 30))

        setContentView(scroll)
    }

    private fun createInput(
        hintText: String,
        type: Int
    ): EditText {
        return EditText(this).apply {
            hint = hintText
            textSize = 15f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
            inputType = type
            setSingleLine(true)
            setPadding(dp(16), 0, dp(16), 0)
            background = roundedBackground(
                Color.rgb(35, 30, 65),
                12
            )
        }
    }

    // ==============================
    // CLIENT AUTHENTICATION
    // ==============================

    private fun performLogin() {

        val username = usernameInput.text.toString().trim()
        val password = passwordInput.text.toString()

        if (username.isEmpty() || password.isEmpty()) {
            statusText.text = "Remplissez les deux champs."
            return
        }

        loginButton.isEnabled = false
        statusText.text = "Connexion en cours..."

        executor.execute {
            try {
                ClientAuthManager.login(
                    applicationContext,
                    username,
                    password
                )

                runOnUiThread {
                    openMainActivity()
                }

            } catch (error: Exception) {

                runOnUiThread {
                    statusText.text =
                        error.message ?: "Échec de connexion."
                    loginButton.isEnabled = true
                }
            }
        }
    }

    private fun checkExistingSession() {

        if (!ClientAuthManager.hasStoredToken(this)) return

        loginButton.isEnabled = false
        statusText.text = "Vérification de votre session..."

        executor.execute {
            try {
                val account = ClientAuthManager.verifySession(
                    applicationContext
                )

                runOnUiThread {
                    if (account != null) {
                        openMainActivity()
                    } else {
                        statusText.text =
                            "Veuillez vous connecter."
                        loginButton.isEnabled = true
                    }
                }

            } catch (error: Exception) {

                runOnUiThread {
                    statusText.text =
                        error.message ?: "Vérification impossible."
                    loginButton.isEnabled = true
                }
            }
        }
    }

    private fun openMainActivity() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    // ==============================
    // UI HELPERS
    // ==============================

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
            if (width == 0)
                LinearLayout.LayoutParams.MATCH_PARENT
            else dp(width),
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
        bootHandler.removeCallbacks(bootRunnable)
        bootHandler.removeCallbacks(bootStepRunnable)
        bootLoadingText = null
        bootAnimator?.cancel()
        executor.shutdownNow()
        super.onDestroy()
    }
}
