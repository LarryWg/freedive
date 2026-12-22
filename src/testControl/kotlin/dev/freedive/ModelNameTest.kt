package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Test

class ModelNameTest {
    @Test fun dropsRoutesAndReleaseDates() {
        for ((id, name) in listOf(
            "example-chat-2026-01-15" to "example-chat",
            "example-sonnet-20260115" to "example-sonnet",
            "example-vertex@20260115" to "example-vertex",
            "realtime/example-realtime-2026-01-15" to "example-realtime",
            "vendor/example-chat" to "example-chat",
            "models/example-flash-preview-05-20" to "example-flash-preview",
            "example-local:latest" to "example-local",
            "example-chat-latest" to "example-chat",
            "  example-chat  " to "example-chat"
        )) assertEquals(id, name, shortModelName(id))
    }

    @Test fun keepsMeaningfulVersions() {
        for (id in listOf("example-4b:q4", "example-3.5", "example-0125-preview", "example-1024", "example-2026"))
            assertEquals(id, shortModelName(id))
    }

    @Test fun neverReturnsAnEmptyName() {
        assertEquals("vendor/", shortModelName("vendor/"))
        assertEquals("2026-01-15", shortModelName("2026-01-15"))
        assertEquals("latest", shortModelName("latest"))
    }
}
