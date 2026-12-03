package com.livetranslate.app.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiKeyTesterTest {
    @Test
    fun resolvesRestOriginFromOfficialAndCustomProxyEndpoints() {
        assertEquals(
            "https://generativelanguage.googleapis.com",
            ApiKeyTester.resolveRestOrigin(
                "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
            ),
        )
        assertEquals(
            "https://proxy.example.com:8443/gemini",
            ApiKeyTester.resolveRestOrigin(
                "wss://proxy.example.com:8443/gemini/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=old",
            ),
        )
        assertEquals(
            "http://127.0.0.1:8080",
            ApiKeyTester.resolveRestOrigin("ws://127.0.0.1:8080/v1beta/models"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com",
            ApiKeyTester.resolveRestOrigin("   "),
        )
    }

    @Test
    fun detectsStreamCandidateAndFormatsApiErrors() {
        val sseData = """{"candidates":[{"content":{"parts":[{"text":"1"}],"role":"model"}}]}"""
        assertTrue(ApiKeyTester.chunkHasCandidate(sseData))
        assertFalse(ApiKeyTester.chunkHasCandidate("""{"error":{"code":400,"message":"bad key"}}"""))

        val errJson = """{"error":{"code":400,"status":"INVALID_ARGUMENT","message":"API key not valid."}}"""
        assertEquals(
            "[400] INVALID_ARGUMENT: API key not valid.",
            ApiKeyTester.extractApiErrorMessage(400, errJson),
        )
    }

    @Test
    fun minimalProbePayloadUsesOneMaxOutputToken() {
        val payload = ApiKeyTester.buildMinimalProbePayload()
        assertTrue(payload.contains("\"maxOutputTokens\":1"))
        assertTrue(payload.contains("\"text\":\"1\""))
    }
}
