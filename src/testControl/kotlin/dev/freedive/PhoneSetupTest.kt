package dev.freedive

import com.google.mlkit.genai.common.FeatureStatus
import org.junit.Assert.assertEquals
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
}
