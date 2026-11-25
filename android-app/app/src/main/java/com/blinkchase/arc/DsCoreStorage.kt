package com.blinkchase.arc
import java.io.File

object DsCoreStorage {
    fun isModern(path: String): Boolean = File(path).name.removePrefix("lib").removeSuffix(".so") == CoreManager.MELONDS_DS_CORE_ID
    fun layoutKey(corePath: String): String = if (isModern(corePath)) "melondsds_screen_layout" else "melonds_screen_layout"
    fun saveDirectory(root: File, corePath: String): File =
        if (isModern(corePath)) File(root, "cores/melondsds") else root
    fun gameSaveDirectory(root: File, corePath: String, gamePath: String): File {
        if (!isModern(corePath)) return root
        val identity = java.security.MessageDigest.getInstance("SHA-256").digest(gamePath.toByteArray(Charsets.UTF_8))
            .take(16).joinToString("") { "%02x".format(it) }
        return File(saveDirectory(root, corePath), "games/$identity")
    }
    fun stateDirectory(root: File, gameSafeName: String, corePath: String): File =
        if (isModern(corePath)) File(root, "cores/melondsds/states/$gameSafeName") else File(root, gameSafeName)
}
