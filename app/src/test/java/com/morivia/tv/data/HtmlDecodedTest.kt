package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class HtmlDecodedTest {
    @Test
    fun turnsHtmlCodesIntoCharacters() {
        assertEquals("Tom & Jerry", "Tom &amp; Jerry".htmlDecoded())
        assertEquals("It's \"here\" – now", "It&#39;s &quot;here&quot; &ndash; now".htmlDecoded())
        assertEquals("é", "&#xE9;".htmlDecoded())
    }

    @Test
    fun leavesOtherTextAlone() {
        assertEquals("Fast & Furious", "Fast & Furious".htmlDecoded())
        assertEquals("&unknown; &#99999999;", "&unknown; &#99999999;".htmlDecoded())
        assertEquals("&amp;", "&amp;amp;".htmlDecoded())
    }
}
