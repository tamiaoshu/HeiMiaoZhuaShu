package local.wearshifter.core
import org.junit.Assert.*
import org.junit.Test
class ClassicFrameTests {
    @Test fun windowsIdentificationLeavesHelloPending() {
        val hello = EventPacket(ClassicWire.WIFI_HELLO_SEQUENCE, 0, EventMessage.Control(ControlCommand.HELLO))
        assertTrue(ClassicWire.windowsMarker(hello, 0x5757, 0x57))
        assertFalse(ClassicWire.windowsMarker(hello, hello.sequence, 0x41))
        assertFalse(ClassicWire.windowsMarker(hello.copy(message = EventMessage.Control(ControlCommand.RESUME)), 0x5757, 0x57))
        assertTrue(ClassicWire.supportsWifi(hello, 0x41))
        assertTrue(VoiceWire.rejectionHint(6, true)!!.contains("Windows"))
        assertTrue(VoiceWire.rejectionHint(7, false)!!.contains("Mac"))
    }

    @Test fun selectedComputerNeverFallsThroughToAnotherReceiver() {
        val bonded = setOf("windows", "mac")
        assertEquals("windows", ClassicWire.computerAddress("windows", bonded, "other", "mac"))
        assertNull(ClassicWire.computerAddress("windows", setOf("mac"), "other", "mac"))
        assertEquals("other", ClassicWire.computerAddress(null, bonded, "other", "mac"))
        assertEquals("mac", ClassicWire.computerAddress(null, bonded, null, "mac"))
    }

    @Test fun onlyExtendedHelloPermitsCableFrames() {
        val queue = EventOutbox()
        queue.reset(ClassicWire.HELLO_SEQUENCE)
        queue.safetyStop(ControlCommand.HELLO)
        val hello = queue.next(12)!!
        assertEquals(0x5753, hello.sequence)
        assertTrue(ClassicWire.supportsExtensions(hello, 0x40))
        assertFalse(ClassicWire.supportsExtensions(hello, 0))
        assertFalse(ClassicWire.supportsExtensions(hello, 1))
        assertFalse(ClassicWire.supportsExtensions(hello.copy(sequence = 0), 0x40))
        assertFalse(ClassicWire.supportsExtensions(hello.copy(message = EventMessage.Control(ControlCommand.PAUSE)), 0x40))
        queue.committed(hello)
        queue.safetyStop(ControlCommand.PAUSE)
        assertEquals(0x5754, queue.next(13)!!.sequence)
        val request = ClassicFrame(ClassicWire.CABLE, ByteArray(32) { it.toByte() })
        assertArrayEquals(request.payload, ClassicDecoder().feed(request.encoded()).single().payload)
        assertThrows(IllegalArgumentException::class.java) { ClassicFrame(ClassicWire.CABLE, ByteArray(31)).encoded() }
    }
    private fun hex(s:String)=s.chunked(2).map{it.toInt(16).toByte()}.toByteArray()
    private fun vectors()=javaClass.getResourceAsStream("/classic-vectors.tsv")!!.bufferedReader().readLines().filter{it.isNotBlank()&&!it.startsWith("#")}.map{it.split('\t')}
    @Test fun bothLanguagesUseTheSameByteVectors(){for(c in vectors()){val f=ClassicFrame(c[1].toInt(),hex(c[2]));assertArrayEquals(c[0],hex(c[3]),f.encoded());val d=ClassicDecoder().feed(hex(c[3])).single();assertEquals(f.kind,d.kind);assertArrayEquals(f.payload,d.payload)}}
    @Test fun anySingleByteSplitAndCoalescedFramesAreDecodedInOrder(){val data=vectors().flatMap{hex(it[3]).toList()}.toByteArray();val decoder=ClassicDecoder();val frames=data.flatMap{decoder.feed(byteArrayOf(it))};assertEquals(listOf(1,2,3,3),frames.map{it.kind});assertEquals(4,ClassicDecoder().feed(data).size)}
    @Test fun resetDropsPartialOldConnection(){val d=ClassicDecoder();assertTrue(d.feed(hex("0a00020103")).isEmpty());d.reset();assertEquals(3,d.feed(hex("0400030a0000")).single().kind)}
    @Test fun invalidLengthKindAndAckSizeFailClosed(){for(s in listOf("0000","4100","0200ff00","0300030000")){try{ClassicDecoder().feed(hex(s));fail(s)}catch(_:IllegalArgumentException){}}}
}
