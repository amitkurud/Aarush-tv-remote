package com.indi3d.tvremote.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SavedTvCodecTest {
    @Test fun roundTrip_keepsAllFields() {
        val tvs = listOf(SavedTv("Living Room", "192.168.1.20", paired = true), SavedTv("Aarush", "10.0.0.5", paired = false))
        assertEquals(tvs, SavedTvCodec.decode(SavedTvCodec.encode(tvs)))
    }

    @Test fun names_withTabsAndNewlines_areFlattened() {
        val decoded = SavedTvCodec.decode(SavedTvCodec.encode(listOf(SavedTv("Bad\tName\nHere", "1.2.3.4", true))))
        assertEquals(listOf(SavedTv("Bad Name Here", "1.2.3.4", true)), decoded)
    }

    @Test fun decode_ignoresEmptyAndMalformedInput() {
        assertEquals(emptyList<SavedTv>(), SavedTvCodec.decode(""))
        assertEquals(emptyList<SavedTv>(), SavedTvCodec.decode("garbage-without-fields"))
    }
}
