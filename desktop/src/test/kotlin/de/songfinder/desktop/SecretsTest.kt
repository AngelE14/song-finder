package de.songfinder.desktop

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import org.junit.jupiter.api.Assumptions.assumeTrue

class SecretsTest {
    private val dir = Files.createTempDirectory("secrets").toFile()
    private val secrets = DpapiSecrets(dir)

    @AfterTest fun cleanUp() { dir.deleteRecursively() }

    private fun onlyWindows() = assumeTrue(System.getProperty("os.name").startsWith("Windows"))

    @Test fun `a missing key is null`() {
        assertNull(secrets.load("fehlt"))
        secrets.delete("fehlt")
    }

    @Test fun `round trip, replace and delete`() {
        onlyWindows()
        secrets.save("a.b", "alt")
        secrets.save("a.b", "geheim ä")
        assertEquals("geheim ä", DpapiSecrets(dir).load("a.b"))
        assertEquals(listOf("a.b.bin"), dir.list()!!.toList())
        assertFalse("geheim" in File(dir, "a.b.bin").readText(Charsets.ISO_8859_1))
        secrets.delete("a.b")
        assertNull(secrets.load("a.b"))
    }

    @Test fun `a file of another key is refused and deleted`() {
        onlyWindows()
        secrets.save("a", "geheim")
        File(dir, "a.bin").copyTo(File(dir, "b.bin"))
        assertNull(secrets.load("b"))
        assertFalse(File(dir, "b.bin").exists())
        assertEquals("geheim", secrets.load("a"))
    }
}
