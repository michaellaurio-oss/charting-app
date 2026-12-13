package com.laurio.charting.ai

import com.laurio.charting.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Calls the Claude Messages API directly from the phone.
 *
 * Prototype only: the key comes from local.properties on the PC (claude.apiKey) and is built into
 * the app, so don't share the APK. A production app would call the agency's server instead,
 * which holds the key (ANDROID-DESIGN.md, Sections 6 and 12).
 */
class ClaudeClient(
    private val apiKey: String = BuildConfig.CLAUDE_API_KEY,
    val model: String = BuildConfig.CLAUDE_MODEL,
) {
    /** An error with wording meant for the nurse, plus optional technical [details] for the Details button. */
    class ApiException(
        val userMessage: String,
        cause: Throwable? = null,
        val details: String? = null,
    ) : Exception(userMessage, cause)

    /** The reply text plus why the model stopped ("end_turn", or "max_tokens" if it was cut off). */
    data class Reply(val text: String, val stopReason: String?, val outputTokens: Int?)

    val hasKey: Boolean get() = apiKey.isNotBlank()

    /**
     * Temperature 0 makes the same dictation chart the same way each time (the same "76 wait 172" was read two ways
     * on two passes). If a model refuses the setting, it's dropped for the rest of the session.
     */
    @Volatile private var useTemperature = true

    /** Sends one prompt and returns the reply. Blocking: call from a background thread. */
    fun complete(prompt: String, maxTokens: Int = 8192): Reply {
        if (!useTemperature) return send(prompt, maxTokens, temperature = false)
        return try {
            send(prompt, maxTokens, temperature = true)
        } catch (e: ApiException) {
            if (e.details?.contains("temperature", ignoreCase = true) == true) {
                useTemperature = false
                send(prompt, maxTokens, temperature = false)
            } else {
                throw e
            }
        }
    }

    private fun send(prompt: String, maxTokens: Int, temperature: Boolean): Reply {
        if (!hasKey) {
            throw ApiException(
                "Charting needs a Claude API key. On the PC, add claude.apiKey=... to " +
                    "charting-app\\android\\local.properties, then run install.bat again."
            )
        }
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", maxTokens)
            .apply { if (temperature) put("temperature", 0) }
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))

        val conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 120_000
            doOutput = true
            setRequestProperty("content-type", "application/json")
            setRequestProperty("x-api-key", apiKey)
            setRequestProperty("anthropic-version", "2023-06-01")
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw ApiException(messageFor(code, text), details = "HTTP $code: ${text.take(500)}")

            val response = JSONObject(text)
            val content = response.getJSONArray("content")
            val sb = StringBuilder()
            for (i in 0 until content.length()) {
                val block = content.getJSONObject(i)
                if (block.optString("type") == "text") sb.append(block.optString("text"))
            }
            val stop = if (response.isNull("stop_reason")) null else response.optString("stop_reason")
            val outTokens = response.optJSONObject("usage")?.optInt("output_tokens")
            return Reply(sb.toString(), stop, outTokens)
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            throw ApiException("No connection. Check signal or Wi-Fi, then tap Retry.", e, details = e.toString())
        } catch (e: Exception) {
            throw ApiException("The chart couldn't be updated. Tap Retry.", e, details = e.toString())
        } finally {
            conn.disconnect()
        }
    }

    private fun messageFor(code: Int, body: String): String {
        val detail = runCatching { JSONObject(body).getJSONObject("error").getString("message") }.getOrNull()
        return when (code) {
            401, 403 -> "The Claude API key wasn't accepted. Check claude.apiKey in local.properties on the PC."
            429 -> "Too many requests right now. Wait a minute, then tap Retry."
            500, 502, 503, 529 -> "Claude is busy right now. Tap Retry in a moment."
            400, 404 -> "The request was rejected" + (detail?.let { ": $it" } ?: ".") + " Tap Retry; if it repeats, tell Claude."
            else -> "The chart couldn't be updated (error $code). Tap Retry."
        }
    }

    companion object {
        private const val API_URL = "https://api.anthropic.com/v1/messages"
    }
}
