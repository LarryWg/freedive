package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhraseTransferTest {
    @Test fun exportAndImportRoundTripsPhrasesInAnyScript() {
        val saved = listOf(
            "Ireki pantailaren ezarpenak" to Destination.DISPLAY,
            "បើកកាមេរ៉ា" to Destination.CAMERA,
            "Mōku!" to Destination.MAPS,
            "l'heure, s'il vous plaît" to Destination.ALARMS
        )
        val decoded = decodePhrases(encodePhrases(saved), emptySet())!!
        assertEquals(saved, decoded.entries)
        assertEquals(0, decoded.duplicates)
        assertEquals(0, decoded.rejected)
    }

    @Test fun exportOfNoPhrasesIsAnEmptyList() {
        val decoded = decodePhrases(encodePhrases(emptyList()), emptySet())!!
        assertTrue(decoded.entries.isEmpty())
        assertEquals(0, decoded.duplicates)
        assertEquals(0, decoded.rejected)
    }

    @Test fun duplicatesAreCountedAndNeverWrittenTwice() {
        val text = encodePhrases(
            listOf(
                "Whakatuwheratia te kāmera" to Destination.CAMERA,
                "Whakatuwheratia te kāmera" to Destination.MAPS
            )
        )
        val fresh = decodePhrases(text, emptySet())!!
        assertEquals(1, fresh.entries.size)
        assertEquals(1, fresh.duplicates)
        val again = decodePhrases(text, setOf("Whakatuwheratia te kāmera"))!!
        assertTrue(again.entries.isEmpty())
        assertEquals(2, again.duplicates)
        assertEquals(0, again.rejected)
    }

    @Test fun invalidEntriesAreRejectedOneByOne() {
        val text = """{"app":"freedive","version":1,"phrases":[
            {"phrase":"Open camera","destination":"CAMERA"},
            {"phrase":"x${"x".repeat(96)}","destination":"MAPS"},
            {"phrase":"Ireki pantailaren ezarpenak","destination":"NOPE"},
            {"phrase":"Ireki pantailaren ezarpenak"},
            {"phrase":42,"destination":"MAPS"},
            {"phrase":"Ireki pantailaren ezarpenak","destination":"DISPLAY"}
        ]}"""
        val decoded = decodePhrases(text, emptySet())!!
        assertEquals(listOf("Ireki pantailaren ezarpenak" to Destination.DISPLAY), decoded.entries)
        assertEquals(5, decoded.rejected)
        assertEquals(0, decoded.duplicates)
    }

    @Test fun escapedCharactersSurviveTheReader() {
        // A quote cannot appear in a saved phrase, so this entry must be
        // rejected as a phrase, not mistaken for a broken file.
        val text = """{"app":"freedive","version":1,"phrases":[
            {"phrase":"say \"hi\"","destination":"MAPS"},
            {"phrase":"Ireki pantailaren ezarpenak","destination":"DISPLAY"}
        ]}"""
        val decoded = decodePhrases(text, emptySet())!!
        assertEquals(1, decoded.entries.size)
        assertEquals(1, decoded.rejected)
    }

    @Test fun filesThatAreNotPhraseFilesImportNothing() {
        for (text in listOf(
            "",
            "not json",
            "[]",
            "{}",
            """{"app":"other","version":1,"phrases":[]}""",
            """{"app":"freedive","version":2,"phrases":[]}""",
            """{"app":"freedive","version":1}""",
            """{"app":"freedive","version":1,"phrases":{}}""",
            """{"app":"freedive","version":1,"phrases":[]} trailing""",
            """{"app":"freedive","version":1,"phrases":[{"phrase":"Ireki""",
            "[".repeat(64) + "]".repeat(64)
        )) {
            assertNull(text, decodePhrases(text, emptySet()))
        }
    }

    @Test fun oversizedFilesImportNothing() {
        val text = encodePhrases(listOf("Ireki pantailaren ezarpenak" to Destination.DISPLAY))
        assertNull(decodePhrases(text + " ".repeat(256_000), emptySet()))
    }
}
