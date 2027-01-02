package dev.freedive

import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Robolectric supplies SharedPreferences for the storage rules around export and import.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhraseTransferTest {
    private lateinit var context: Context
    private lateinit var phrases: PersonalPhrases

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("personal_phrases", Context.MODE_PRIVATE).edit().clear().commit()
        phrases = PersonalPhrases(context)
    }

    @Test fun exportContainsOnlyPhrasesThatStillResolve() {
        assertTrue(phrases.add("Ireki pantailaren ezarpenak", Destination.DISPLAY))
        assertTrue(phrases.add("Nire kalkulagailua", Destination.CALCULATOR))
        // A phrase saved before its destination was renamed stays stored but cannot be exported.
        context.getSharedPreferences("personal_phrases", Context.MODE_PRIVATE).edit()
            .putString("Old phrase", "RETIRED_SCREEN").commit()
        assertEquals(
            listOf("Ireki pantailaren ezarpenak" to Destination.DISPLAY, "Nire kalkulagailua" to Destination.CALCULATOR),
            phrases.export()
        )
    }

    @Test fun importAddsValidPhrasesAndKeepsExistingOnes() {
        assertTrue(phrases.add("Ireki pantailaren ezarpenak", Destination.DISPLAY))
        val result = phrases.import(listOf(
            PhraseEntry("Ireki pantailaren ezarpenak", "WIFI"),
            PhraseEntry("Kamera nirea", "CAMERA"),
            PhraseEntry("Nire kalkulagailua", "CALCULATOR")
        ))
        assertEquals(PhraseImport(added = 2, duplicates = 1, invalid = 0), result)
        assertEquals(Destination.DISPLAY, phrases["Ireki pantailaren ezarpenak"])
        assertEquals(Destination.CAMERA, phrases["Kamera nirea"])
        assertEquals(Destination.CALCULATOR, phrases["Nire kalkulagailua"])
    }

    @Test fun invalidAndRepeatedEntriesInOneFileAreCounted() {
        val result = phrases.import(listOf(
            PhraseEntry("Kamera nirea", "CAMERA"),
            // Spelling keeps its case, so this is a second phrase rather than a repeat.
            PhraseEntry("kamera nirea", "WIFI"),
            PhraseEntry("Kamera nirea", "CAMERA"),
            PhraseEntry("Stop", "WIFI"),
            PhraseEntry("Pantaila ezezaguna", "RETIRED_SCREEN"),
            PhraseEntry("", "WIFI"),
            PhraseEntry("Kamera nirea", "NOT_A_DESTINATION")
        ))
        assertEquals(PhraseImport(added = 2, duplicates = 1, invalid = 4), result)
        assertEquals(Destination.CAMERA, phrases["Kamera nirea"])
        assertEquals(Destination.WIFI, phrases["kamera nirea"])
    }

    @Test fun importingTheSameArchiveTwiceChangesNothingTheSecondTime() {
        val archive = PhraseArchive.encode(listOf("Kamera nirea" to Destination.CAMERA))
        val first = phrases.import(PhraseArchive.decode(archive)!!)
        val second = phrases.import(PhraseArchive.decode(archive)!!)
        assertEquals(PhraseImport(added = 1, duplicates = 0, invalid = 0), first)
        assertEquals(PhraseImport(added = 0, duplicates = 1, invalid = 0), second)
        assertEquals(1, phrases.entries.size)
    }

    @Test fun exportedArchiveRestoresOnAFreshInstall() {
        assertTrue(phrases.add("Ireki pantailaren ezarpenak", Destination.DISPLAY))
        assertTrue(phrases.add("Nire kalkulagailua", Destination.CALCULATOR))
        val archive = PhraseArchive.encode(phrases.export())
        context.getSharedPreferences("personal_phrases", Context.MODE_PRIVATE).edit().clear().commit()
        val restored = PersonalPhrases(context)
        assertNull(restored["Ireki pantailaren ezarpenak"])
        val result = restored.import(PhraseArchive.decode(archive)!!)
        assertEquals(2, result.added)
        assertEquals(Destination.DISPLAY, restored["Ireki pantailaren ezarpenak"])
        assertEquals(Destination.CALCULATOR, restored["Nire kalkulagailua"])
        assertFalse(restored.entries.any { it.second == null })
    }
}
