package dev.freedive

import android.app.Activity
import android.view.View
import com.google.mlkit.genai.common.FeatureStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSetupTest {
    @Test fun onlyADownloadedModelIsReady() {
        assertEquals(PhoneSetup.READY, phoneSetup(FeatureStatus.AVAILABLE))
        assertEquals(PhoneSetup.DOWNLOADING, phoneSetup(FeatureStatus.DOWNLOADING))
        assertEquals(PhoneSetup.UNAVAILABLE, phoneSetup(FeatureStatus.UNAVAILABLE))
    }

    @Test fun aSupportedPhoneWithoutTheModelOffersADownload() {
        assertEquals(PhoneSetup.DOWNLOAD, phoneSetup(FeatureStatus.DOWNLOADABLE))
    }

    @Test fun anUnknownStatusIsNotTreatedAsReady() {
        assertEquals(PhoneSetup.UNAVAILABLE, phoneSetup(-1))
        assertEquals(PhoneSetup.UNAVAILABLE, phoneSetup(99))
    }

    @Test fun aReopenedPageShowsUseWhenTheDownloadFinishes() {
        val page = FakePage(PhoneSetup.DOWNLOADING, PhoneSetup.DOWNLOADING, PhoneSetup.READY)
        page.watch.refresh()
        page.runLater()
        page.runLater()
        assertEquals(listOf(PhoneSetup.DOWNLOADING, PhoneSetup.DOWNLOADING, PhoneSetup.READY), page.shown)
        assertTrue(page.pending.isEmpty())
        assertEquals(0, page.downloads)
    }

    @Test fun aReopenedPageAllowsARetryWhenTheDownloadStops() {
        val page = FakePage(PhoneSetup.DOWNLOADING, PhoneSetup.DOWNLOAD)
        page.watch.refresh()
        page.runLater()
        assertEquals(listOf(PhoneSetup.DOWNLOADING, PhoneSetup.DOWNLOAD), page.shown)
        assertTrue(page.pending.isEmpty())
        assertEquals(0, page.downloads)
    }

    @Test fun aRunningDownloadIsNotShownAsDownloadable() {
        val download = PhoneDownload(download = { true }, start = { })
        assertTrue(download.start())
        val page = FakePage(PhoneSetup.DOWNLOAD, download = download)
        page.watch.refresh()
        assertEquals(listOf(PhoneSetup.DOWNLOADING), page.shown)
    }

    @Test fun aFailedDownloadOffersARetry() {
        val download = PhoneDownload(download = { false }, start = { it() })
        download.start()
        val page = FakePage(PhoneSetup.DOWNLOAD, download = download)
        page.watch.refresh()
        assertEquals(listOf(PhoneSetup.DOWNLOAD), page.shown)
        assertEquals(listOf(true), page.failures)
        assertFalse(download.running)
    }

    @Test fun aLeftPageGetsNoMoreUpdates() {
        val page = FakePage(PhoneSetup.DOWNLOADING, PhoneSetup.READY)
        page.watch.refresh()
        page.watch.stop()
        page.runLater()
        assertEquals(listOf(PhoneSetup.DOWNLOADING), page.shown)
        assertTrue(page.pending.isEmpty())
    }

    @Test fun oneDownloadRunsAtATime() {
        var work: (() -> Unit)? = null
        var calls = 0
        val download = PhoneDownload(download = { calls++; true }, start = { work = it })
        assertTrue(download.start())
        assertFalse(download.start())
        work!!()
        assertEquals(1, calls)
        assertFalse(download.running)
        assertFalse(download.failed)
        assertTrue(download.start())
    }

    @Test fun theDownloadHoldsNoPage() {
        val held = PhoneDownload::class.java.declaredFields.map { it.type }
        assertFalse(held.any { Activity::class.java.isAssignableFrom(it) || View::class.java.isAssignableFrom(it) })
    }

    private class FakePage(
        vararg states: PhoneSetup,
        download: PhoneDownload = PhoneDownload(download = { error("The page must not start a download") }, start = { }),
    ) {
        private val queue = ArrayDeque(states.toList())
        val shown = mutableListOf<PhoneSetup>()
        val failures = mutableListOf<Boolean>()
        val pending = ArrayDeque<() -> Unit>()
        var downloads = 0
        val watch = PhoneSetupWatch(
            check = { queue.removeFirst() },
            download = download,
            later = { _, task -> pending.addLast(task) },
            shown = { setup, failed -> shown += setup; failures += failed },
        )

        fun runLater() = pending.removeFirst()()
    }
}
