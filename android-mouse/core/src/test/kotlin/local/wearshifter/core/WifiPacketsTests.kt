package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test

class WifiPacketsTests {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val key = ByteArray(32) { it.toByte() }

    @Test fun packetsMatchMacAndRejectReplay() {
        val phone = WifiPackets(key)
        val mac = WifiPackets(key, phone = false)
        val input = hex("0201010500030000000101")
        val packet = phone.seal(input)
        assertArrayEquals(hex("000000010000000000000001a916c5cbcedde3dbea361ec38ac3f3dd6aed8693d65a99af7660ed"), packet)
        assertNull(phone.open(packet))
        assertNull(mac.open(packet.copyOf().apply { this[11] = 99 }))
        assertNull(WifiPackets(ByteArray(32), phone = false).open(packet))
        assertArrayEquals(input, mac.open(packet))
        assertNull(mac.open(packet))
        val ack = mac.seal(hex("03050000"))
        assertArrayEquals(hex("000000020000000000000001bdfd3fed6975d1d5bd0ac1a65cfd6a688301ca97"), ack)
        assertArrayEquals(hex("03050000"), phone.open(ack))
        val delayed = phone.seal(input)
        assertArrayEquals(input, mac.open(phone.seal(input)))
        assertNull(mac.open(delayed))
    }

    @Test fun wifiLeavesTextAndHandshakeOnBluetooth() {
        fun allowed(message: EventMessage) = WifiPackets.allows(ClassicFrame(ClassicWire.EVENT, EventPacket(42, 5, message).encoded()))
        assertFalse(allowed(VoiceWire.control(VoiceWire.SEND)))
        assertFalse(allowed(EventMessage.Control(ControlCommand.HELLO)))
        assertFalse(allowed(EventMessage.Control(ControlCommand.DISCONNECT)))
        assertTrue(allowed(EventMessage.Button(PointerButton.LEFT, ButtonPhase.UP)))
        assertTrue(allowed(EventMessage.Pointer(1f, 2f)))
        assertTrue(allowed(EventMessage.Scroll(5)))
        val offer = ClassicFrame(ClassicWire.WIFI, ByteArray(38))
        assertArrayEquals(offer.payload, ClassicDecoder().feed(offer.encoded()).single().payload)
        val hello = EventPacket(0x5752, 1, EventMessage.Control(ControlCommand.HELLO))
        assertTrue(ClassicWire.supportsWifi(hello, 0x41))
        assertFalse(ClassicWire.supportsWifi(hello, 0x40))
        assertFalse(ClassicWire.supportsWifi(hello.copy(sequence = 0x5753), 0x41))
    }

    @Test fun hidAccelerationNeedsExplicitPermissionAndAnIdleHandoff() {
        val hello = EventPacket(0x5751, 4, EventMessage.Control(ControlCommand.HELLO))
        val beat = hello.copy(sequence = 7, message = EventMessage.Control(ControlCommand.HEARTBEAT_ACTIVE))
        assertNull(HidPermission.fromReply(hello, 0, false))
        assertNull(HidPermission.fromReply(hello, 0x41, false))
        assertNull(HidPermission.fromReply(hello.copy(sequence = 0x5752), 0x42, false))
        assertNull(HidPermission.fromReply(beat, 0x42, false))
        assertNull(HidPermission.fromReply(beat.copy(message = VoiceWire.control(VoiceWire.SEND)), 0x42, true))
        val granted = HidPermission.fromReply(hello, 0x42, false)!!
        assertFalse(granted.routeToMac(accelerated = false, fastLink = false, busy = false))
        assertFalse(granted.routeToMac(accelerated = false, fastLink = true, busy = true))
        assertTrue(granted.routeToMac(accelerated = false, fastLink = true, busy = false))
        assertTrue(granted.routeToMac(accelerated = true, fastLink = true, busy = true))
        assertFalse(granted.routeToMac(accelerated = true, fastLink = false, busy = true))
        val revoked = HidPermission.fromReply(beat, 0x43, true)!!
        assertFalse(revoked.routeToMac(accelerated = true, fastLink = true, busy = true))
        assertFalse(HidPermission.UNKNOWN.routeToMac(false, true, false))
    }

    @Test fun preferUsbAndAllowWirelessOverride() {
        assertTrue(LinkPreference.AUTO.usesUsb(true))
        assertFalse(LinkPreference.AUTO.usesWifi(true))
        assertTrue(LinkPreference.AUTO.usesWifi(false))
        assertFalse(LinkPreference.WIFI.usesUsb(true))
        assertTrue(LinkPreference.WIFI.usesWifi(false))
        assertFalse(LinkPreference.BLUETOOTH.usesWifi(false))
        assertFalse(LinkPreference.BLUETOOTH.usesUsb(true))
    }
}
