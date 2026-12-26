package com.morivia.tv.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveDataCopyTest {
    @Test fun theSourcesEntryIsCopiedAsItIs() {
        val saved = JSONObject().put("sources", org.json.JSONArray().put(JSONObject().put("name", "A"))).put("favourites", org.json.JSONArray().put("c1"))
        assertEquals(saved.toString(), liveCopyOf(saved.toString()))
    }

    @Test fun aSourceWithoutAnEntryGivesAnEmptyOne() = assertEquals("{}", liveCopyOf(null))

    @Test fun aBrokenEntryGivesAnEmptyOne() = assertEquals("{}", liveCopyOf("not json"))

    @Test fun theEntryIsKeptUnderTheTargetsOwnKey() = assertEquals("live_b", liveKey("b"))
}
