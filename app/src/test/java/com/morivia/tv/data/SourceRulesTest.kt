package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceRulesTest {
    private fun stream(name: String, description: String) =
        Stream("Torrentio", name, description, null, null, null, null, emptyMap(), null)

    private val remux = stream("[TB+] Torrentio\n4k DV HDR", "Movie.2026.2160p.BluRay.REMUX.DV.HDR.TrueHD.Atmos.7.1.HEVC-FraMeSToR\n💾 58.2 GB")
    private val web = stream("Torrentio\n1080p", "Movie.2026.1080p.WEB-DL.DDP5.1.H.264-FLUX\n💾 6.1 GB")
    private val cam = stream("Torrentio\n720p", "Movie.2026.720p.HDCAM.x264-GRP\n💾 1.2 GB")
    private val swedish = stream("Torrentio\n1080p", "Movie.2026.1080p.WEBRip.x265.SWEDISH-GRP\n💾 2.0 GB")

    @Test
    fun readsTheRelease() {
        val r = remux.release
        assertEquals("2160p", r.resolution)
        assertEquals("BluRay REMUX", r.quality)
        assertTrue("DV" in r.visual && "HDR" in r.visual)
        assertTrue("TrueHD" in r.audio || "Atmos" in r.audio)
        assertTrue("7.1" in r.channels)
        assertEquals("HEVC", r.encode)
        assertEquals("framestor", r.group)

        val w = web.release
        assertEquals("1080p", w.resolution)
        assertEquals("WEB-DL", w.quality)
        assertTrue("DD+" in w.audio)
        assertEquals(setOf("5.1"), w.channels)
        assertEquals("AVC", w.encode)
        assertEquals("flux", w.group)

        assertEquals("CAM", cam.release.quality)
    }

    @Test
    fun hidesAndRequires() {
        val hideCam = SourceRules().withPick(ReleasePart.Quality, Pick(excluded = setOf("CAM")))
        assertFalse(hideCam.allows(cam))
        assertTrue(hideCam.allows(web))

        val only4k = SourceRules().withPick(ReleasePart.Resolution, Pick(required = setOf("2160p")))
        assertTrue(only4k.allows(remux))
        assertFalse(only4k.allows(web))

        val hideGroup = SourceRules().withPick(ReleasePart.Group, Pick(excluded = setOf("flux")))
        assertFalse(hideGroup.allows(web))
        assertTrue(hideGroup.allows(remux))
    }

    @Test
    fun languageOnlyJudgesSourcesThatNameOne() {
        val onlySwedish = SourceRules().withPick(ReleasePart.Language, Pick(required = setOf("sv")))
        assertTrue(onlySwedish.allows(swedish))
        assertTrue(onlySwedish.allows(web))
        val hideSwedish = SourceRules().withPick(ReleasePart.Language, Pick(excluded = setOf("sv")))
        assertFalse(hideSwedish.allows(swedish))
        assertTrue(hideSwedish.allows(web))
    }

    @Test
    fun sizeLimits() {
        assertFalse(SourceRules(maxGb = 20).allows(remux))
        assertFalse(SourceRules(minGb = 2).allows(cam))
        assertTrue(SourceRules(maxGb = 20, minGb = 2).allows(web))
    }

    @Test
    fun preferredSortsFirstAndLimitsKeepOrder() {
        val rules = SourceRules().withPick(ReleasePart.Resolution, Pick(preferred = setOf("1080p")))
        val sorted = rules.sorted(listOf(remux, cam, web, swedish)) { it }
        assertEquals(listOf(web, swedish, remux, cam), sorted)

        val perRes = SourceRules(perResolution = 1).limited(sorted) { it }
        assertEquals(listOf(web, remux, cam), perRes)
        assertEquals(listOf(web, swedish), SourceRules(maxResults = 2).limited(sorted) { it })
    }

    @Test
    fun templatesFillAndCloseGaps() {
        val rules = SourceRules(nameTemplate = "{resolution} {quality} {visual}", detailsTemplate = "{audio} · {encode} · {group}")
        assertEquals("1080p WEB-DL", rules.nameOf(web))
        assertTrue(rules.detailsOf(web)!!.startsWith("DD+"))
        assertEquals(null, SourceRules().nameOf(web))
    }
}
