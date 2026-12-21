package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test

class AimWireTests {
    @Test fun screenSizeAndResponseArePairedOnlyWithTheMatchingMacCursor() {
        val bytes=byteArrayOf(0,2,-128,7,56,4,0xaa.toByte())
        val metrics=AimMetrics.decode(bytes)!!
        assertEquals(AimMetrics(0x8200,1920,1080,1.0,1.0),metrics)
        assertNull(AimCursor.decode(bytes))
        val cursor=byteArrayOf(0,-126,0,0,0,-128,20)
        assertEquals(metrics,AimCursor.decode(cursor,metrics)!!.metrics)
        assertNull(AimCursor.decode(cursor,metrics.copy(screen=0x8100))!!.metrics)
        assertNull(AimMetrics.decode(cursor))
        assertNull(AimMetrics.decode(bytes.clone().apply { this[3]=0;this[2]=0 }))
        assertNull(AimMetrics.decode(bytes.clone().apply { this[6]=0xb4.toByte() }))
        assertEquals(metrics.copy(sensitivity=1.5,acceleration=0.0),
            AimMetrics.decode(bytes.clone().apply { this[6]=0xac.toByte() }))
    }

    @Test fun cursorAndScreenEdgesRequireValidPositionsAndDeliberateTravel() {
        val bytes=byteArrayOf(0,-126,0,0,0,-128,20)
        val cursor=AimCursor.decode(bytes)!!
        assertEquals(0x8200,cursor.screen)
        assertEquals(.5,cursor.point.y,.00001)
        assertEquals(2.0,cursor.deadzone,0.0)
        assertNull(AimCursor.decode(bytes.copyOf(6)))
        assertNull(AimCursor.decode(bytes.clone().apply {this[1]=0}))
        assertNull(AimCursor.decode(bytes.clone().apply {this[6]=99}))
        for (p in listOf(AimPoint(1.0,.5),AimPoint(1.03,.5),AimPoint(-.01,1.0),AimPoint(1.1,1.1))) {
            assertNull(AimEdge.beyond(p))
        }
        for ((edge,p) in listOf(AimEdge.LEFT to AimPoint(-.04,.5),AimEdge.RIGHT to AimPoint(1.04,.5),
            AimEdge.TOP to AimPoint(.5,-.04),AimEdge.BOTTOM to AimPoint(.5,1.04))) {
            assertEquals(edge,AimEdge.beyond(p))
            val frame=AimFrame.point(0x8123,p.bounded()).copy(edge=edge)
            val packet=EventPacket(5,10,EventMessage.Aim(frame))
            assertEquals(packet,EventPacket.decode(packet.encoded()))
            assertNull(EventPacket.decode(packet.encoded().apply { this[12]=43; this[14]=43 }))
        }
    }

    @Test fun screenCoordinatesMatchMacFormatAndOnlyPointsUseWifi() {
        val point=AimFrame.point(0x8123,AimPoint(.5,1.0))
        val packet=EventPacket(5,10,EventMessage.Aim(point))
        val bytes=byteArrayOf(1,8,5,0,10,0,0,0,0,0,0x23,-127,0,-128,-1,-1)
        assertArrayEquals(bytes,packet.encoded())
        assertEquals(packet,EventPacket.decode(bytes))
        assertFalse(packet.requiresResponse)
        assertTrue(WifiPackets.allows(ClassicFrame(2,bytes)))
        for (step in AimStep.entries.filterNot { it.streamsPosition }) {
            val cmd=packet.copy(message=EventMessage.Aim(AimFrame(if (step==AimStep.DISPLAYS) 0 else 0x8123,step)))
            assertTrue(cmd.requiresResponse)
            assertEquals(cmd,EventPacket.decode(cmd.encoded()))
            assertFalse(WifiPackets.allows(ClassicFrame(2,cmd.encoded())))
        }
        assertNull(EventPacket.decode(bytes.copyOf().apply { this[8]=22 }))
        assertNull(EventPacket.decode(bytes.copyOf().apply { this[11]=0 }))
        assertNull(AimDisplay.notice(0x5752,0x49))
        assertEquals(AimDisplay(0x8123,false),AimDisplay.notice(0x8123,0x49))
    }

    @Test fun previewHasOwnTargetProgressAndNeverOutlivesTheGuide() {
        val q=EventOutbox()
        for (i in 1..5) {
            val f=AimFrame.preview(0x8123,AimPoint(.5,1.0),i,17)
            q.aimAt(f)
            val e=q.next(0)!!
            assertFalse(e.requiresResponse)
            assertEquals(e,EventPacket.decode(e.encoded()))
            assertTrue(WifiPackets.allows(ClassicFrame(2,e.encoded())))
            assertEquals(10,e.encoded()[8].toInt())
            assertEquals((i shl 5)+17,e.encoded()[9].toInt() and 255)
            assertNull(EventPacket.decode(e.encoded().apply { this[9]=63 }))
        }
        val hide=EventMessage.Aim(AimFrame(0x8123,AimStep.HIDE))
        q.enqueue(hide)
        val done=q.next(0)!!
        assertEquals(hide,done.message)
        q.committed(done)
        assertNull(q.next(0))
    }

    @Test fun latestPositionWinsWithoutReorderingClicksAndStopDiscardsPendingAim() {
        val q=EventOutbox()
        val down=EventMessage.Button(PointerButton.LEFT,ButtonPhase.DOWN)
        val up=down.copy(phase=ButtonPhase.UP)
        fun aim(x:Int)=AimFrame(0x8123,AimStep.POINT,x=x)
        repeat(100){q.aimAt(aim(it))}
        assertTrue(q.enqueue(down))
        q.aimAt(aim(100));q.aimAt(aim(101));q.enqueue(up);q.aimAt(aim(102))
        for (expected in listOf(EventMessage.Aim(aim(99)),down,EventMessage.Aim(aim(101)),up)) {
            val packet=q.next(1)!!
            assertEquals(expected,packet.message)
            q.committed(packet)
        }
        q.safetyStop(ControlCommand.PAUSE)
        q.committed(q.next(2)!!)
        assertNull(q.next(3))
    }
}
