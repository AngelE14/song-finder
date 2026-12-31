package de.songfinder.core.update

import de.songfinder.core.net.*
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString

@Serializable
data class UpdateInfo(val versionCode: Int, val versionName: String = "", val notes: String = "", val apkUrl: String, val sha256: String) {
    /** Call before installing. */
    fun matches(file: File) = sha256(file).equals(sha256, ignoreCase = true)
}

class UpdateException(message: String, cause: Throwable? = null) : Exception(message, cause)

fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** @param baseUrl folder holding version.json, e.g. https://github.com/owner/repo/releases/latest/download */
class UpdateChecker(private val http: Http, private val baseUrl: String) {
    /** The newer version, or null when [currentVersionCode] is up to date. */
    suspend fun check(currentVersionCode: Int): UpdateInfo? {
        val base = safeUri(baseUrl) ?: throw UpdateException("Die Update-Adresse ist ungültig.")
        val r = try { http.get(baseUrl.trimEnd('/') + "/version.json") } catch (e: IOException) {
            throw UpdateException("Die Suche nach Updates hat nicht geklappt. Prüfe deine Internetverbindung.", e)
        }
        if (!r.ok) throw UpdateException("Die Update-Information ist nicht verfügbar (Fehler ${r.code}).")
        val info = attemptParse { tolerantJson.decodeFromString<UpdateInfo>(r.body) } ?: throw UpdateException("Die Update-Information ist unlesbar.")
        if (info.versionCode <= currentVersionCode) return null
        val apk = safeUri(info.apkUrl)
        if (apk == null || apk.host != base.host || apk.port != base.port || repo(apk) != repo(base) || !Regex("[0-9a-fA-F]{64}").matches(info.sha256))
            throw UpdateException("Das Update wurde abgelehnt, weil seine Quelle nicht vertrauenswürdig ist.")
        return info
    }

    /** "/owner/repo" */
    private fun repo(u: URI) = u.rawPath.split("/").filter(String::isNotEmpty).take(2).map(String::lowercase)

    private fun safeUri(url: String): URI? = try { URI(url) } catch (_: URISyntaxException) { null }?.takeIf { u ->
        u.scheme.equals("https", ignoreCase = true) && u.host != null && u.rawUserInfo == null &&
            // Dot segments or escapes could lead out of the repository.
            '%' !in u.rawPath && u.rawPath.split("/").none { it == ".." || it == "." } && repo(u).size == 2
    }
}
