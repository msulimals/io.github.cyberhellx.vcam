package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.*

class LoginActivity : ComponentActivity() {

    // ================== بيانات KeyAuth الخاصة بك ==================
    private val APP_NAME = "Phantom Cam"
    private val OWNER_ID = "qWBdi2zrgJ"
    private val APP_VERSION = "1.0"
    // ==============================================================

    private val PREFS_NAME = "phantom_auth_prefs"
    private val KEY_USER = "saved_username"
    private val KEY_PASS = "saved_password"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        @SuppressLint("HardwareIds")
        val hwid = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: "UNKNOWN_HWID"

        setContent {
            PhantomAuthScreen(
                hwid = hwid,
                onAuthSuccess = { expiryText ->
                    val intent = Intent(this@LoginActivity, MainActivity::class.java)
                    intent.putExtra("SUB_EXPIRY", expiryText)
                    startActivity(intent)
                    finish()
                }
            )
        }
    }

    @Composable
    fun PhantomAuthScreen(hwid: String, onAuthSuccess: (String) -> Unit) {
        val prefs = remember { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
        val savedUser = remember { prefs.getString(KEY_USER, "") ?: "" }
        val savedPass = remember { prefs.getString(KEY_PASS, "") ?: "" }

        var isCheckingAutoLogin by remember { mutableStateOf(savedUser.isNotEmpty() && savedPass.isNotEmpty()) }
        var selectedTab by remember { mutableIntStateOf(0) } // 0 = Login, 1 = Register
        var username by remember { mutableStateOf(savedUser) }
        var password by remember { mutableStateOf(savedPass) }
        var licenseKey by remember { mutableStateOf("") }
        var statusMessage by remember { mutableStateOf("") }
        var isError by remember { mutableStateOf(false) }
        var isLoading by remember { mutableStateOf(false) }

        val scope = rememberCoroutineScope()

        val bgDark = Color(0xFF0E0E12)
        val cardDark = Color(0xFF1A1A24)
        val accentPurple = Color(0xFF7B5CFA)

        // التحقق التلقائي من الاشتراك المحفوظ عند فتح التطبيق
        LaunchedEffect(Unit) {
            if (isCheckingAutoLogin) {
                val result = withContext(Dispatchers.IO) {
                    performKeyAuth(
                        isRegister = false,
                        user = savedUser,
                        pass = savedPass,
                        key = "",
                        hwid = hwid
                    )
                }
                if (result.first) {
                    onAuthSuccess(result.second)
                } else {
                    prefs.edit().remove(KEY_PASS).apply()
                    password = ""
                    isCheckingAutoLogin = false
                    isError = true
                    statusMessage = result.second
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(bgDark)
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            if (isCheckingAutoLogin) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "PHANTOM CAM",
                        color = accentPurple,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                    CircularProgressIndicator(color = accentPurple)
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "جاري التحقق من صلاحية الاشتراك...",
                        color = Color.LightGray,
                        fontSize = 14.sp
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cardDark, RoundedCornerShape(20.dp))
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "PHANTOM CAM",
                        color = accentPurple,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = if (selectedTab == 0) "تسجيل الدخول إلى حسابك" else "إنشاء حساب جديد بمفتاح اشتراك",
                        color = Color.LightGray,
                        fontSize = 13.sp
                    )

                    Spacer(modifier = Modifier.height(20.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(bgDark, RoundedCornerShape(12.dp))
                            .padding(4.dp)
                    ) {
                        TabButton(
                            title = "تسجيل الدخول",
                            selected = selectedTab == 0,
                            accent = accentPurple,
                            modifier = Modifier.weight(1f)
                        ) {
                            selectedTab = 0
                            statusMessage = ""
                        }
                        TabButton(
                            title = "إنشاء حساب",
                            selected = selectedTab == 1,
                            accent = accentPurple,
                            modifier = Modifier.weight(1f)
                        ) {
                            selectedTab = 1
                            statusMessage = ""
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it.trim() },
                        label = { Text("اسم المستخدم (Username)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = accentPurple,
                            unfocusedBorderColor = Color.DarkGray,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedLabelColor = accentPurple,
                            unfocusedLabelColor = Color.Gray
                        )
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("كلمة المرور (Password)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = accentPurple,
                            unfocusedBorderColor = Color.DarkGray,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedLabelColor = accentPurple,
                            unfocusedLabelColor = Color.Gray
                        )
                    )

                    if (selectedTab == 1) {
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedTextField(
                            value = licenseKey,
                            onValueChange = { licenseKey = it.trim() },
                            label = { Text("مفتاح الاشتراك (License Key)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = accentPurple,
                                unfocusedBorderColor = Color.DarkGray,
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                focusedLabelColor = accentPurple,
                                unfocusedLabelColor = Color.Gray
                            )
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    Button(
                        onClick = {
                            if (username.isEmpty() || password.isEmpty() || (selectedTab == 1 && licenseKey.isEmpty())) {
                                isError = true
                                statusMessage = "يرجى ملء جميع الحقول المطلوبة"
                                return@Button
                            }

                            isLoading = true
                            statusMessage = ""

                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    performKeyAuth(
                                        isRegister = (selectedTab == 1),
                                        user = username,
                                        pass = password,
                                        key = licenseKey,
                                        hwid = hwid
                                    )
                                }
                                isLoading = false
                                if (result.first) {
                                    prefs.edit()
                                        .putString(KEY_USER, username)
                                        .putString(KEY_PASS, password)
                                        .apply()

                                    isError = false
                                    statusMessage = "تم التفعيل بنجاح! ينتهي في: ${result.second}"
                                    onAuthSuccess(result.second)
                                } else {
                                    isError = true
                                    statusMessage = result.second
                                }
                            }
                        },
                        enabled = !isLoading,
                        colors = ButtonDefaults.buttonColors(containerColor = accentPurple),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(
                                color = Color.White,
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text(
                                text = if (selectedTab == 0) "دخول (LOGIN)" else "تفعيل وإنشاء حساب (REGISTER)",
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    if (statusMessage.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = statusMessage,
                            color = if (isError) Color(0xFFFF5252) else Color(0xFF4CAF50),
                            fontSize = 13.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Text(
                        text = "To activate your license, contact support:",
                        color = Color.Gray,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = "@TUFS5",
                        color = accentPurple,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable {
                            runCatching {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/TUFS5"))
                                startActivity(intent)
                            }
                        }
                    )
                }
            }
        }
    }

    @Composable
    fun TabButton(title: String, selected: Boolean, accent: Color, modifier: Modifier, onClick: () -> Unit) {
        Button(
            onClick = onClick,
            colors = ButtonDefaults.buttonColors(
                containerColor = if (selected) accent else Color.Transparent
            ),
            shape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(vertical = 8.dp),
            modifier = modifier
        ) {
            Text(
                text = title,
                color = if (selected) Color.White else Color.Gray,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
            )
        }
    }

    // ================== محرك الاتصال بـ KeyAuth API v1.2 ==================
    private fun performKeyAuth(
        isRegister: Boolean,
        user: String,
        pass: String,
        key: String,
        hwid: String
    ): Pair<Boolean, String> {
        return try {
            val initParams = mapOf(
                "type" to "init",
                "ver" to APP_VERSION,
                "name" to APP_NAME,
                "ownerid" to OWNER_ID
            )
            val initJson = JSONObject(postRequest(initParams))
            if (!initJson.optBoolean("success", false)) {
                return Pair(false, "Init Error: ${initJson.optString("message", "فشل التهيئة")}")
            }
            val sessionId = initJson.getString("sessionid")

            val authParams = mutableMapOf(
                "type" to if (isRegister) "register" else "login",
                "username" to user,
                "pass" to pass,
                "hwid" to hwid,
                "sessionid" to sessionId,
                "name" to APP_NAME,
                "ownerid" to OWNER_ID
            )
            if (isRegister) {
                authParams["key"] = key
            }

            val authJson = JSONObject(postRequest(authParams))
            if (authJson.optBoolean("success", false)) {
                val info = authJson.optJSONObject("info")
                val subs = info?.optJSONArray("subscriptions")
                val expiryUnix = subs?.optJSONObject(0)?.optString("expiry")?.toLongOrNull() ?: 0L
                val expiryDate = if (expiryUnix > 0) {
                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(expiryUnix * 1000))
                } else {
                    "مفعّل"
                }
                Pair(true, expiryDate)
            } else {
                Pair(false, authJson.optString("message", "بيانات غير صحيحة"))
            }
        } catch (e: Exception) {
            Pair(false, "خطأ اتصال: ${e.message}")
        }
    }

    private fun postRequest(params: Map<String, String>): String {
        val url = URL("https://keyauth.win/api/1.2/")
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")

        val postData = params.entries.joinToString("&") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        conn.outputStream.use { it.write(postData.toByteArray()) }

        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        return stream.bufferedReader().use { it.readText() }
    }
}
