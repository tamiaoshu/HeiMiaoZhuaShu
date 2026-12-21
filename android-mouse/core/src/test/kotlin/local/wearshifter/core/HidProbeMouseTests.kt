package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test

class HidProbeMouseTests {
    @Test fun descriptorIsOnlyMouseAndItsInputLengthMatchesEncodedReport() {
        val bytes = HidProbeMouse.descriptor.map { it.toInt() and 255 }
        var offset = 0; var size = 0; var count = 0; var bits = 0; var id = 0
        val pages = mutableSetOf<Int>(); val inputs = mutableListOf<Pair<Int, Int>>()
        while (offset < bytes.size) {
            val prefix = bytes[offset++]; val length = when (prefix and 3) { 3 -> 4; else -> prefix and 3 }
            var value = 0
            repeat(length) { value = value or (bytes[offset++] shl (it * 8)) }
            when (prefix and 0xFC) {
                0x04 -> pages += value
                0x74 -> size = value
                0x94 -> count = value
                0x84 -> id = value
                0x80 -> { bits += size * count; inputs += Pair(size * count, value) }
            }
        }
        assertEquals(setOf(1, 9), pages) // 无Keyboard(7)/Consumer(12)
        assertEquals(HidProbeMouse.REPORT_ID, id)
        assertEquals(listOf(Pair(3, 2), Pair(5, 3), Pair(32, 6)), inputs)
        assertEquals(HidProbeMouse.report().size * 8, bits)
    }
    @Test fun reportEncodesSigned16LittleEndianWithoutReportIdOrButtonDown() {
        assertArrayEquals(byteArrayOf(0, 80, 0, 0, 0), HidProbeMouse.report(80))
        assertArrayEquals(byteArrayOf(0, -1, 127, 1, -128), HidProbeMouse.report(32767, -32767))
        assertArrayEquals(byteArrayOf(0, -80, -1, 0, 0), HidProbeMouse.report(-80))
        assertArrayEquals(ByteArray(5), HidProbeMouse.report())
        try { HidProbeMouse.report(32768); fail("应拒绝越界") } catch (_: IllegalArgumentException) { }
    }
    @Test fun bootMouseUsesThreeBytesAndClampsItsSigned8Range() {
        assertArrayEquals(byteArrayOf(0, 127, -127), HidProbeMouse.report(1000, -1000, boot = true))
        assertArrayEquals(ByteArray(3), HidProbeMouse.report(boot = true))
    }
}
