
package com.frankdev.xxxcorevpn

import android.app.Activity
import android.os.Bundle
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

class LoginActivity : Activity() {

    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var usernameInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var loginButton: Button
    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        buildLoginScreen()
        checkExistingSession()
    }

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
            if (width == 0) LinearLayout.LayoutParams.MATCH_PARENT else dp(width),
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
        return (value * resources.displayMetrics.density).toInt()
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}
