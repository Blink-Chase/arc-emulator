package com.blinkchase.arc

import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

enum class CoreUpdateStatus { UNKNOWN, CURRENT, AVAILABLE }

/** Nightly version labels do not identify builds. Compare verified library bytes instead. */
object CoreUpdatePolicy {
    fun compare(installedSha: String?, remoteSha: String?): CoreUpdateStatus {
        val valid = Regex("[a-fA-F0-9]{64}")
        if (installedSha == null || remoteSha == null || !valid.matches(installedSha) || !valid.matches(remoteSha))
            return CoreUpdateStatus.UNKNOWN
        return if (installedSha.equals(remoteSha, ignoreCase = true)) CoreUpdateStatus.CURRENT else CoreUpdateStatus.AVAILABLE
    }
}

object CoreUpdateChecker {
    private const val PREFS = "core_update_artifacts"
    private fun installed(context: Context, id: String): File? {
        CorePackage.validateId(id)
        val dir = File(context.filesDir, "cores")
        return listOf(File(dir, "$id.so"), File(dir, "lib$id.so")).firstOrNull { it.isFile }
    }
    private fun digest(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val bytes = ByteArray(32768)
            while (true) { val n = input.read(bytes); if (n < 0) break; hash.update(bytes, 0, n) }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }
    internal fun recordInstalled(context: Context, id: String, source: String, sha: String, etag: String?) {
        val record = JSONObject().put("source", source).put("sha256", sha).put("etag", etag.orEmpty())
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(id, record.toString()).apply()
    }

    /** Never installs anything. An unavailable/unverifiable check means no Update button. */
    suspend fun check(context: Context, item: CoreManager.CoreItem): CoreUpdateStatus = withContext(Dispatchers.IO) {
        val library = installed(context, item.coreId) ?: return@withContext CoreUpdateStatus.UNKNOWN
        checkInstalledFile(context, item, library)
    }

    internal suspend fun checkInstalledFile(context: Context, item: CoreManager.CoreItem, library: File): CoreUpdateStatus = withContext(Dispatchers.IO) {
        val originalSize = library.length()
        val originalModified = library.lastModified()
        val localSha = runCatching { digest(library) }.getOrNull() ?: return@withContext CoreUpdateStatus.UNKNOWN
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: return@withContext CoreUpdateStatus.UNKNOWN
        val primary = item.downloadUrls[abi] ?: return@withContext CoreUpdateStatus.UNKNOWN
        val candidates = listOfNotNull(primary, if (!primary.contains("_libretro_android"))
            primary.replace(".so.zip", "_libretro_android.so.zip") else null)
        val cached = runCatching {
            JSONObject(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(item.coreId, null) ?: "{}")
        }.getOrElse { JSONObject() }
        val archive = File.createTempFile("core-update-check-", ".zip", context.cacheDir)
        val staged = File.createTempFile("core-update-check-", ".so", context.cacheDir)
        try {
            for (address in candidates) {
                currentCoroutineContext().ensureActive()
                val url = URL(address)
                if (url.protocol != "https") continue
                val connection = url.openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 6000
                    connection.readTimeout = 10000
                    val etag = cached.optString("etag")
                    val conditional = cached.optString("source") == address &&
                        etag.startsWith("\"") && etag.endsWith("\"") &&
                        CoreUpdatePolicy.compare(localSha, cached.optString("sha256")) != CoreUpdateStatus.UNKNOWN
                    if (conditional) connection.setRequestProperty("If-None-Match", etag)
                    val remoteSha = when (connection.responseCode) {
                        HttpURLConnection.HTTP_NOT_MODIFIED -> {
                            if (!conditional) throw IOException("Unverified conditional response")
                            cached.getString("sha256")
                        }
                        HttpURLConnection.HTTP_OK -> {
                            connection.inputStream.use { input ->
                                FileOutputStream(archive).use { output ->
                                    var total = 0L
                                    val bytes = ByteArray(32768)
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        val n = input.read(bytes); if (n < 0) break
                                        total += n
                                        if (total > CorePackage.MAX_ARCHIVE) throw IOException("Core archive exceeds limit")
                                        output.write(bytes, 0, n)
                                    }
                                    if (connection.contentLengthLong > 0 && total != connection.contentLengthLong)
                                        throw IOException("Truncated core update check")
                                }
                            }
                            CorePackage.extract(archive, item.coreId, staged)
                            CorePackage.validateElf(staged, abi, Os.sysconf(OsConstants._SC_PAGESIZE))
                            val sha = digest(staged)
                            currentCoroutineContext().ensureActive()
                            recordInstalled(context, item.coreId, address, sha, connection.getHeaderField("ETag"))
                            sha
                        }
                        else -> continue
                    }
                    // Do not publish a result for a file replaced/removed while this check was running.
                    if (!library.isFile || library.length() != originalSize || library.lastModified() != originalModified)
                        return@withContext CoreUpdateStatus.UNKNOWN
                    return@withContext CoreUpdatePolicy.compare(localSha, remoteSha)
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled
                } catch (_: Exception) {
                    // Offline, missing builds and validation failures cannot prove an update exists.
                } finally { connection.disconnect() }
            }
            CoreUpdateStatus.UNKNOWN
        } finally { archive.delete(); staged.delete() }
    }
}
