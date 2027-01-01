package de.songfinder.desktop

import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.Win32Exception
import com.sun.jna.platform.win32.WinCrypt.CRYPTPROTECT_UI_FORBIDDEN
import de.songfinder.core.spotify.SecretStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Small secrets (tokens), readable only by this Windows user. The entry name is the entropy, so files cannot be swapped. Blocking. */
class DpapiSecrets(private val dir: File) : SecretStore {
    @Synchronized override fun save(key: String, value: String) {
        val data = Crypt32Util.cryptProtectData(value.toByteArray(), key.toByteArray(), CRYPTPROTECT_UI_FORBIDDEN, "", null)
        dir.mkdirs()
        val temp = File(dir, "$key.tmp").apply { writeBytes(data) }
        Files.move(temp.toPath(), file(key).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    /** Null when missing or no longer readable; the user then has to sign in again. */
    @Synchronized override fun load(key: String): String? {
        val data = try {
            file(key).takeIf { it.exists() }?.readBytes() ?: return null
        } catch (e: IOException) { // e.g. locked by a virus scanner: the token may still be fine, keep it
            return null
        }
        return try {
            Crypt32Util.cryptUnprotectData(data, key.toByteArray(), CRYPTPROTECT_UI_FORBIDDEN, null).decodeToString()
        } catch (e: Win32Exception) {
            delete(key)
            null
        }
    }

    @Synchronized override fun delete(key: String) { file(key).delete() }

    private fun file(key: String) = File(dir, "$key.bin")
}
