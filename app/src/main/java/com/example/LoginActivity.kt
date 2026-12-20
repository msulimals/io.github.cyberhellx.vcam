package com.example

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class LoginActivity : Activity() {

    // ====== بيانات KeyAuth ======
    // غيّر PhantomCam فقط إذا سمّيت تطبيقك في KeyAuth باسم آخر
    private val APP_NAME = "PhantomCam"
    private val OWNER_ID = "qWBdi2zrgJ"
    private val APP_VERSION = "1.0"
    // ============================

    private val API_URL = "https://keyauth.win/api/1.2/"
    private lateinit var keyInput: EditText
    private lateinit var loginBtn: Button
    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // تصميم واجهة فانتوم الداكنة
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0D0B14"))
            setPadding(70, 70, 70, 70)
        }

        val title = TextView(this).apply {
            text = "PHANTOM CAM"
            textSize = 28f
            setTextColor(Color.parseColor("#B388FF"))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 12)
        }

        val subtitle = TextView(this).apply {
            text = "Enter your license key to continue"
            textSize = 14f
            setTextColor(Color.parseColor("#9E9E9E"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 60)
        }

        val inputBg = GradientDrawable().apply {
            setColor(Color.parseColor("#1A1625"))
            cornerRadius = 24f
            setStroke(2, Color.parseColor("#4A357A"))
        }

        keyInput = EditText(this).apply {
            hint = "License Key"
            setHintTextColor(Color.parseColor("#757575"))
            setTextColor(Color.WHITE)
            background = inputBg
            setPadding(40, 35, 40, 35)
            isSingleLine = true
        }

        val btnBg = GradientDrawable().apply {
            setColor(Color.parseColor("#7C4DFF"))
            cornerRadius = 24f
        }

        val btnParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 40 }

        loginBtn = Button(this).apply {
            text = "ACTIVATE"
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            background = btnBg
            setPadding(0, 35, 0, 35)
            layoutParams = btnParams
        }

        statusText = TextView(this).apply {
            text = ""
            textSize = 14f
            setTextColor(Color.parseColor("#FF5252"))
            gravity = Gravity.CENTER
            setPadding(0, 40, 0, 0)
        }

        root.addView(title)
        root.addView(subtitle)
        root.addView(keyInput)
        root.addView(loginBtn)
        root.addView(statusText)
        setContentView(root)

        // التحقق التلقائي إذا كان المفتاح محفوظاً مسبقاً
        val prefs = getSharedPreferences("phantom_auth", MODE_PRIVATE)
        val savedKey = prefs.getString("license_key", "") ?: ""
        if (savedKey.isNotEmpty()) {
            keyInput.setText(savedKey)
            verifyKey(savedKey)
        }

        loginBtn.setOnClickListener {
            val key = keyInput.text.toString().trim()
            if (key.isEmpty()) {
                statusText.text = "الرجاء إدخال مفتاح التفعيل"
            } else {
                verifyKey(key)
            }
        }
    }

    private fun verifyKey(licenseKey: String) {
        loginBtn.isEnabled = false
        statusText.setTextColor(Color.parseColor("#B388FF"))
        statusText.text = "جاري التحقق من السيرفر..."

        val hwid = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"

        Thread {
            try {
                // 1. فتح الجلسة (init)
                val initData = "type=init" +
                        "&ver=${enc(APP_VERSION)}" +
                        "&name=${enc(APP_NAME)}" +
                        "&ownerid=${enc(OWNER_ID)}"

                val initRes = JSONObject(postRequest(initData))
                if (!initRes.optBoolean("success", false)) {
                    showError(initRes.optString("message", "فشل الاتصال بالسيرفر"))
                    return@Thread
                }

                val sessionId = initRes.getString("sessionid")

                // 2. التحقق من المفتاح وربطه بالجهاز (license)
                val licenseData = "type=license" +
                        "&key=${enc(licenseKey)}" +
                        "&hwid=${enc(hwid)}" +
                        "&sessionid=${enc(sessionId)}" +
                        "&name=${enc(APP_NAME)}" +
                        "&ownerid=${enc(OWNER_ID)}"

                val licenseRes = JSONObject(postRequest(licenseData))
                if (licenseRes.optBoolean("success", false)) {
                    getSharedPreferences("phantom_auth", MODE_PRIVATE)
                        .edit()
                        .putString("license_key", licenseKey)
                        .apply()

                    runOnUiThread {
                        startActivity(Intent(this, MainActivity::class.java))
                        finish()
                    }
                } else {
                    showError(licenseRes.optString("message", "المفتاح غير صالح أو منتهي"))
                }
            } catch (e: Exception) {
                showError("خطأ في الاتصال بالإنترنت")
            }
        }.start()
    }

    private fun postRequest(postData: String): String {
        val conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 10000
            readTimeout = 10000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        OutputStreamWriter(conn.outputStream).use { it.write(postData) }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        return stream.bufferedReader().use { it.readText() }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun showError(msg: String) {
        runOnUiThread {
            statusText.setTextColor(Color.parseColor("#FF5252"))
            statusText.text = msg
            loginBtn.isEnabled = true
        }
    }
}
