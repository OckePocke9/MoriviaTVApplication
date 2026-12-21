package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Build 376: the first-time setup only asks Essential or Advanced; what it no longer asks keeps these defaults. */
class SetupDefaultsTest {
    @Test fun subtitlesAndSoundStartInEnglish() = assertEquals("en", ProfileSettings.LANGUAGE_DEFAULT)

    @Test fun sourceListShownUntilChanged() = assertEquals("manual", ProfileSettings.AUTOPLAY_MANUAL)

    @Test fun bothChoicesAreKnownModes() {
        assertEquals("essential", ExperienceStore.ESSENTIAL)
        assertEquals("advanced", ExperienceStore.ADVANCED)
    }
}
