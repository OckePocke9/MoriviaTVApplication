package com.morivia.tv.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneRowsTest {
    @Test
    fun showsTheNameAndTheHostOnly() {
        assertEquals("Films · example.com", shownName("Films", "https://www.example.com/abc123secret/manifest.json"))
        assertEquals("Films", shownName("Films", "not an address"))
    }

    @Test
    fun rowsComeBackByTheirOwnId() {
        val addresses = listOf("https://a.example/k1/manifest.json", "https://b.example/k2/manifest.json")
        val shown = rowIds(ROW_ADDON, addresses)
        val ids = shown.keys.toList()
        assertEquals(2, ids.size)
        assertEquals(addresses, shown.values.toList())
        ids.forEach { id -> assertTrue(id.startsWith(ROW_ADDON)); assertFalse(addresses.any { it.contains(id.removePrefix(ROW_ADDON)) }) }
        // Sent back in another order, each id still stands for its own address.
        assertEquals(addresses[1], fromRow(ids[1], ROW_ADDON, shown))
        assertEquals(addresses[0], fromRow(ids[0], ROW_ADDON, shown))
        // A place number or an id from another page stands for nothing.
        assertEquals("", fromRow(ROW_ADDON + "1", ROW_ADDON, shown))
        assertEquals("", fromRow(rowIds(ROW_ADDON, addresses).keys.first(), ROW_ADDON, shown))
        assertEquals("https://typed.example/manifest.json", fromRow("https://typed.example/manifest.json", ROW_ADDON, shown))
        // A send holding a row from another page is not taken at all, so nothing is removed by mistake.
        assertEquals(false, unknownRow(listOf(ids[1], "https://typed.example/manifest.json", ids[0]), ROW_ADDON, shown))
        assertEquals(true, unknownRow(listOf(ids[0], rowIds(ROW_ADDON, addresses).keys.first()), ROW_ADDON, shown))
        assertEquals(true, unknownRow(listOf(ROW_ADDON + "1"), ROW_ADDON, shown))
    }
}
