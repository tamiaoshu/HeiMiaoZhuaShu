package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test

class LanTests {
    @Test fun privateIpOnlyNoDnsOrLoopback() {
        listOf("0.0.0.0","127.0.0.1","192.168.0.300","172.32.0.1","10.0.1","example.com","::1","1.2.3.4").forEach {
            assertNull(LanClient.privateAddress(it))
        }
        val here = LanClient.privateAddress("192.168.0.8")!!
        assertTrue(LanClient.sameLan(here,24,LanClient.privateAddress("192.168.0.9")!!))
        listOf("192.168.0.0","192.168.0.8","192.168.0.255","192.168.1.9").forEach {
            assertFalse(LanClient.sameLan(here,24,LanClient.privateAddress(it)!!))
        }
    }

    @Test fun discoveryOnlyAcceptsCurrentQuery() {
        val request = LanClient.request()
        val reply = "LX-HOST1".toByteArray()+request.copyOfRange(8,24)+ByteArray(32)+"台式机".toByteArray()
        assertEquals("台式机",LanClient.parseReply(request,reply,"10.0.0.8")?.name)
        assertNull(LanClient.parseReply(LanClient.request(),reply,"10.0.0.8"))
        assertNull(LanClient.parseReply(request,reply.copyOf(56),"10.0.0.8"))
    }
}
