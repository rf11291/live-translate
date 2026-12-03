package com.livetranslate.app.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.atomic.AtomicInteger

data class ApiKeyEntry(
    val name: String = "",
    val key: String,
) {
    fun displayLabel(indexOneBased: Int, defaultPrefix: String = "Key"): String {
        val trimmed = name.trim()
        return if (trimmed.isNotEmpty()) trimmed else "$defaultPrefix $indexOneBased"
    }
}

/**
 * Stores up to [MAX_KEYS] named API keys (encrypted when possible). Sessions stick
 * to the active key and only fail over to the next one when it errors or runs out
 * of quota; the active index is in-memory only.
 *
 * Preferences initialization is lazy and cached in memory so cold startup and UI
 * reads never block the main thread on AndroidKeyStore crypto or JSON parsing.
 */
class ApiKeyStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefsLock = Any()

    @Volatile
    private var prefsInstance: SharedPreferences? = null

    @Volatile
    private var cachedEntries: List<ApiKeyEntry>? = null

    private val activeIndex = AtomicInteger(0)

    private fun prefs(): SharedPreferences {
        prefsInstance?.let { return it }
        synchronized(prefsLock) {
            prefsInstance?.let { return it }
            return createPrefs(appContext).also { prefsInstance = it }
        }
    }

    /** Pre-load encrypted prefs & cache off the main thread during startup. */
    fun warmUp() {
        getEntries()
    }

    fun getEntries(): List<ApiKeyEntry> {
        cachedEntries?.let { return it }
        synchronized(prefsLock) {
            cachedEntries?.let { return it }
            val p = prefs()
            val raw = p.getString(KEY_API_LIST, null)
            val legacy = p.getString(KEY_API, "").orEmpty()
            val parsed = parseEntriesJson(raw, legacy)
            cachedEntries = parsed
            return parsed
        }
    }

    fun setEntries(entries: List<ApiKeyEntry>) {
        val cleaned = cleanEntries(entries)
        val json = serializeEntriesJson(cleaned)
        synchronized(prefsLock) {
            cachedEntries = cleaned
            prefs().edit()
                .putString(KEY_API_LIST, json)
                .putString(KEY_API, cleaned.firstOrNull()?.key.orEmpty())
                .apply()
        }
        if (cleaned.isEmpty()) {
            activeIndex.set(0)
        } else {
            activeIndex.updateAndGet { it.coerceIn(0, cleaned.lastIndex) }
        }
    }

    fun getApiKeys(): List<String> = getEntries().map { it.key }

    fun setApiKeys(keys: List<String>) {
        val existingByName = getEntries().associate { it.key to it.name }
        val entries = keys.map { raw ->
            val k = raw.trim()
            ApiKeyEntry(name = existingByName[k].orEmpty(), key = k)
        }
        setEntries(entries)
    }

    /** Legacy helpers used by older call sites. */
    fun getApiKey(): String = getEntries().firstOrNull()?.key.orEmpty()

    fun setApiKey(value: String) {
        val trimmed = value.trim()
        val existing = getEntries()
        val firstName = existing.firstOrNull()?.name.orEmpty()
        val rest = existing.drop(1)
        val first = if (trimmed.isNotEmpty()) listOf(ApiKeyEntry(firstName, trimmed)) else emptyList()
        setEntries(first + rest)
    }

    fun hasApiKey(): Boolean = getEntries().isNotEmpty()

    /** The key sessions use until it fails. Empty string if none. */
    fun activeKey(): String {
        val entries = getEntries()
        if (entries.isEmpty()) return ""
        return entries[activeIndex.get().coerceIn(0, entries.lastIndex)].key
    }

    fun activeEntry(): ApiKeyEntry? {
        val entries = getEntries()
        if (entries.isEmpty()) return null
        return entries[activeIndex.get().coerceIn(0, entries.lastIndex)]
    }

    fun displayNameForKey(key: String, defaultPrefix: String = "Key"): String {
        val entries = getEntries()
        val idx = entries.indexOfFirst { it.key == key }
        return if (idx >= 0) {
            entries[idx].displayLabel(idx + 1, defaultPrefix)
        } else {
            defaultPrefix
        }
    }

    /**
     * [failed] errored or ran out of quota: make the key after it active and
     * return that, or null when there is no other key to fall back to.
     */
    fun failoverFrom(failed: String): String? {
        val entries = getEntries()
        if (entries.size < 2) return null
        val failedIndex = entries.indexOfFirst { it.key == failed }
        val next = if (failedIndex >= 0) {
            (failedIndex + 1) % entries.size
        } else {
            activeIndex.get().coerceIn(0, entries.lastIndex)
        }
        activeIndex.set(next)
        return entries[next].key
    }

    /**
     * Try keys starting from [startIndex] (inclusive) for connection test / failover.
     */
    fun keysFrom(startIndex: Int = 0): List<String> {
        val keys = getApiKeys()
        if (keys.isEmpty()) return emptyList()
        val start = startIndex.coerceIn(0, keys.lastIndex)
        return keys.drop(start) + keys.take(start)
    }

    private fun createPrefs(context: Context): SharedPreferences {
        return try {
            EncryptedSharedPreferences.create(
                context,
                FILE_NAME_ENCRYPTED,
                MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build(),
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (t: Throwable) {
            Log.e(TAG, "EncryptedSharedPreferences unavailable, using private prefs", t)
            context.getSharedPreferences(FILE_NAME_FALLBACK, Context.MODE_PRIVATE)
        }
    }

    companion object {
        private const val TAG = "ApiKeyStore"
        private const val FILE_NAME_ENCRYPTED = "secure_api_prefs"
        private const val FILE_NAME_FALLBACK = "api_prefs_fallback"
        private const val KEY_API = "api_key"
        private const val KEY_API_LIST = "api_key_list"
        const val MAX_KEYS = 50

        private val jsonFormat = Json { ignoreUnknownKeys = true }

        internal fun cleanEntries(entries: List<ApiKeyEntry>): List<ApiKeyEntry> {
            val seen = LinkedHashMap<String, ApiKeyEntry>()
            for (raw in entries) {
                val k = raw.key.trim()
                if (k.isEmpty()) continue
                val n = raw.name.trim().take(40)
                val existing = seen[k]
                if (existing == null) {
                    if (seen.size < MAX_KEYS) {
                        seen[k] = ApiKeyEntry(name = n, key = k)
                    }
                } else if (existing.name.isEmpty() && n.isNotEmpty()) {
                    seen[k] = ApiKeyEntry(name = n, key = k)
                }
            }
            return seen.values.toList()
        }

        fun mergeEntries(
            existing: List<ApiKeyEntry>,
            incoming: List<ApiKeyEntry>,
            replaceAll: Boolean,
        ): List<ApiKeyEntry> {
            if (replaceAll) return cleanEntries(incoming)
            val merged = LinkedHashMap<String, ApiKeyEntry>()
            for (e in cleanEntries(existing)) {
                merged[e.key] = e
            }
            for (inc in cleanEntries(incoming)) {
                val prev = merged[inc.key]
                if (prev != null) {
                    val nextName = inc.name.ifEmpty { prev.name }
                    merged[inc.key] = ApiKeyEntry(name = nextName, key = inc.key)
                } else if (merged.size < MAX_KEYS) {
                    merged[inc.key] = inc
                }
            }
            return merged.values.toList()
        }

        fun formatBatchLines(entries: List<ApiKeyEntry>): String =
            cleanEntries(entries).joinToString("\n") { entry ->
                if (entry.name.isNotBlank()) "${entry.name}: ${entry.key}" else entry.key
            }

        fun formatBatchJson(entries: List<ApiKeyEntry>): String =
            serializeEntriesJson(entries)

        /**
         * Parses batch-imported API keys from either:
         * - JSON array (`[{"name":"...","key":"..."}]` or `["AIza..."]`), or
         * - Multi-line text (`Name: Key`, `Name,Key`, `Name=Key`, `Name\tKey`, `Key # Name`, or plain `Key` per line).
         */
        fun parseBatchInput(raw: String): List<ApiKeyEntry> {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return emptyList()
            if (trimmed.startsWith("[")) {
                val fromJson = parseEntriesJson(trimmed)
                if (fromJson.isNotEmpty()) return cleanEntries(fromJson)
            }
            val parsed = mutableListOf<ApiKeyEntry>()
            for (rawLine in trimmed.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue
                val entry = parseSingleBatchLine(line) ?: continue
                if (entry.key.isNotEmpty()) {
                    parsed += entry
                }
            }
            return cleanEntries(parsed)
        }

        private fun parseSingleBatchLine(line: String): ApiKeyEntry? {
            // Support inline trailing `# comment/name`
            val hashIdx = line.indexOf(" #")
            if (hashIdx > 0) {
                val left = line.substring(0, hashIdx).trim().trim('"', '\'')
                val right = line.substring(hashIdx + 2).trim().trim('"', '\'')
                if (looksLikeApiKey(left)) {
                    return ApiKeyEntry(name = right.take(40), key = left)
                }
            }

            val delimiters = charArrayOf(':', '：', '=', ',', '，', '\t', '|')
            val delimIdx = line.indexOfAny(delimiters)
            if (delimIdx < 0) {
                val cleanKey = line.trim().trim('"', '\'')
                return if (cleanKey.isNotEmpty()) ApiKeyEntry(name = "", key = cleanKey) else null
            }

            val left = line.substring(0, delimIdx).trim().trim('"', '\'')
            val right = line.substring(delimIdx + 1).trim().trim('"', '\'')
            if (left.isEmpty() && right.isEmpty()) return null
            if (right.isEmpty()) return ApiKeyEntry(name = "", key = left)
            if (left.isEmpty()) return ApiKeyEntry(name = "", key = right)

            val leftIsKey = looksLikeApiKey(left)
            val rightIsKey = looksLikeApiKey(right)
            return when {
                rightIsKey && !leftIsKey -> ApiKeyEntry(name = left.take(40), key = right)
                leftIsKey && !rightIsKey -> ApiKeyEntry(name = right.take(40), key = left)
                else -> ApiKeyEntry(name = left.take(40), key = right)
            }
        }

        private fun looksLikeApiKey(candidate: String): Boolean {
            if (candidate.length < 16) return false
            if (candidate.any { it.isWhitespace() }) return false
            if (candidate.startsWith("AIza")) return true
            return candidate.length >= 24 && candidate.all {
                it.isLetterOrDigit() || it == '-' || it == '_' || it == '.'
            }
        }

        internal fun serializeEntriesJson(entries: List<ApiKeyEntry>): String {
            val cleaned = cleanEntries(entries)
            val arr = buildJsonArray {
                cleaned.forEach { entry ->
                    add(
                        buildJsonObject {
                            put("name", JsonPrimitive(entry.name))
                            put("key", JsonPrimitive(entry.key))
                        },
                    )
                }
            }
            return arr.toString()
        }

        internal fun parseEntriesJson(raw: String?, legacySingleKey: String = ""): List<ApiKeyEntry> {
            if (!raw.isNullOrBlank()) {
                val parsed = runCatching {
                    val element = jsonFormat.parseToJsonElement(raw)
                    val arr = element as? JsonArray ?: return@runCatching emptyList()
                    buildList {
                        for (item in arr) {
                            if (size >= MAX_KEYS) break
                            when (item) {
                                is JsonObject -> {
                                    val key = item["key"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                    val name = item["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().take(40)
                                    if (key.isNotEmpty()) add(ApiKeyEntry(name = name, key = key))
                                }
                                is JsonPrimitive -> {
                                    val legacyItem = item.contentOrNull?.trim().orEmpty()
                                    if (legacyItem.isNotEmpty()) add(ApiKeyEntry(name = "", key = legacyItem))
                                }
                                else -> Unit
                            }
                        }
                    }
                }.getOrDefault(emptyList())
                if (parsed.isNotEmpty()) return parsed
            }
            val fallback = legacySingleKey.trim()
            return if (fallback.isNotEmpty()) listOf(ApiKeyEntry(name = "", key = fallback)) else emptyList()
        }
    }
}
