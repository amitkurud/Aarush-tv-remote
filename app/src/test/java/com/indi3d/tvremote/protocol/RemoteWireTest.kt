package com.indi3d.tvremote.protocol

import com.indi3d.tvremote.proto.Remote.RemoteMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wire-level checks against field numbers from androidtvremote2's remotemessage.proto. */
class RemoteWireTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test fun setVolumeLevel_isField50() {
        // field 50, wire type 2 → tag 402 = 0x92 0x03; payload: volume_level(7)=12 → 0x38 0x0C
        val msg = RemoteMessage.parseFrom(bytes(0x92, 0x03, 0x02, 0x38, 0x0C))
        assertTrue(msg.hasRemoteSetVolumeLevel())
        assertEquals(12, msg.remoteSetVolumeLevel.volumeLevel)
    }

    @Test fun imeKeyInject_isField20WithCounters() {
        // field 20 (0xA2 0x01): app_info(1){counter(1)=5}, text_field_status(2){counter_field(1)=7, value(2)="ab"}
        val inner = bytes(0x0A, 0x02, 0x08, 0x05, 0x12, 0x06, 0x08, 0x07, 0x12, 0x02, 'a'.code, 'b'.code)
        val msg = RemoteMessage.parseFrom(bytes(0xA2, 0x01, inner.size) + inner)
        assertTrue(msg.hasRemoteImeKeyInject())
        assertEquals(5, msg.remoteImeKeyInject.appInfo.counter)
        assertEquals(7, msg.remoteImeKeyInject.textFieldStatus.counterField)
        assertEquals("ab", msg.remoteImeKeyInject.textFieldStatus.value)
    }

    @Test fun imeShowRequest_isField22() {
        val msg = RemoteMessage.parseFrom(bytes(0xB2, 0x01, 0x04, 0x12, 0x02, 0x08, 0x03))
        assertTrue(msg.hasRemoteImeShowRequest())
        assertEquals(3, msg.remoteImeShowRequest.remoteTextFieldStatus.counterField)
    }
}
