package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceRegistrationTest {
    @Test fun configuredNameWins() = assertEquals("Living room", DeviceRegistration.deviceName(" Living room ", "Google", "Chromecast"))
    @Test fun makerAndModel() = assertEquals("Google Chromecast", DeviceRegistration.deviceName(null, "Google", "Chromecast"))
    @Test fun makerNotTwice() = assertEquals("Xiaomi MiBox", DeviceRegistration.deviceName("", "xiaomi", "Xiaomi MiBox"))
    @Test fun noModel() = assertEquals("Android TV", DeviceRegistration.deviceName(null, "Acme", " "))
    @Test fun longNameCut() = assertEquals(160, DeviceRegistration.deviceName("x".repeat(300), "", "").length)
}
