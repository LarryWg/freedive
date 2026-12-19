package dev.freedive

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechPackCheckTest {
    @Test fun completedCheckDeliversItsResultOnceWhenCleanupFails() {
        for (tags in listOf(listOf("en-US"), emptyList<String>(), null)) {
            val results = mutableListOf<List<String>?>()
            var releases = 0
            lateinit var check: SpeechPackCheck
            check = SpeechPackCheck({
                releases++
                check.finish(listOf("late"))
                throw IllegalStateException("Disconnected")
            }, results::add)

            check.finish(tags)
            check.finish(null)
            check.close()

            assertEquals(1, releases)
            assertEquals(listOf(tags), results)
        }
    }

    @Test fun dismissedCheckDropsQueuedResultsEvenIfCleanupFails() {
        var releases = 0
        lateinit var check: SpeechPackCheck
        check = SpeechPackCheck({
            releases++
            check.finish(listOf("en-US"))
            throw IllegalStateException("Disconnected")
        }, { error("A dismissed picker must not receive a result") })

        check.close()
        check.finish(null)
        check.close()

        assertEquals(1, releases)
    }
}
