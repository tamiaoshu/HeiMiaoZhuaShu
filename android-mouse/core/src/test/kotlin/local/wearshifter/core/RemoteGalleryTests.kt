package local.wearshifter.core

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class RemoteGalleryTests {
    private val dir=File("../app/src/main/assets/infrared")
    private val more=File(dir,"vision/remotes.tsv").useLines { IrProfile.catalog(it) }
    private val profiles=File(dir,"profiles.tsv").useLines { IrProfile.catalog(it) }+more
    private val pics=File(dir,"vision/references.tsv").useLines {
        RemoteSample.catalog(it,File(dir,"vision/embeddings.bin").readBytes())
    }

    @Test fun indexedPhotosHaveValidLinksAndCommands() {
        val catalog=RemoteGallery(profiles,pics)
        assertEquals(profiles.size,catalog.profiles.size)
        assertEquals(pics.size,pics.distinctBy { it.file }.size)
        assertTrue(pics.size>=395)
        assertTrue(pics.all { it.vector.size==1024 && it.density>0 })
        for(s in pics.filter { it.profileId.isNotBlank() }) {
            assertEquals(s.type,catalog.profiles.getValue(s.profileId).type)
            assertEquals(s.profileId,catalog.options(s).first().id)
        }
        val pack=File(dir,"vision/remotes.irpack").readBytes()
        for(p in more) {
            assertTrue(p.codeLocation<0)
            val remote=IrRemote.decode(p,pack.copyOfRange(p.offset,p.offset+p.size))
            assertTrue(p.id,remote.command(remote.initial,remote.probe)!!.signals.isNotEmpty())
            if(remote.climate) assertNotNull(remote.command(remote.initial,"off"))
        }
    }

    @Test fun differentCategoriesCanBeMatchedWithoutReadableText() {
        val g=RemoteGallery(profiles,pics)
        for (s in pics.filter { it.profileId.isNotBlank() }) {
            assertEquals(s.file,s.profileId,g.recognize("",false,s.vector,null).first().options.first().id)
        }
        assertTrue(g.recognize("",false,ByteArray(1024),null).isEmpty())
        val tv=pics.first { it.model=="AKB73715601" }
        assertTrue(g.recognize("",false,tv.vector,"ac").all { it.options.all { p -> p.type=="ac" } })
    }

    @Test fun modelAndSkyworthLayoutStillWorkWhenPhotoIsUnavailable() {
        val g=RemoteGallery(profiles,pics)
        val none=ByteArray(0)
        assertEquals("irext:创维:new_ac_4585",g.recognize("创维空调遥控器 ID:7405",false,none,null).first().options.first().id)
        assertEquals("skyworth",g.recognize("",true,none,null).first().options.first().brandKey)
        val lg=g.recognize("LG AKB 73715601",false,none,null).first()
        assertEquals("AKB73715601",lg.sample?.model)
        assertEquals("tv",lg.options.first().type)
        assertTrue(g.recognize("ID:7405",false,none,"tv").isEmpty())
    }

    @Test fun singleAndBulkImportRankTheSameTelevisionFirstUntilTheUserConfirmsAnother() {
        val g=RemoteGallery(profiles,pics)
        val lg=pics.first { it.model=="AKB73715601" }
        val first=g.recognize("LG",false,lg.vector,null).first().options.first()
        val pending=lg.copy(profileId="",personal=true,suggestedId=first.id)
        assertEquals(lg.profileId,g.options(pending).first().id)
        assertTrue(pending.profileId.isEmpty())
        val confirmed=g.options(pending)[1]
        assertEquals(confirmed.id,g.options(pending.copy(profileId=confirmed.id)).first().id)
        assertNull(g.preferred(pending.copy(type="ac")))
    }

    @Test fun personalSampleIsOnlyBoundToAnExplicitlyConfirmedProfile() {
        val original=pics.first { it.model=="AKB73715601" }
        val learned=original.copy(file="personal.jpg",personal=true,brand="Gree",type="ac",
            profileId=profiles.first { it.type=="ac" && it.brandKey=="gree" }.id,model="已确认")
        val g=RemoteGallery(profiles,listOf(learned)+pics)
        assertEquals(learned.profileId,g.recognize("",false,learned.vector,null).first().options.first().id)
        val imported=learned.copy(brand="待选品牌",profileId="")
        assertTrue(g.options(imported).isEmpty())
        val onlyReference=RemoteGallery(profiles,listOf(imported)).recognize("",false,imported.vector,null)
        assertEquals(imported.file,onlyReference.first().sample?.file)
        assertTrue(onlyReference.first().options.isEmpty())
        assertTrue(g.recognize("",false,learned.vector,"tv").none { it.sample?.personal==true })
    }
}
