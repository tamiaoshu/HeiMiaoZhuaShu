package local.wearshifter.core

import org.junit.Assert.*
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Rule
import java.io.IOException

class VerifiedModelTests {
    @get:Rule val folder = TemporaryFolder()
    private val sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    @Test fun verifiedModelSurvivesRestart() {
        val file = folder.newFile()
        val model = VerifiedModel(file, 3, sha)
        assertFalse(model.valid())
        model.install("abc".byteInputStream())
        assertTrue(VerifiedModel(file, 3, sha).valid())
        file.writeText("def")
        assertFalse(model.valid())
    }
    @Test fun badImportCannotOverwriteWorkingModel() {
        val original = folder.newFile().apply { writeText("abc") }
        val model = VerifiedModel(original, 3, sha)
        for (data in listOf("bad", "", "ab", "abcd")) {
            assertThrows(IOException::class.java) { model.install(data.byteInputStream()) }
            assertTrue(model.valid())
            assertEquals(1, folder.root.list()!!.size)
        }
    }
}
