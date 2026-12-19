package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerClientTest {
    private val local = PlannerConfig("http://127.0.0.1:8080/v1", "example/model:4b")
    private val goal = "Busca «Río» en la lista"
    private val labels = listOf("Buscar", "Lista")

    @Test fun presetsBindKeysAndRequestsToTheSelectedProvider() {
        for (provider in ModelProvider.entries.filter { it.requiresKey }) {
            fun config(url: String, key: String) = PlannerConfig(url, "chosen", key, provider = provider)
            val selected = config(provider.url, "synthetic-key")
            assertEquals(provider.url + "/models", selected.modelsEndpoint.toString())
            assertEquals(provider.url + "/chat/completions", selected.endpoint.toString())
            assertNull(config("https://other.example/v1", "synthetic-key").modelsEndpoint)
            assertFalse(config(provider.url, "").isValid)
        }
        for (provider in listOf(ModelProvider.OLLAMA, ModelProvider.LM_STUDIO)) {
            assertTrue(PlannerConfig(provider.url, "mine", provider = provider).isValid)
            assertFalse(PlannerConfig(provider.url, "mine", "secret", provider = provider).isValid)
        }
        val phone = PlannerConfig.phone()
        assertTrue(phone.isValid)
        assertNull(phone.endpoint)
        assertNull(phone.modelsEndpoint)
        assertFalse(PlannerConfig("", phone.model, "secret", provider = ModelProvider.PHONE).isValid)
    }

    @Test fun onlyAnExplicitLoopbackCanUsePlainHttp() {
        assertTrue(local.isValid)
        assertEquals("http://127.0.0.1:8080/v1/chat/completions", local.endpoint.toString())
        assertFalse(PlannerConfig(local.baseUrl, local.model, "demo").isValid)
        val remote = PlannerConfig("https://example.org:8443/proxy/v1/", "tiny", "fake-credential")
        assertTrue(remote.isValid)
        assertFalse(remote.toString().contains(remote.token))
        assertEquals("https://example.org:8443/proxy/v1/chat/completions", remote.endpoint.toString())
        for (base in listOf(
            "http://example.org/v1", "http://localhost/v1", "http://127.0.0.1.example.org/v1",
            "http://127.0.0.1@example.org/v1", "http://127.1/v1", "http://[::1]/v1",
            "file:///test/v1", "https://example.org", "https://example.org/v1?key=demo",
            "https://example.org/v1#fragment", "https://demo:demo@example.org/v1",
            "https://example.org:0/v1", "https://example.org:65536/v1", "https://example.org:/v1",
            "https://example.org/../v1", "https://example.org/%2Fv1", "https://example.org//v1",
            "https://example.org/v1/chat/completions", "https://example.org\u202e/v1"
        )) assertFalse(base, PlannerConfig(base, "tiny").isValid)
        assertFalse(PlannerConfig("https://example.org/v1", "tiny", "demo\r\nHeader: x").isValid)
        assertFalse(PlannerConfig("https://example.org/v1", "tiny", "a".repeat(4097)).isValid)
        assertFalse(PlannerConfig(local.baseUrl, "  ").isValid)
        assertFalse(PlannerConfig(local.baseUrl, "tiny\u202etest").isValid)
    }

    @Test fun nameTheServerRuleThatFailed() {
        fun problem(base: String, key: String = "") = PlannerConfig(base, "tiny", key).serverProblem()
        assertNull(problem(local.baseUrl))
        assertNull(problem("https://example.org/proxy/v1/", "fake-credential"))
        assertEquals(R.string.model_bad_key, problem("https://example.org/v1", "demo key"))
        assertEquals(R.string.model_bad_key, problem("https://example.org/v1", "a".repeat(4097)))
        assertEquals(R.string.model_plain_http, problem("http://example.org/v1"))
        assertEquals(R.string.model_plain_http, problem("http://localhost:8080/v1"))
        assertEquals(R.string.model_local_key, problem(local.baseUrl, "demo"))
        assertEquals(R.string.model_bad_path, problem("https://example.org"))
        assertEquals(R.string.model_bad_path, problem("http://127.0.0.1:8080/api"))
        assertEquals(R.string.model_bad_path, problem("https://example.org/v1/chat/completions"))
        for (base in listOf("https://example.org/v1?key=demo", "https://demo:demo@example.org/v1",
            "https://example.org /v1", "https://example.org/../v1", "file:///test/v1", ""))
            assertEquals(base, R.string.model_bad_config, problem(base))
        val preset = PlannerConfig("https://other.example/v1", "tiny", "fake-credential", provider = ModelProvider.OPENAI)
        assertEquals(R.string.model_bad_config, preset.serverProblem())
    }

    @Test fun rejectAmbiguousOrOversizedInputBeforeNetworking() {
        assertTrue(validPlannerInput(goal, labels))
        assertTrue(validPlannerInput("写真を開く 📷", emptyList()))
        assertTrue(validPlannerInput("افتح الكاميرا", listOf("لوحة")))
        for (invalid in listOf(
            "", "x".repeat(MAX_GOAL + 1), "stop", "取消", "a\u202eb", "a\u2066b", "a\u0000b",
            "\n", "a\u2028b", "a\u200bb", "a\uD800b"
        )) {
            val result = PlannerClient(local).plan(invalid)
            assertEquals(PlannerError.INVALID_INPUT, result.error)
            assertTrue(result.steps.isEmpty())
        }
        for (invalid in listOf(
            listOf("Buscar", "BUSCAR"), listOf(" Café "), listOf(""), listOf("x".repeat(MAX_LABEL + 1)),
            listOf("a\u202eb"), List(PLANNER_MAX_LABELS + 1) { "Item $it" }
        )) assertEquals(PlannerError.INVALID_INPUT, PlannerClient(local).plan(goal, invalid).error)
    }

    @Test fun cancelBeforeStartDiscardsTheRequest() {
        val client = PlannerClient(local)
        client.cancel()
        client.cancel()
        val result = client.plan(goal, labels)
        assertEquals(PlannerError.CANCELLED, result.error)
        assertTrue(result.steps.isEmpty())
        assertNull(result.usage)
    }

    @Test fun eachProposalIsConstrainedByUserAndScreen() {
        fun proposal(vararg properties: Pair<String, String>) =
            plannerStep(mapOf(*properties), goal, labels)
        assertEquals(ControlStep.Open(Destination.WIFI), proposal("open" to "WIFI"))
        assertEquals(ControlStep.Point("Lista"), proposal("point" to "Lista"))
        assertEquals(ControlStep.Tap("Buscar"), proposal("tap" to "Buscar"))
        assertEquals(ControlStep.Type("Buscar", "Río"), proposal("text" to "Río", "type" to "Buscar"))
        assertEquals(ControlStep.Scroll(ScrollDirection.DOWN), proposal("scroll" to "down"))
        assertNull(proposal("open" to "Camera"))
        assertNull(proposal("tap" to "buscar"))
        assertNull(proposal("tap" to "Otra"))
        assertNull(proposal("tap" to "Lista", "text" to "Río"))
        assertNull(proposal("type" to "Buscar", "text" to "Rí"))
        assertNull(proposal("type" to "Buscar", "text" to "en la lista"))
        assertNull(proposal("type" to "Buscar", "text" to "Lista"))
        assertNull(proposal("type" to "Otra", "text" to "Río"))
        assertNull(proposal("type" to "Buscar"))
        assertNull(proposal("tap" to "Buscar", "hold" to "true"))
        assertNull(proposal("scroll" to "south"))
        assertNull(proposal("back" to ""))
        assertNull(proposal("tapAt" to "1,2"))
        assertNull(proposal("home" to ""))
        assertNull(proposal("recents" to ""))
        assertNull(proposal("open" to "MAPS", "query" to "Río"))
    }

    @Test fun typeRequiresOneIntactQuotedLiteral() {
        fun type(request: String, text: String) =
            plannerStep(mapOf("type" to "Lista", "text" to text), request, labels)
        for (request in listOf("输入「潮汐」", "貼上『潮汐』", "在此输入“潮汐”", "type \"潮汐\"")) {
            assertEquals(ControlStep.Type("Lista", "潮汐"), type(request, "潮汐"))
        }
        assertNull(type("type \"one\" or \"two\"", "one\" or \"two"))
        assertNull(type("type \"\"", ""))
        val long = "x".repeat(MAX_ENTRY + 1)
        assertNull(type("type \"$long\"", long))
    }
}
