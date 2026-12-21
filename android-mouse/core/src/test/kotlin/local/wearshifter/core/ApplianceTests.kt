package local.wearshifter.core

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Test

class ApplianceTests {
    private val root=File("../app/src/main/assets/infrared")
    private val profiles=File(root,"profiles.tsv").useLines { IrProfile.catalog(it) }

    private fun RandomAccessFile.readProfile(p:IrProfile):IrRemote {
        seek(p.offset.toLong())
        return IrRemote.decode(p,ByteArray(p.size).also(::readFully))
    }

    @Test fun everyOfflineProfileHasValidTimingsAndAtLeastOneTest() {
        assertEquals(profiles.size,profiles.distinctBy { it.id }.size)
        val unique=profiles.distinctBy { it.offset }
        assertTrue(unique.size>3000)
        RandomAccessFile(File(root,"commands.irpack"),"r").use { file ->
            for (p in unique) {
                try {
                    val remote=file.readProfile(p)
                    assertTrue(remote.command(remote.initial,remote.probe)!!.signals.isNotEmpty())
                    if(remote.climate) {
                        assertNotNull(remote.command(remote.initial,"off"))
                        assertTrue(remote.points.all { it.temperature.isFinite() && it.temperature>=0 })
                    }
                } catch(e:Exception) { throw AssertionError(p.id,e) }
            }
        }
    }

    @Test fun actualApplianceFamiliesAndAcState() {
        RandomAccessFile(File(root,"commands.irpack"),"r").use { file ->
            for((type,brand) in listOf("ac" to "gree","ac" to "midea","projector" to "epson","streaming" to "apple","tv" to "hisense","fan" to "midea")) {
                val profile=profiles.first { it.type==type && it.brandKey==brand }
                val remote=file.readProfile(profile)
                val first=remote.command(remote.initial,remote.probe)!!
                if (remote.climate) {
                    assertTrue(first.setting.power)
                    val higher=remote.command(first.setting,"plus")!!
                    assertTrue(remote.point(higher.setting)!!.temperature>remote.point(first.setting)!!.temperature)
                    val off=remote.command(higher.setting,"off")!!
                    assertFalse(off.setting.power)
                    assertEquals(higher.setting.key,off.setting.key)
                } else assertNull(remote.command(remote.initial,"not-a-key"))
            }
        }
    }

    @Test fun prefixedClimateKeysKeepTemperatureAndFanSeparateFromSwing() {
        RandomAccessFile(File(root,"commands.irpack"),"r").use { file ->
            val toshiba=file.readProfile(profiles.first { it.id=="smartir:1265" })
            val fan=toshiba.points.filter { it.mode=="fan_only" }
            assertTrue(fan.any { it.fan=="quiet" } && fan.any { it.fan=="high" })
            assertTrue(fan.all { it.swing.isEmpty() })
            val zephir=file.readProfile(profiles.first { it.id=="smartir:3380" })
            val heat=zephir.points.first { it.mode=="heat" && it.temperature==26.0 && it.fan=="auto" }
            val next=zephir.command(IrSetting(heat.key,true),"plus")!!
            assertEquals(27.0,zephir.point(next.setting)!!.temperature,0.0)
            assertEquals("",zephir.point(next.setting)!!.swing)
        }
    }

    @Test fun filterByBrandOrModelAndAvoidDuplicateTrials() {
        val brands=IrBrands(profiles.filter { it.type=="ac" })
        val gree=brands.filter("格力").single()
        assertEquals(gree,brands.filter("GrEe").single())
        assertTrue(brands.filter("GWH-12").any { it.first().brandKey=="gree" })
        assertEquals(gree.size,gree.distinctBy { it.offset }.size)
        assertEquals(brands.all.size,brands.all.distinctBy { it.offset }.size)
        assertTrue(brands.filter("并不存在的牌子").isEmpty())
    }

    @Test fun photoOrBrandCanSuggestSkyworthWithoutMixingInTelevisions() {
        val brands=IrBrands(profiles.filter { it.type=="ac" })
        val direct=brands.filter("创维").single()
        assertEquals(3,direct.size)
        assertEquals(direct,brands.filter("Skyworth").single())
        assertEquals(direct,brands.filter("7405").single())
        assertEquals(direct,brands.fromPhoto("相似设备\n创维空调遥控器\nID:7405",true).single())
        assertEquals(direct,brands.fromPhoto("模式 制热 风速",true).single())
        assertEquals("gree",brands.fromPhoto("GREE",true).single().first().brandKey)
        assertTrue(brands.fromPhoto("模式 制冷 26°C",false).isEmpty())
        assertFalse(RemoteLayout.resemblesSkyworth(125,200,IntArray(25000) { 0xffefa30a.toInt() }))
        assertTrue(IrBrands(profiles.filter { it.type=="tv" }).filter("创维").single().size>50)
    }
    @Test fun skyworthKeepsExistingRemoteButRebuildsChecksumAfterEachKey() {
        fun frame(change:IrChange):List<Int> {
            val p=change.signals.single().pattern
            assertTrue(p.size in 115..116)
            val b=List(7) { byte -> (0..7).sumOf { bit ->
                if(p[3+16*byte+bit*2]>800) 1 shl bit else 0
            } }
            assertEquals(listOf(0xd3,0x11),b.take(2))
            assertEquals(((127-b.take(6).sum()) and 255) xor 44,b[6])
            return b
        }
        RandomAccessFile(File(root,"commands.irpack"),"r").use { file ->
            for (id in listOf("irext:创维:new_ac_4585","ac56:rd1a1","ac56:3160")) {
                val r=file.readProfile(profiles.first { it.id==id })
                for(p in r.points) {
                    val s=IrSetting(p.key,true)
                    val b=frame(r.command(s,"on")!!)
                    assertEquals(8,b[2] and 8)
                    if (p.temperature>0) assertEquals(p.temperature.toInt(),16+(b[3] and 15))
                    assertEquals(0,frame(r.command(s,"off")!!)[2] and 8)
                }
                if(id!="ac56:3160") {
                    val s=IrSetting("cool|26|auto|fixed",true)
                    val on=frame(r.command(s,"on")!!)
                    val plus=frame(r.command(s,"plus")!!)
                    assertNotEquals(on[6],plus[6])
                    assertEquals(11,plus[3])
                    assertEquals(0,on[4] and 1)
                    assertEquals(1,frame(r.command(s,"swing")!!)[4] and 1)
                    if(id=="ac56:rd1a1") assertEquals(listOf(211,17,12,9,0,20,94),
                        frame(r.command(IrSetting("heat|25|auto|fixed"),"on")!!))
                }
            }
        }
    }

    @Test fun invalidOrOversizePulseIsRejectedBeforeSending() {
        for (values in listOf(intArrayOf(), intArrayOf(0,100), intArrayOf(-5,40), intArrayOf(1_000_000,1_000_000))) {
            assertTrue(runCatching { IrPulse(38000,values) }.isFailure)
        }
    }
}
