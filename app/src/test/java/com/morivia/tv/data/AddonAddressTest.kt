package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AddonAddressTest {
    @Test
    fun configurePageGivesTheAddon() {
        assertEquals("https://example.com/a=1%7Cb=2/manifest.json", AddonStore.normalize("https://example.com/a=1%7Cb=2/configure"))
        assertEquals("https://example.com/manifest.json", AddonStore.normalize("https://example.com/configure/"))
    }

    @Test
    fun plainAddresses() {
        assertEquals("https://example.com/manifest.json", AddonStore.normalize("example.com"))
        assertEquals("https://example.com/manifest.json", AddonStore.normalize("stremio://example.com/manifest.json"))
    }
}
