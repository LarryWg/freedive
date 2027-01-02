package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhraseArchiveTest {
    @Test fun roundTripKeepsPhrasesAndDestinationsInOrder() {
        val entries = listOf(
            "Ireki pantailaren ezarpenak" to Destination.DISPLAY,
            "Open \"quotes\" \\ and ünïcode" to Destination.WIFI,
            "打开计算器" to Destination.CALCULATOR
        )
        val text = PhraseArchive.encode(entries)
        val decoded = PhraseArchive.decode(text)
        assertEquals(entries.map { PhraseEntry(it.first, it.second.name) }, decoded)
    }

    @Test fun emptyArchiveIsValid() {
        assertEquals(emptyList<PhraseEntry>(), PhraseArchive.decode("""{"version":1,"phrases":[]}"""))
    }

    @Test fun rejectsFilesThatAreNotPhraseArchives() {
        for (text in listOf(
            "", "[]", "null", "{}", """{"version":2,"phrases":[]}""", """{"version":1}""",
            """{"version":1,"phrases":{}}""", """{"version":1,"phrases":[]} extra""",
            """{"version":1,"version":1,"phrases":[]}""", """{"phrases":[]}""",
            """{"version":1,"phrases":[}""", """{"version":1,"phrases":["x"]}""",
            """{"version":1,"phrases":[{"phrase":"a"}]}""",
            """{"version":1,"phrases":[{"phrase":1,"destination":"WIFI"}]}""",
            """{"version":1,"phrases":[{"phrase":"a","destination":"WIFI",}]}""",
            "{" + "\"a\":".repeat(20) + "1}"
        )) assertNull(text, PhraseArchive.decode(text))
    }

    @Test fun oversizedArchivesAreRejected() {
        val many = (1..PHRASE_ARCHIVE_ITEMS + 1).joinToString(",") { """{"phrase":"p$it","destination":"WIFI"}""" }
        assertNull(PhraseArchive.decode("""{"version":1,"phrases":[$many]}"""))
        assertNull(PhraseArchive.decode(" ".repeat(PHRASE_ARCHIVE_BYTES + 1)))
    }

    @Test fun unknownFieldsAndBadItemsAreSkippedWithoutLosingTheRest() {
        val text = """{"version":1,"note":"hand edited","phrases":[
            {"phrase":"Open Wi-Fi","destination":"WIFI","extra":true},
            {"phrase":"no destination"},
            {"phrase":"Open Camera","destination":"CAMERA"},
            "junk"
        ]}"""
        assertEquals(
            listOf(PhraseEntry("Open Wi-Fi", "WIFI"), PhraseEntry("Open Camera", "CAMERA")),
            PhraseArchive.decode(text)
        )
    }

    @Test fun escapesDecodeToTheOriginalCharacters() {
        val phrase = "line\ttab \"q\" \\ slash"
        val text = PhraseArchive.encode(listOf(phrase to Destination.WIFI))
        assertEquals(phrase, PhraseArchive.decode(text)!!.single().phrase)
        assertEquals(
            "a\u0001b",
            PhraseArchive.decode("""{"version":1,"phrases":[{"phrase":"a\u0001b","destination":"WIFI"}]}""")!!.single().phrase
        )
    }
}
