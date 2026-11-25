package com.blinkchase.arc

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.core.content.edit
import java.io.File
import java.io.IOException

/** Access mode chooses the picker; existing directory and URI identities stay intact. */
object RomDirectories {
    const val ACCESS_METHOD = "rom_access_method"
    const val RECURSIVE = "rom_scan_recursive"
    data class Inspection(val location: String, val name: String, val status: String)
    fun configured(prefs: SharedPreferences): List<String> =
        if (prefs.getInt(MainActivity.KEY_SCAN_MODE, 0) == 1)
            (prefs.all[MainActivity.KEY_CUSTOM_PATHS] as? Set<*>)?.filterIsInstance<String>()?.sorted() ?: emptyList()
        else listOf(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS).absolutePath)

    fun replace(prefs: SharedPreferences, old: String?, value: String?) {
        val paths = configured(prefs).toMutableSet()
        if (old != null) paths.remove(old)
        if (value != null) paths.add(value)
        prefs.edit { putStringSet(MainActivity.KEY_CUSTOM_PATHS, paths); putInt(MainActivity.KEY_SCAN_MODE, 1) }
        // Removing a selection retains its SAF grant and library entries.
    }
    fun validateDirect(path: String): File {
        require(File(path).isAbsolute && !path.contains(0.toChar())) { "Enter a full absolute filesystem path." }
        val file = File(path).canonicalFile
        if (!file.exists()) throw IOException("Folder is missing or Android has denied access: ${file.path}")
        if (!file.isDirectory) throw IOException("This path is not a directory: ${file.path}")
        if (!file.canRead() || file.listFiles() == null) throw IOException("Android cannot read this folder. Grant storage access or use Storage Access Framework.")
        // Keep the verified location the user entered; canonical Android aliases can vary by context.
        return File(path).absoluteFile
    }
    internal fun primaryTreeCandidate(authority: String?, documentId: String, primaryRoot: String = "/storage/emulated/0"): String? {
        if (authority != "com.android.externalstorage.documents" || !documentId.startsWith("primary:")) return null
        val relative = documentId.removePrefix("primary:")
        if (relative.split('/').any { it == ".." || it == "." } || relative.startsWith('/')) return null
        return primaryRoot.trimEnd('/') + if (relative.isEmpty()) "" else "/$relative"
    }
    fun inspect(context: Context, value: String): Inspection {
        if (!value.startsWith("content://")) {
            val file = File(value)
            val status = runCatching { validateDirect(value); "Ready" }.exceptionOrNull()?.message ?: "Ready"
            return Inspection(value, file.name.ifEmpty { value }, status)
        }
        val uri = Uri.parse(value)
        val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrDefault("")
        val direct = primaryTreeCandidate(uri.authority, id, Environment.getExternalStorageDirectory().absolutePath)?.takeIf { runCatching { validateDirect(it) }.isSuccess }
        val name = runCatching { Utils.getFileName(context, DocumentsContract.buildDocumentUriUsingTree(uri, id)) }.getOrNull()
            ?: id.substringAfterLast('/').substringAfter(':').ifEmpty { uri.authority ?: "Document folder" }
        val readable = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        return Inspection(direct ?: value, name, if (readable) "Ready" else "Folder permission unavailable; select it again")
    }
    fun recordScan(prefs: SharedPreferences, path: String, count: Int?, error: String?) {
        prefs.edit { putString("scan_result:$path", error ?: "${count ?: 0} games found"); putLong("scan_time:$path", System.currentTimeMillis()) }
    }
}
