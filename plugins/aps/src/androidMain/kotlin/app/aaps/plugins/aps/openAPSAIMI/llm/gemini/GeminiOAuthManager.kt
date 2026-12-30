package app.aaps.plugins.aps.openAPSAIMI.llm.gemini

import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.LongNonKey
import app.aaps.core.keys.StringNonKey
import android.content.Context
import android.net.Uri
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.*
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.AppScope
import app.aaps.core.keys.StringKey

@SingleIn(AppScope::class)
class GeminiOAuthManager @Inject constructor(
    private val aapsLogger: AAPSLogger,
    private val preferences: Preferences,
    private val context: Context
) {
    
    companion object {
        private const val DEFAULT_CLIENT_ID = "705061051276-3ied5cqa3kqhb0hpr7p0rggoffhq46ef.apps.googleusercontent.com"
        private const val REDIRECT_PORT = 8081 // Different port than Drive
        private const val REDIRECT_URI = "http://localhost:$REDIRECT_PORT/oauth/callback"
        // Using the specifically enabled .peruserquota scope as seen in the user's screenshot.
        // The base generative-language scope was rejected as invalid for this project type.
        private const val SCOPE = "https://www.googleapis.com/auth/generative-language.peruserquota https://www.googleapis.com/auth/cloud-platform email openid"
        private const val AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val TOKEN_URL = "https://oauth2.googleapis.com/token"
        
    }

    private fun getClientId(): String {
        val custom = (preferences.getIfExists(StringKey.AimiGeminiOAuthClientId) ?: "")
        return if (custom.isNotBlank()) custom else DEFAULT_CLIENT_ID
    }

    private fun getClientSecret(): String? {
        val custom = (preferences.getIfExists(StringKey.AimiGeminiOAuthClientSecret) ?: "")
        return if (custom.isNotBlank()) custom else null
    }
    
    private val client = OkHttpClient()
    private var localServer: ServerSocket? = null
    private var authCodeReceived: String? = null
    private var serverJob: Job? = null
    
    fun hasValidRefreshToken(): Boolean {
        return preferences.get(StringNonKey.AimiGeminiRefresh).isNotBlank()
    }
    
    fun isOAuthEnabled(): Boolean {
        return preferences.get(BooleanNonKey.AimiGeminiEnabled)
    }

    fun setOAuthEnabled(enabled: Boolean) {
        preferences.put(BooleanNonKey.AimiGeminiEnabled, enabled)
    }

    suspend fun startPKCEAuth(): String {
        return withContext(Dispatchers.IO) {
            try {
                startLocalServer()
                val codeVerifier = generateCodeVerifier()
                val codeChallenge = generateCodeChallenge(codeVerifier)
                preferences.put(StringNonKey.AimiGeminiVerifier, codeVerifier)
                val authUrl = buildAuthUrl(codeChallenge)
                authUrl
            } catch (e: Exception) {
                aapsLogger.error(LTag.CORE, "GeminiAuth: Error starting PKCE", e)
                throw e
            }
        }
    }
    
    suspend fun exchangeCodeForTokens(authCode: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val codeVerifier = preferences.get(StringNonKey.AimiGeminiVerifier)
                val requestBody = FormBody.Builder()
                    .add("client_id", getClientId())
                    .also { builder ->
                         getClientSecret()?.let { builder.add("client_secret", it) }
                    }
                    .add("code", authCode)
                    .add("code_verifier", codeVerifier)
                    .add("grant_type", "authorization_code")
                    .add("redirect_uri", REDIRECT_URI)
                    .build()
                
                val request = Request.Builder().url(TOKEN_URL).post(requestBody).build()
                val response = client.newCall(request).execute()
                val responseBody = response.body?.string() ?: ""
                
                if (response.isSuccessful) {
                    val json = JSONObject(responseBody)
                    preferences.put(StringNonKey.AimiGeminiRefresh, json.optString("refresh_token"))
                    preferences.put(StringNonKey.AimiGeminiAccess, json.optString("access_token"))
                    preferences.put(LongNonKey.AimiGeminiExpiry, System.currentTimeMillis() + json.optLong("expires_in", 3600) * 1000)
                    preferences.remove(StringNonKey.AimiGeminiVerifier)
                    setOAuthEnabled(true)
                    return@withContext true
                }
                false
            } catch (e: Exception) {
                aapsLogger.error(LTag.CORE, "GeminiAuth: Token exchange failed", e)
                false
            }
        }
    }
    
    suspend fun getValidAccessToken(): String? = withContext(Dispatchers.IO) {
        try {
            val cachedToken = preferences.get(StringNonKey.AimiGeminiAccess)
            val expiry = preferences.get(LongNonKey.AimiGeminiExpiry)

            if (cachedToken.isNotEmpty() && System.currentTimeMillis() < expiry - 300_000) {
                return@withContext cachedToken
            }

            val refreshToken = preferences.get(StringNonKey.AimiGeminiRefresh)
            if (refreshToken.isEmpty()) return@withContext null

            val requestBody = FormBody.Builder()
                .add("client_id", getClientId())
                .also { builder ->
                     getClientSecret()?.let { builder.add("client_secret", it) }
                }
                .add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken)
                .build()

            val request = Request.Builder().url(TOKEN_URL).post(requestBody).build()
            val response = client.newCall(request).execute()
            val responseBody = response.body?.string() ?: ""

            if (response.isSuccessful) {
                val json = JSONObject(responseBody)
                val newAccessToken = json.optString("access_token")
                preferences.put(StringNonKey.AimiGeminiAccess, newAccessToken)
                preferences.put(LongNonKey.AimiGeminiExpiry, System.currentTimeMillis() + json.optLong("expires_in", 3600) * 1000)
                return@withContext newAccessToken
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    fun getProjectId(): String? {
        val custom = (preferences.getIfExists(StringKey.AimiGeminiOAuthProjectId) ?: "")
        if (custom.isNotEmpty()) return custom
        return null
    }
    
    fun logout() {
        preferences.remove(StringNonKey.AimiGeminiRefresh)
        preferences.remove(StringNonKey.AimiGeminiAccess)
        preferences.remove(LongNonKey.AimiGeminiExpiry)
        setOAuthEnabled(false)
    }

    private fun generateCodeVerifier(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
    
    private fun generateCodeChallenge(codeVerifier: String): String {
        val bytes = codeVerifier.toByteArray(Charsets.US_ASCII)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }
    
    private fun buildAuthUrl(codeChallenge: String): String {
        val state = UUID.randomUUID().toString()
        preferences.put(StringNonKey.AimiGeminiState, state)
        return Uri.parse(AUTH_URL).buildUpon()
            .appendQueryParameter("client_id", getClientId())
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", SCOPE)
            .appendQueryParameter("code_challenge", codeChallenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("state", state)
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "consent")
            .build().toString()
    }
    
    private fun startLocalServer() {
        stopLocalServer()
        localServer = ServerSocket(REDIRECT_PORT)
        serverJob = CoroutineScope(Dispatchers.IO).launch {
            val server = localServer ?: return@launch
            while (isActive && !server.isClosed) {
                try {
                    val socket = server.accept()
                    launch { handleHttpRequest(socket) }
                } catch (_: Exception) {}
            }
        }
    }
    
    private fun stopLocalServer() {
        serverJob?.cancel()
        localServer?.close()
        localServer = null
    }
    
    private suspend fun handleHttpRequest(socket: Socket) {
        socket.use {
            val input = it.getInputStream().bufferedReader()
            val output = it.getOutputStream()
            val requestLine = input.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size >= 2 && parts[1].startsWith("/oauth/callback")) {
                val fullUrl = "http://localhost" + parts[1]
                val uri = Uri.parse(fullUrl)
                val code = uri.getQueryParameter("code")
                val state = uri.getQueryParameter("state")
                
                val savedState = preferences.get(StringNonKey.AimiGeminiState)
                aapsLogger.debug(LTag.CORE, "GeminiAuth: Received state: $state, Expected: $savedState")
                
                if (code != null && state == savedState) {
                    authCodeReceived = code
                    sendHttpResponse(output, "Auth successful! return to AAPS.")
                } else {
                    aapsLogger.error(LTag.CORE, "GeminiAuth: State mismatch or missing code. code=$code, state=$state, saved=$savedState")
                    sendHttpResponse(output, "Auth failed.")
                }
            }
        }
    }
    
    private fun sendHttpResponse(output: OutputStream, message: String) {
        val response = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n<html><body>$message</body></html>"
        output.write(response.toByteArray())
    }

    suspend fun waitForAuthCode(timeoutMs: Long = 60000): String? {
        val start = System.currentTimeMillis()
        while (authCodeReceived == null && System.currentTimeMillis() - start < timeoutMs) {
            delay(500)
        }
        return authCodeReceived.also { authCodeReceived = null; stopLocalServer() }
    }
}
