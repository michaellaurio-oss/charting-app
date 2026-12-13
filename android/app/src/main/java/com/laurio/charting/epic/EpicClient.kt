package com.laurio.charting.epic

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.laurio.charting.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * SMART on FHIR standalone launch against Epic's public FHIR sandbox (fhir.epic.com), as a clinician-facing
 * public client with PKCE (no client secret on the phone).
 *
 *  1. discover()   reads .well-known/smart-configuration to learn the authorize and token endpoints
 *  2. loginUrl()   builds the authorize URL (client ID, redirect URI, scopes, aud, state, PKCE challenge);
 *                  the phone's browser opens it and the clinician signs in on Epic's page, never in this app
 *  3. finish()     Epic redirects to http://localhost:8765/index.html?code=... (RFC 8252 loopback redirect: the
 *                  app listens on the phone's own loopback address while the browser is open). The small page it
 *                  serves sends the browser back into the app (com.laurio.charting://epic-callback, app-internal
 *                  only), and the code plus the PKCE verifier are exchanged for a short-lived access token
 *  4. get()        FHIR reads with the token as a Bearer credential
 *
 * The token is kept in memory only, never stored or shown. Sandbox test data only.
 */
class EpicClient(private val context: Context) {

    /** [network]: the phone could not reach Epic at all (no answer), as opposed to Epic answering with an error. */
    class EpicException(message: String, val details: String? = null, val network: Boolean = false) : Exception(message)

    /** One line of the "how this worked" log shown on the import screen. */
    data class Step(val title: String, val detail: String, val ok: Boolean = true)

    data class Session(
        val accessToken: String,
        val expiresAt: Long,
        val scope: String?,
        val fhirUser: String?,
        val patientInContext: String?,
    )

    val clientId: String get() = BuildConfig.EPIC_CLIENT_ID
    val fhirBase: String get() = BuildConfig.EPIC_FHIR_BASE.trimEnd('/')
    val configured: Boolean get() = clientId.isNotBlank()

    @Volatile var session: Session? = null
        private set
    // Written by the loopback thread and read by the screen.
    val steps: MutableList<Step> = CopyOnWriteArrayList()
    /**
     * Where the sign-in stands. Owned here (the app-wide client), not by the screen: Android can rebuild the import
     * screen while Epic's window is open, and the token exchange must not die with the old screen.
     */
    sealed interface AuthState {
        data object Idle : AuthState
        data object Waiting : AuthState
        data object Exchanging : AuthState
        data object SignedIn : AuthState
        data class Failed(val message: String, val details: String?) : AuthState
    }
    val auth = MutableStateFlow<AuthState>(AuthState.Idle)
    /** True from opening Epic's page until the reply is handled, so the screen can show it is waiting. */
    @Volatile var awaiting = false
        private set
    @Volatile private var lastCode: String? = null
    @Volatile private var exchanging = false
    private var authorizeEndpoint: String? = null
    private var tokenEndpoint: String? = null

    private val prefs get() = context.getSharedPreferences("epic_oauth", Context.MODE_PRIVATE)

    fun signedIn(): Boolean = session?.let { System.currentTimeMillis() < it.expiresAt } == true

    fun signOut() {
        stopLoopback()
        awaiting = false
        auth.value = AuthState.Idle
        session = null
        steps.clear()
    }

    // ---------- 1. Discovery ----------

    /** Blocking. */
    fun discover() {
        val url = "$fhirBase/.well-known/smart-configuration"
        val json = JSONObject(http("GET", url, accept = "application/json"))
        authorizeEndpoint = json.optString("authorization_endpoint").ifBlank { null }
        tokenEndpoint = json.optString("token_endpoint").ifBlank { null }
        if (authorizeEndpoint == null || tokenEndpoint == null) {
            throw EpicException("Epic's SMART configuration did not list its sign-in endpoints.", json.toString(2))
        }
        prefs.edit().putString("authorize", authorizeEndpoint).putString("token", tokenEndpoint).apply()
        val pkce = json.optJSONArray("code_challenge_methods_supported")?.toList()?.joinToString() ?: "not listed"
        steps.clear()
        steps += Step("Discovered the server's endpoints", "Read .well-known/smart-configuration\n$authorizeEndpoint\nPKCE methods: $pkce")
    }

    // ---------- 2. Authorization request ----------

    /** Blocking (runs discovery if needed). Returns the URL to open in the browser. */
    fun loginUrl(): String {
        if (!configured) throw EpicException("No Epic client ID. Add epic.clientId=... to android\\local.properties and run install.bat again.")
        if (authorizeEndpoint == null) discover()
        val verifier = randomString(64)
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
        )
        val state = randomString(24)
        // Kept on disk: Android may close the app while the browser is open.
        prefs.edit().putString("verifier", verifier).putString("state", state).apply()
        startLoopback()
        awaiting = true
        auth.value = AuthState.Waiting
        val params = linkedMapOf(
            "response_type" to "code",
            "client_id" to clientId,
            "redirect_uri" to REDIRECT_URI,
            "scope" to SCOPE,
            "aud" to fhirBase,
            "state" to state,
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
        )
        steps += Step("Asked Epic for authorization", "Opened Epic's sign-in page with the client ID, redirect URI ($REDIRECT_URI, answered by this app on the phone), scopes \"$SCOPE\", aud and a PKCE challenge.")
        return authorizeEndpoint + "?" + params.entries.joinToString("&") { "${it.key}=${enc(it.value)}" }
    }

    // ---------- 3. Token exchange ----------

    /**
     * Epic's reply arrived (loopback listener or the "Return to the app" link). Finishes the sign-in on a background
     * thread and reports through [auth]. The same code arriving twice is used once.
     */
    fun receive(redirect: Uri) {
        val code = redirect.getQueryParameter("code")
        if (code != null && code == lastCode) return   // already used successfully
        if (exchanging) return                         // the other path is already on it
        exchanging = true
        auth.value = AuthState.Exchanging
        thread(name = "epic-token") {
            try {
                // While Epic's window is in front this app is in the background, and Samsung phones can block a
                // background app's network ("Unable to resolve host"). The code is good for a few minutes and is not
                // used up by a failed attempt, so retry network failures for about a minute.
                var attempt = 0
                while (true) {
                    try {
                        finish(redirect)
                        auth.value = if (signedIn()) AuthState.SignedIn else AuthState.Failed("The sign-in did not complete. Try again.", null)
                        break
                    } catch (e: EpicException) {
                        if (e.network && attempt < 20) {
                            if (attempt == 0) steps += Step("Waiting for the network", "The phone blocked this app's connection while it was in the background. Retrying every 3 seconds; switch back to the app if it takes long.", ok = false)
                            attempt++
                            Thread.sleep(3000)
                            continue
                        }
                        auth.value = AuthState.Failed(e.message ?: "Sign-in failed", e.details)
                        break
                    }
                }
            } catch (e: Exception) {
                auth.value = AuthState.Failed("Sign-in failed (${e.javaClass.simpleName})", e.message)
            } finally {
                exchanging = false
            }
        }
    }

    /** Blocking. Called with the redirect Epic sent back to the app. */
    fun finish(redirect: Uri) {
        // The same reply can arrive twice (loopback listener and the "Return to the app" link): use it once.
        val replyCode = redirect.getQueryParameter("code")
        if (replyCode != null && replyCode == lastCode) return
        awaiting = false
        stopLoopback()
        redirect.getQueryParameter("error")?.let { err ->
            val desc = redirect.getQueryParameter("error_description") ?: ""
            steps += Step("Epic declined the sign-in", "$err $desc", ok = false)
            throw EpicException("Epic declined the sign-in: $err", desc)
        }
        val code = redirect.getQueryParameter("code") ?: throw EpicException("Epic's reply had no authorization code.")
        val expected = prefs.getString("state", null)
        if (expected == null || expected != redirect.getQueryParameter("state")) {
            steps += Step("Rejected a sign-in reply", "The state value did not match the request (possible forged redirect).", ok = false)
            throw EpicException("The sign-in reply did not match this app's request, so it was ignored. Try again.")
        }
        val verifier = prefs.getString("verifier", null) ?: throw EpicException("The sign-in request expired. Try again.")
        val tokenUrl = tokenEndpoint ?: prefs.getString("token", null) ?: run { discover(); tokenEndpoint!! }
        if (steps.isEmpty()) steps += Step("Asked Epic for authorization", "Signed in on Epic's page (the app restarted while the browser was open).")
        if (steps.none { it.title == "Clinician signed in on Epic's page" }) steps += Step("Clinician signed in on Epic's page", "Epic checked the sign-in against its own rules and redirected back with a one-time code. This app never saw the password.")

        val body = mapOf(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to REDIRECT_URI,
            "client_id" to clientId,
            "code_verifier" to verifier,
        ).entries.joinToString("&") { "${it.key}=${enc(it.value)}" }
        val json = JSONObject(http("POST", tokenUrl, body = body, contentType = "application/x-www-form-urlencoded", accept = "application/json"))
        prefs.edit().remove("verifier").remove("state").apply()
        lastCode = replyCode

        val token = json.optString("access_token").ifBlank { throw EpicException("Epic returned no access token.", json.toString(2)) }
        val expiresIn = json.optLong("expires_in", 3600)
        val fhirUser = json.optString("id_token").ifBlank { null }?.let { idTokenClaim(it, "fhirUser") }
        session = Session(
            accessToken = token,
            expiresAt = System.currentTimeMillis() + expiresIn * 1000,
            scope = json.optString("scope").ifBlank { null },
            fhirUser = fhirUser,
            patientInContext = json.optString("patient").ifBlank { null },
        )
        steps += Step(
            "Exchanged the code for an access token",
            "Sent the code plus the PKCE verifier to the token endpoint. Token received (kept in memory, never shown), valid about ${expiresIn / 60} minutes." +
                (session?.scope?.let { "\nGranted scope: $it" } ?: "") +
                (fhirUser?.let { "\nSigned-in user: $it" } ?: ""),
        )
    }

    // ---------- 4. FHIR reads ----------

    data class Call(val path: String, val result: String, val ms: Long, val ok: Boolean)
    val calls: MutableList<Call> = CopyOnWriteArrayList()

    /** Blocking GET of a FHIR path relative to the base, e.g. "Condition?patient=123". */
    fun get(path: String): JSONObject {
        val s = session ?: throw EpicException("Not signed in to Epic.")
        if (System.currentTimeMillis() >= s.expiresAt) throw EpicException("The Epic sign-in expired. Sign in again.")
        val t0 = System.currentTimeMillis()
        return try {
            val json = JSONObject(http("GET", "$fhirBase/$path", accept = "application/fhir+json", bearer = s.accessToken))
            val result = if (json.optString("resourceType") == "Bundle") {
                val n = json.optJSONArray("entry")?.let { arr -> (0 until arr.length()).count { arr.getJSONObject(it).optJSONObject("resource")?.optString("resourceType") != "OperationOutcome" } } ?: 0
                "$n resources"
            } else json.optString("resourceType")
            calls += Call(path, result, System.currentTimeMillis() - t0, ok = true)
            json
        } catch (e: EpicException) {
            calls += Call(path, e.message ?: "error", System.currentTimeMillis() - t0, ok = false)
            throw e
        }
    }

    /** Epic's explanations (OperationOutcome) from the last search, e.g. why nothing was found. */
    @Volatile var lastNotes: List<String> = emptyList()
        private set

    /** Resources of a search Bundle, following "next" links up to [maxPages]; OperationOutcome entries kept as [lastNotes]. */
    fun search(path: String, maxPages: Int = 3): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        val notes = ArrayList<String>()
        var next: String? = path
        var pages = 0
        while (next != null && pages < maxPages) {
            val bundle = get(next)
            bundle.optJSONArray("entry")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val r = arr.getJSONObject(i).optJSONObject("resource") ?: continue
                    if (r.optString("resourceType") != "OperationOutcome") out += r
                    else r.optJSONArray("issue")?.let { iss ->
                        for (k in 0 until iss.length()) iss.optJSONObject(k)?.let { i ->
                            (i.optJSONObject("details")?.optString("text")?.ifBlank { null } ?: i.optString("diagnostics").ifBlank { null })
                                ?.let { notes += it }
                        }
                    }
                }
            }
            next = bundle.optJSONArray("link")?.toList()?.map { it as JSONObject }
                ?.firstOrNull { it.optString("relation") == "next" }?.optString("url")
                ?.removePrefix("$fhirBase/")?.takeIf { it.isNotBlank() && !it.startsWith("http") }
            pages++
        }
        lastNotes = notes.distinct()
        return out
    }

    // ---------- Loopback redirect receiver ----------

    @Volatile private var listeners: List<ServerSocket> = emptyList()

    /** Listens on the phone's loopback address only (never the network) until the redirect arrives or 10 minutes pass. */
    private fun startLoopback() {
        stopLoopback()
        val sockets = listOf("127.0.0.1", "::1").mapNotNull { host ->
            runCatching { ServerSocket(LOOPBACK_PORT, 4, InetAddress.getByName(host)) }.getOrNull()
        }
        if (sockets.isEmpty()) {
            throw EpicException("Could not listen for Epic's reply on the phone (port $LOOPBACK_PORT is busy). Close other apps and try again.")
        }
        listeners = sockets
        sockets.forEach { s ->
            s.soTimeout = 10 * 60 * 1000
            thread(isDaemon = true, name = "epic-loopback") {
                try {
                    while (!s.isClosed) s.accept().use { handle(it) }
                } catch (_: Exception) {
                    // closed, or timed out after 10 minutes
                }
            }
        }
    }

    private fun stopLoopback() {
        listeners.forEach { runCatching { it.close() } }
        listeners = emptyList()
    }

    /** Answers the browser's GET /index.html?code=...&state=... with a page that returns to the app. */
    private fun handle(c: Socket) {
        c.soTimeout = 5000
        val line = c.getInputStream().bufferedReader().readLine() ?: return
        val target = line.split(' ').getOrNull(1) ?: return
        val uri = Uri.parse("http://localhost$target")
        val out = c.getOutputStream()
        if (uri.path != "/index.html") {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            return
        }
        val appLink = "$APP_RETURN?" + (uri.encodedQuery ?: "")
        // Hand the reply to the app right away; the page below only brings the user back to it.
        steps += Step("Epic's reply reached the app", "The browser delivered Epic's answer to $REDIRECT_URI, answered by this app on the phone.")
        receive(Uri.parse(appLink))
        val href = appLink.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
        val ok = uri.getQueryParameter("code") != null
        val html = """<!DOCTYPE html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <meta http-equiv="refresh" content="0;url=$href"><title>Home Visit Charting</title>
            <style>body{font-family:sans-serif;padding:32px;color:#1d2939}a{display:inline-block;margin-top:18px;
            background:#1F4E79;color:#fff;padding:14px 22px;border-radius:8px;text-decoration:none;font-size:18px}</style>
            </head><body><h2>${if (ok) "Signed in to Epic" else "Epic did not sign you in"}</h2>
            <p>Returning to Home Visit Charting. If nothing happens, tap the button.</p>
            <a href="$href">Return to the app</a></body></html>""".trimIndent()
        val bytes = html.toByteArray(Charsets.UTF_8)
        out.write(
            ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\n" +
                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(),
        )
        out.write(bytes)
        out.flush()
    }

    // ---------- helpers ----------

    private fun http(
        method: String,
        url: String,
        body: String? = null,
        contentType: String? = null,
        accept: String,
        bearer: String? = null,
    ): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Accept", accept)
            bearer?.let { setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", contentType ?: "application/json")
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw EpicException("Epic answered HTTP $code" + operationOutcome(text)?.let { ": $it" }.orEmpty(), text.take(4000))
            }
            return text
        } catch (e: EpicException) {
            throw e
        } catch (e: Exception) {
            throw EpicException("Could not reach Epic's sandbox (${e.javaClass.simpleName}). Check the phone's connection.", e.message, network = true)
        } finally {
            conn.disconnect()
        }
    }

    private fun operationOutcome(text: String): String? = runCatching {
        val j = JSONObject(text)
        j.optString("error_description").ifBlank { null }
            ?: j.optString("error").ifBlank { null }
            ?: j.optJSONArray("issue")?.optJSONObject(0)?.let { i ->
                i.optJSONObject("details")?.optString("text")?.ifBlank { null } ?: i.optString("diagnostics").ifBlank { null }
            }
    }.getOrNull()

    private fun idTokenClaim(idToken: String, claim: String): String? = runCatching {
        val payload = idToken.split('.')[1]
        JSONObject(String(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP))).optString(claim).ifBlank { null }
    }.getOrNull()

    private fun randomString(n: Int): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        val rnd = SecureRandom()
        return (1..n).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    companion object {
        /** Registered at fhir.epic.com. Epic's sandbox would not accept the custom-scheme URI for this client. */
        const val REDIRECT_URI = "http://localhost:8765/index.html"
        const val LOOPBACK_PORT = 8765
        /** App-internal only: the loopback page uses it to bring the browser back into the app (MainActivity filter). */
        const val APP_RETURN = "com.laurio.charting://epic-callback"
        /** Epic grants clinician apps the APIs chosen at registration; these ask for identity on top. */
        const val SCOPE = "openid fhirUser"
    }
}

internal fun JSONArray.toList(): List<Any> = (0 until length()).map { get(it) }
