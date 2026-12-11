package com.courtcommander.app

import org.junit.Assert.assertEquals
import org.junit.Test

class RankAddressesTest {
    @Test
    fun hotspotComesFirstAndMobileDataIsDropped() {
        val found = listOf(
            "rmnet_data1" to "100.82.14.7",
            "v4-rmnet_data1" to "192.0.0.4",
            "swlan0" to "10.143.22.181",
            "dummy0" to "192.168.250.1",
        )
        assertEquals(listOf("10.143.22.181"), rankAddresses(found))
    }

    @Test
    fun wifiBeforeOtherPrivateAddressesAndUnknownKeptLast() {
        val found = listOf(
            "something0" to "172.20.1.4",
            "odd0" to "100.64.0.9",
            "wlan0" to "192.168.1.23",
        )
        assertEquals(listOf("192.168.1.23", "172.20.1.4", "100.64.0.9"), rankAddresses(found))
    }
}
