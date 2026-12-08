package com.indi3d.tvremote.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ReconcileHostsTest {
    @Test fun savedTvFollowsItsNewAddress() {
        val saved = listOf(SavedTv("Aarush", "192.168.1.50", paired = true))
        val found = listOf(DiscoveredTv("Aarush", "192.168.1.77"))
        assertEquals(listOf(HostChange(old = "192.168.1.50", updated = SavedTv("Aarush", "192.168.1.77", true))),
            reconcileHosts(saved, found))
    }

    @Test fun noChangeWhenAddressIsTheSame() {
        val saved = listOf(SavedTv("Aarush", "192.168.1.50", true))
        assertEquals(emptyList<HostChange>(), reconcileHosts(saved, listOf(DiscoveredTv("Aarush", "192.168.1.50"))))
    }

    @Test fun ambiguousNamesAreLeftAlone() {
        val saved = listOf(SavedTv("TV", "10.0.0.1", true))
        val found = listOf(DiscoveredTv("TV", "10.0.0.2"), DiscoveredTv("TV", "10.0.0.3"))
        assertEquals(emptyList<HostChange>(), reconcileHosts(saved, found))
    }

    @Test fun newAddressAlreadySavedIsLeftAlone() {
        val saved = listOf(SavedTv("Aarush", "10.0.0.1", true), SavedTv("Other", "10.0.0.2", true))
        assertEquals(emptyList<HostChange>(), reconcileHosts(saved, listOf(DiscoveredTv("Aarush", "10.0.0.2"))))
    }
}
