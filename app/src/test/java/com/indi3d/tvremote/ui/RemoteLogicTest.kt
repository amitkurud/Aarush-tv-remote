package com.indi3d.tvremote.ui

import com.indi3d.tvremote.protocol.Direction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteLogicTest {
    @Test fun backoff_doublesFromOneSecondAndCapsAtEight() {
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 8000L, 8000L), (0..5).map { Backoff.delayMs(it) })
    }

    @Test fun tap_sendsShort() = runTest {
        val sent = mutableListOf<Pair<Int, Direction>>()
        val hold = HoldKeyController(backgroundScope) { k, d -> sent += k to d }
        hold.press(19); advanceTimeBy(100); hold.release(19); runCurrent()
        assertEquals(listOf(19 to Direction.SHORT), sent)
    }

    @Test fun hold_sendsStartLongThenEndLongOnRelease() = runTest {
        val sent = mutableListOf<Pair<Int, Direction>>()
        val hold = HoldKeyController(backgroundScope) { k, d -> sent += k to d }
        hold.press(23); advanceTimeBy(401); runCurrent()
        assertEquals(listOf(23 to Direction.START_LONG), sent)
        hold.release(23); runCurrent()
        assertEquals(listOf(23 to Direction.START_LONG, 23 to Direction.END_LONG), sent)
    }

    @Test fun cancelAll_endsAnActiveHold() = runTest {
        val sent = mutableListOf<Pair<Int, Direction>>()
        val hold = HoldKeyController(backgroundScope) { k, d -> sent += k to d }
        hold.press(20); advanceTimeBy(500); runCurrent()
        hold.cancelAll(); runCurrent()
        assertEquals(listOf(20 to Direction.START_LONG, 20 to Direction.END_LONG), sent)
        hold.release(20); runCurrent()
        assertEquals(2, sent.size)
    }

    @Test fun cancelAll_beforeLongThreshold_sendsNothing() = runTest {
        val sent = mutableListOf<Pair<Int, Direction>>()
        val hold = HoldKeyController(backgroundScope) { k, d -> sent += k to d }
        hold.press(21); advanceTimeBy(100); hold.cancelAll(); advanceTimeBy(1000); runCurrent()
        assertEquals(emptyList<Pair<Int, Direction>>(), sent)
    }

    @Test fun pressingSecondKey_endsTheFirstHold() = runTest {
        val sent = mutableListOf<Pair<Int, Direction>>()
        val hold = HoldKeyController(backgroundScope) { k, d -> sent += k to d }
        hold.press(19); advanceTimeBy(500); runCurrent()
        hold.press(20); runCurrent()
        assertEquals(listOf(19 to Direction.START_LONG, 19 to Direction.END_LONG), sent)
    }
}
