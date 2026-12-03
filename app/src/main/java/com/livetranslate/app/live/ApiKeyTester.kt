package com.livetranslate.app.live

import com.livetranslate.app.R
import com.livetranslate.app.data.UserSettings
import com.livetranslate.app.util.AppStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Lightweight, zero-cost / minimum-quota API Key tester with First-Token Latency (TTFT).
 *
 * Design:
 * - Uses Google AI Studio's free-only open model tier (`gemma-3-1b-it`, `gemma-4-26b-a4b-it`)
 *   first so testing consumes $0 and zero Live Translate quota, with automatic fallback to
 *   lightweight free-tier Flash-Lite (`gemini-3.1-flash-lite`, `gemini-2.5-flash-lite`) when
 *   a custom compatible proxy only exposes `gemini-*` models.
 * - Sends a 1-token prompt (`"1"`) with `maxOutputTokens = 1` over SSE
 *   (`:streamGenerateContent?alt=sse`) and measures exact First-Token Latency (TTFT)
 *   as soon as the first candidate chunk arrives.
 * - Falls back to WebSocket `BidiGenerateContent` setup handshake timing only when all REST
 *   routes return HTTP 404/405 (e.g. WebSocket-only custom relays).
 */
object ApiKeyTester {
    /** Ordered from lowest-cost free-only open tier to free-tier Flash-Lite fallback. */
    val FREE_LOW_QUOTA_MODELS: List<String> = listOf(
        "gemma-3-1b-it",
        "gemma-4-26b-a4b-it",
        "gemini-3.1-flash-lite",
        "gemini-2.5-flash-lite",
    )

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val httpClient by lazy {
        LiveTranslateClient.sharedHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .pingInterval(0, TimeUnit.MILLISECONDS)
            .build()
    }

    data class TestOutcome(
        val firstTokenLatencyMs: Long,
        val modelUsed: String,
    )

    suspend fun testApiKey(
        endpoint: String,
        apiKey: String,
        fallbackLiveModelId: String = UserSettings.Defaults.MODEL_ID,
        targetLanguageCode: String = UserSettings.Defaults.TARGET_LANGUAGE,
    ): Result<TestOutcome> = withContext(Dispatchers.IO) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            return@withContext Result.failure(
                IllegalArgumentException(AppStrings.get(R.string.client_error_api_key_empty)),
            )
        }
        val origin = resolveRestOrigin(endpoint)
        val payload = buildMinimalProbePayload()

        var lastModelMissingError: String? = null
        var allRoutesNotFound = true

        for (model in FREE_LOW_QUOTA_MODELS) {
            val url = "$origin/v1beta/models/$model:streamGenerateContent?alt=sse&key=$trimmedKey"
            val request = Request.Builder()
                .url(url)
                .header("Accept", "text/event-stream")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            val startNs = System.nanoTime()
            val step = runCatching {
                httpClient.newCall(request).execute().use { response ->
                    val code = response.code
                    if (code !in 200..299) {
                        val rawBody = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
                        val errMsg = extractApiErrorMessage(code, rawBody)
                        if (isModelOrRouteUnavailable(code, rawBody)) {
                            if (!isPureRouteNotFound(code, rawBody)) {
                                allRoutesNotFound = false
                            }
                            lastModelMissingError = errMsg
                            return@use ProbeStep.TryNextModel
                        }
                        allRoutesNotFound = false
                        return@use ProbeStep.Done(Result.failure(Exception(errMsg)))
                    }

                    allRoutesNotFound = false
                    val stream = response.body?.byteStream()
                        ?: return@use ProbeStep.Done(
                            Result.success(
                                TestOutcome(
                                    firstTokenLatencyMs = elapsedMsSince(startNs),
                                    modelUsed = model,
                                ),
                            ),
                        )

                    BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                        val bufferedJson = StringBuilder()
                        var firstTokenMs: Long? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            val trimmed = line.trim()
                            if (trimmed.isEmpty()) continue
                            if (trimmed.startsWith("data:")) {
                                val dataJson = trimmed.removePrefix("data:").trim()
                                if (dataJson.isEmpty() || dataJson == "[DONE]") continue
                                val chunkErr = parseStreamErrorIfAny(dataJson)
                                if (chunkErr != null) {
                                    return@use ProbeStep.Done(Result.failure(Exception(chunkErr)))
                                }
                                if (chunkHasCandidate(dataJson)) {
                                    firstTokenMs = elapsedMsSince(startNs)
                                    break
                                }
                            } else {
                                if (bufferedJson.length < 8_192) {
                                    bufferedJson.append(trimmed)
                                }
                            }
                        }
                        val measuredMs = firstTokenMs ?: run {
                            val whole = bufferedJson.toString()
                            val wholeErr = parseStreamErrorIfAny(whole)
                            if (wholeErr != null) {
                                return@use ProbeStep.Done(Result.failure(Exception(wholeErr)))
                            }
                            elapsedMsSince(startNs)
                        }
                        ProbeStep.Done(
                            Result.success(
                                TestOutcome(
                                    firstTokenLatencyMs = measuredMs,
                                    modelUsed = model,
                                ),
                            ),
                        )
                    }
                }
            }.getOrElse { e ->
                allRoutesNotFound = false
                ProbeStep.Done(
                    Result.failure(
                        Exception(e.message ?: e.javaClass.simpleName),
                    ),
                )
            }

            when (step) {
                is ProbeStep.Done -> return@withContext step.result
                ProbeStep.TryNextModel -> continue
            }
        }

        // Only if the custom endpoint looks like a WebSocket-only proxy (all REST routes 404/405),
        // fall back to WebSocket setup handshake timing.
        if (allRoutesNotFound) {
            val wsClient = LiveTranslateClient()
            val startNs = System.nanoTime()
            val wsRes = try {
                wsClient.testConnection(
                    LiveTranslateClient.SessionConfig(
                        endpoint = endpoint.ifBlank { UserSettings.Defaults.ENDPOINT },
                        apiKey = trimmedKey,
                        modelId = fallbackLiveModelId.ifBlank { UserSettings.Defaults.MODEL_ID },
                        targetLanguageCode = targetLanguageCode,
                    ),
                )
            } finally {
                wsClient.destroy()
            }
            return@withContext wsRes.map {
                TestOutcome(
                    firstTokenLatencyMs = elapsedMsSince(startNs),
                    modelUsed = fallbackLiveModelId.ifBlank { UserSettings.Defaults.MODEL_ID },
                )
            }
        }

        Result.failure(
            Exception(lastModelMissingError ?: AppStrings.get(R.string.settings_test_hint)),
        )
    }

    private sealed class ProbeStep {
        data object TryNextModel : ProbeStep()
        data class Done(val result: Result<TestOutcome>) : ProbeStep()
    }

    private fun elapsedMsSince(startNs: Long): Long =
        ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)

    private val jsonFormat = Json { ignoreUnknownKeys = true }

    /** 1 input token + max 1 output token to minimize quota consumption. */
    internal fun buildMinimalProbePayload(): String =
        buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put(
                                "parts",
                                buildJsonArray {
                                    add(buildJsonObject { put("text", JsonPrimitive("1")) })
                                },
                            )
                        },
                    )
                },
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put("maxOutputTokens", JsonPrimitive(1))
                    put("temperature", JsonPrimitive(0))
                },
            )
        }.toString()

    /**
     * Converts a Gemini Live WebSocket endpoint (or custom reverse-proxy URL) into
     * its corresponding HTTP(S) base URL before `/v1beta` or `/ws/`.
     */
    internal fun resolveRestOrigin(endpoint: String): String {
        var cleaned = endpoint.trim().trim('"', '\'')
        if (cleaned.isEmpty()) return DEFAULT_REST_ORIGIN

        val qIdx = cleaned.indexOf('?')
        if (qIdx >= 0) cleaned = cleaned.substring(0, qIdx)

        cleaned = when {
            cleaned.startsWith("wss://", ignoreCase = true) ->
                "https://" + cleaned.substring("wss://".length)
            cleaned.startsWith("ws://", ignoreCase = true) ->
                "http://" + cleaned.substring("ws://".length)
            cleaned.startsWith("https://", ignoreCase = true) ||
                cleaned.startsWith("http://", ignoreCase = true) -> cleaned
            else -> "https://$cleaned"
        }

        val schemeEnd = cleaned.indexOf("://")
        val pathStart = if (schemeEnd >= 0) cleaned.indexOf('/', schemeEnd + 3) else -1
        if (pathStart < 0) return cleaned.trimEnd('/')

        val authority = cleaned.substring(0, pathStart)
        val path = cleaned.substring(pathStart)
        val cutMarkers = listOf("/ws/", "/v1beta/", "/v1alpha/", "/v1/")
        var earliestCut = -1
        for (marker in cutMarkers) {
            val idx = path.indexOf(marker, ignoreCase = true)
            if (idx >= 0 && (earliestCut < 0 || idx < earliestCut)) {
                earliestCut = idx
            }
        }
        val basePath = when {
            earliestCut >= 0 -> path.substring(0, earliestCut)
            path.endsWith("/ws", ignoreCase = true) -> path.dropLast(3)
            path.endsWith("/v1beta", ignoreCase = true) -> path.dropLast(7)
            else -> path
        }.trimEnd('/')

        return if (basePath.isEmpty()) authority else "$authority$basePath"
    }

    internal fun chunkHasCandidate(jsonText: String): Boolean {
        return runCatching {
            when (val elem = jsonFormat.parseToJsonElement(jsonText.trim())) {
                is JsonArray -> {
                    val first = elem.firstOrNull() as? JsonObject
                    first?.get("candidates") is JsonArray
                }
                is JsonObject -> {
                    elem["candidates"] is JsonArray || elem.containsKey("modelVersion")
                }
                else -> false
            }
        }.getOrDefault(false)
    }

    private fun parseStreamErrorIfAny(jsonText: String): String? {
        if (jsonText.isBlank()) return null
        return runCatching {
            val obj = when (val elem = jsonFormat.parseToJsonElement(jsonText.trim())) {
                is JsonArray -> elem.firstOrNull() as? JsonObject
                is JsonObject -> elem
                else -> null
            } ?: return null
            val err = obj["error"] as? JsonObject ?: return null
            formatErrorObject(err)
        }.getOrNull()
    }

    internal fun extractApiErrorMessage(httpCode: Int, rawBody: String): String {
        if (rawBody.isNotBlank()) {
            val parsed = parseStreamErrorIfAny(rawBody)
            if (!parsed.isNullOrBlank()) return parsed
        }
        val snippet = rawBody.trim().replace(Regex("\\s+"), " ").take(140)
        return if (snippet.isNotEmpty()) "HTTP $httpCode · $snippet" else "HTTP $httpCode"
    }

    private fun formatErrorObject(err: JsonObject): String = buildString {
        val code = (err["code"] as? JsonPrimitive)?.contentOrNull
        val status = (err["status"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val msg = (err["message"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (!code.isNullOrBlank()) append("[$code] ")
        if (status.isNotBlank()) append("$status: ")
        append(msg.ifBlank { err.toString() })
    }

    private fun isModelOrRouteUnavailable(httpCode: Int, body: String): Boolean {
        if (httpCode == 404 || httpCode == 405) return true
        if (httpCode == 400) {
            val lower = body.lowercase()
            return lower.contains("not found") ||
                lower.contains("not supported") ||
                lower.contains("unknown model") ||
                lower.contains("model is not")
        }
        return false
    }

    private fun isPureRouteNotFound(httpCode: Int, body: String): Boolean {
        if (httpCode != 404 && httpCode != 405) return false
        val lower = body.lowercase()
        // Google's JSON 404 for an unknown model has `"status": "NOT_FOUND"` and mentions `models/`.
        return !lower.contains("models/")
    }

    private const val DEFAULT_REST_ORIGIN = "https://generativelanguage.googleapis.com"
}
