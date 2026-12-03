package com.livetranslate.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun parsesAndFormatsBatchImportExportFormats() {
        val batchText = """
            # Comment line
            主力号: AIzaSyFirstKey123456789012345
            备用号1, AIzaSySecondKey12345678901234
            AIzaSyThirdPlainKey12345678901
            AIzaSyFourthKey123456789012345 # 尾注号
        """.trimIndent()

        val parsed = ApiKeyStore.parseBatchInput(batchText)
        assertEquals(4, parsed.size)
        assertEquals(ApiKeyEntry("主力号", "AIzaSyFirstKey123456789012345"), parsed[0])
        assertEquals(ApiKeyEntry("备用号1", "AIzaSySecondKey12345678901234"), parsed[1])
        assertEquals(ApiKeyEntry("", "AIzaSyThirdPlainKey12345678901"), parsed[2])
        assertEquals(ApiKeyEntry("尾注号", "AIzaSyFourthKey123456789012345"), parsed[3])

        val exportedLines = ApiKeyStore.formatBatchLines(parsed)
        assertEquals(parsed, ApiKeyStore.parseBatchInput(exportedLines))

        val exportedJson = ApiKeyStore.formatBatchJson(parsed)
        assertTrue(exportedJson.startsWith("["))
        assertEquals(parsed, ApiKeyStore.parseBatchInput(exportedJson))

        val merged = ApiKeyStore.mergeEntries(
            existing = listOf(ApiKeyEntry("", "AIzaSyThirdPlainKey12345678901")),
            incoming = listOf(
                ApiKeyEntry("补充名称", "AIzaSyThirdPlainKey12345678901"),
                ApiKeyEntry("新增号", "AIzaSyFifthKey1234567890123456"),
            ),
            replaceAll = false,
        )
        assertEquals(
            listOf(
                ApiKeyEntry("补充名称", "AIzaSyThirdPlainKey12345678901"),
                ApiKeyEntry("新增号", "AIzaSyFifthKey1234567890123456"),
            ),
            merged,
        )
    }
}
