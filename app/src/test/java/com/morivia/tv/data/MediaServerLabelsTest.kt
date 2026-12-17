package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaServerLabelsTest {
    @Test
    fun smallFilesAreShownInMegabytes() {
        assertNull(sizeLabel(0))
        assertEquals("1 MB", sizeLabel(20_000))
        assertEquals("48 MB", sizeLabel(48_700_000))
        assertEquals("1.5 GB", sizeLabel(1_500_000_000))
    }

    @Test
    fun pictureHeightBecomesAQualityTheSourceListReads() {
        assertNull(linesLabel(0))
        assertEquals("1080p", linesLabel(1080))
        assertEquals("1080p", linesLabel(1038))
        assertEquals("2160p", linesLabel(2160))
        assertEquals("720p", linesLabel(720))
        assertEquals("480p", linesLabel(480))
        assertEquals("1080p", Stream(addon = "", name = "Film", description = linesLabel(1080)!!, url = "u", externalUrl = null, ytId = null, infoHash = null, headers = emptyMap(), bingeGroup = null).quality)
    }
}
