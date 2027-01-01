package de.songfinder.desktop

import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import kotlin.concurrent.thread

/**
 * True for the only running app. A second start hands its [link] (empty without one) to the first, whose [onStart]
 * gets it on a background thread. The browser returns from the Spotify login this way: Windows starts the app again.
 */
fun claimInstance(dir: File, link: String, onStart: (String) -> Unit): Boolean {
    // A socket file in the user's own folder: unlike a port, no other user and no website can reach it.
    val address = UnixDomainSocketAddress.of(File(dir, "app.sock").toPath())
    try {
        SocketChannel.open(address).use { Channels.newOutputStream(it).write(link.toByteArray()) }
        return false
    } catch (e: IOException) { // nobody is listening; the file may be left over from a crash
        File(dir, "app.sock").delete()
    }
    val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(address)
    thread(isDaemon = true, name = "instance") {
        while (true) {
            try {
                server.accept().use { onStart(Channels.newInputStream(it).readNBytes(8192).decodeToString()) }
            } catch (e: IOException) { // that one start is lost, the next one still works
            }
        }
    }
    return true
}
