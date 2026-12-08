package com.indi3d.tvremote.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IpValidationTest {
    @Test fun acceptsDottedQuadWithSurroundingSpaces() {
        assertTrue(isValidIpv4("192.168.1.20"))
        assertTrue(isValidIpv4(" 10.0.0.5 "))
    }

    @Test fun rejectsOutOfRangeAndMalformed() {
        assertFalse(isValidIpv4("256.1.1.1"))
        assertFalse(isValidIpv4("192.168.1"))
        assertFalse(isValidIpv4("tv.local"))
        assertFalse(isValidIpv4(""))
    }
}
