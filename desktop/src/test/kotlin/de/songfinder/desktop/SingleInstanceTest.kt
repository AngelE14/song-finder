package de.songfinder.desktop

import java.io.File
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.*

class SingleInstanceTest {
    @Test fun `second start hands its link to the first`() {
        val dir = Files.createTempDirectory("sf").toFile()
        File(dir, "app.sock").writeText("left over from a crash")
        val starts = LinkedBlockingQueue<String>()
        assertTrue(claimInstance(dir, "") { starts += it })
        for (link in listOf("songfinder://spotify-callback?code=ä", "")) {
            assertFalse(claimInstance(dir, link) { fail() })
            assertEquals(link, starts.poll(5, TimeUnit.SECONDS))
        }
    }
}
