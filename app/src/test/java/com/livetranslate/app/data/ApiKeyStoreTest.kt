package com.livetranslate.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ApiKeyStoreTest {
    @Test
    fun migratesLegacyStringArrayAndLegacySingleKey() {
        val fromLegacyList = ApiKeyStore.parseEntriesJson("""["AIzaKeyOne", "  AIzaKeyTwo  ", ""]""")
        assertEquals(
            listOf(
                ApiKeyEntry(name = "", key = "AIzaKeyOne"),
                ApiKeyEntry(name = "", key = "AIzaKeyTwo"),
            ),
            fromLegacyList,
        )

        val fromSingleFallback = ApiKeyStore.parseEntriesJson(null, "AIzaSingleLegacy")
        assertEquals(
            listOf(ApiKeyEntry(name = "", key = "AIzaSingleLegacy")),
            fromSingleFallback,
        )
    }

    @Test
    fun roundTripsNamedEntriesAndDisplayLabels() {
        val input = listOf(
            ApiKeyEntry(name = " 主力号 ", key = " AIzaMain1234567890 "),
            ApiKeyEntry(name = "", key = "AIzaBackup1234567890"),
            ApiKeyEntry(name = "空Key应忽略", key = "   "),
        )
        val json = ApiKeyStore.serializeEntriesJson(input)
        val restored = ApiKeyStore.parseEntriesJson(json)
        assertEquals(2, restored.size)
        assertEquals(ApiKeyEntry(name = "主力号", key = "AIzaMain1234567890"), restored[0])
        assertEquals(ApiKeyEntry(name = "", key = "AIzaBackup1234567890"), restored[1])
        assertEquals("主力号", restored[0].displayLabel(1))
        assertEquals("Key 2", restored[1].displayLabel(2))
    }
}
