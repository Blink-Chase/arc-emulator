package com.blinkchase.arc

import android.os.Environment
import android.util.Log
import java.io.File
import java.net.URLDecoder

object RomScanner {
    private val supportedRomExtensions = setOf(
        "a26", "a78", "adf", "adz", "bin", "cdi", "chd", "crt", "cue", "d2m", "d4m", "d64", "d6z", "d71", "d7z",
        "d80", "d81", "d82", "d8z", "dms", "fdi", "g41", "g4z", "g64", "g6z", "gb", "gba", "gbc", "gcm", "gc", "gen", "gdi", "hdf",
        "ipf", "iso", "lha", "lnx", "m3u", "md", "n64", "nds", "nib", "p00", "pbp", "pce",
        "prg", "rvz", "sfc", "sgx", "smc", "smd", "ss", "t64", "tap", "v64", "wbfs", "wii",
        "ws", "wsc", "z64", "zip", "32x", "img"
    )

    private val masterFileExtensions = setOf(
        "a26", "a78", "adf", "adz", "chd", "crt", "cue", "d64", "d71", "d81", "dms", "fdi",
        "d2m", "d4m", "d6z", "d7z", "d80", "d82", "d8z", "g41", "g4z", "g64", "g6z", "gb", "gba", "gbc", "gdi", "hdf", "ipf", "lha", "m3u", "n64", "nds",
        "lnx", "nib", "p00", "pce", "pbp", "prg", "rvz", "sfc", "sgx", "smc", "t64", "tap", "v64",
        "wbfs", "ws", "wsc", "z64", "zip"
    )

    private fun normalizeGameTitle(rawName: String): String {
        val extension = rawName.substringAfterLast('.', "").lowercase()
        var title = if (extension in supportedRomExtensions) {
            rawName.dropLast(extension.length + 1)
        } else {
            rawName
        }
        title = title.replace(Regex("(?i)\\s*\\((USA|Europe|Japan|World|En|Fr|De|Es|It|Rev\\s*\\d+|Rev\\d+|Beta|Prototype|Sample|Demo).*?\\)", RegexOption.IGNORE_CASE), "")
        title = title.replace(Regex("(?i)\\s*\\[.*?]", RegexOption.IGNORE_CASE), "")
        title = title.replace(Regex("(?i)\\s*\\((Disc|Disk|Track|Part|Side)\\s*([\\d]+|[a-z]).*?\\)|\\s*\\[(Disc|Disk|Track|Part|Side)\\s*([\\d]+|[a-z]).*?\\]|\\s*(disc|disk|track|part|side)\\s*([\\d]+|[a-z])", RegexOption.IGNORE_CASE), "")
        return title.trim().lowercase()
    }

    fun isScannableName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        val secondaryExtensions = setOf("1", "2", "3", "4", "5", "a", "b", "c", "d", "side1", "side2", "disk1", "disk2")
        if (ext in secondaryExtensions || ext !in supportedRomExtensions) return false
        if (name.startsWith(".")) return false

        val stem = name.substringBeforeLast('.', name).trim()
        val diskLabel = Regex("(?i)^(disk|disc|track|part|data|audio|side)(?:[\\s._-]*\\d+)?$")
        val blockedKeywords = listOf("replit", "license", "readme", "install", "debug", ".nomedia", "changelog", "credits", "config", "cache")
        return !stem.matches(diskLabel) && blockedKeywords.none { stem.contains(it, true) }
    }

    fun isScannableFile(file: File): Boolean = file.isFile && isScannableName(file.name)

    internal fun selectPrimaryFileNames(names: List<String>): Set<String> {
        val scannable = names.filter(::isScannableName)
        val masterFiles = scannable.filter { name ->
            val extension = name.substringAfterLast('.', "").lowercase()
            extension in masterFileExtensions &&
                !name.contains(Regex("(Disc|Disk|Track|Part|Data|Audio|Side)\\s*([2-9]|0[2-9]|\\d{2,})", RegexOption.IGNORE_CASE))
        }
        if (masterFiles.isNotEmpty()) return masterFiles.toSet()

        val isos = scannable.filter { it.substringAfterLast('.', "").equals("iso", true) }
        val bins = scannable.filter { it.substringAfterLast('.', "").equals("bin", true) }
        val others = scannable.filterNot { it.substringAfterLast('.', "").lowercase() in setOf("iso", "bin") }
        val primary = (isos + bins + others).filterNot {
            it.contains(Regex("(Track|Part|Data|Audio|Disc|Disk|Side)\\s*([2-9]|0[2-9]|\\d{2,})", RegexOption.IGNORE_CASE))
        }
        return primary.sorted().firstOrNull()?.let(::setOf) ?: emptySet()
    }

    internal fun shouldSkipDirectory(directory: File): Boolean {
        val name = directory.name
        val blockedFolders = listOf("node_modules", "Android", "replit", "debug", "tmp", "temp", "cache")
        return name.startsWith(".") || blockedFolders.any { it.equals(name, true) }
    }

    fun isWHDLoadInstallDirectory(directory: File): Boolean =
        directory.isDirectory && directory.listFiles()?.any {
            it.isFile && it.extension.equals("slave", ignoreCase = true)
        } == true

    internal fun findWHDLoadInstallDirectories(directory: File): List<File> =
        directory.walkTopDown()
            .onEnter { !shouldSkipDirectory(it) }
            .filter(::isWHDLoadInstallDirectory)
            .toList()

    fun duplicateKey(name: String, platform: Platform): Pair<String, Platform> =
        Pair(normalizeGameTitle(name), platform)

    fun existingEquivalent(scanned: GameFile, library: List<GameFile>): GameFile? =
        library.firstOrNull { duplicateKey(it.name, it.platform) == duplicateKey(scanned.name, scanned.platform) }

    fun areSameFile(path1: String, path2: String): Boolean {
        if (path1 == path2) return true
        val resolved1 = resolveToCanonicalPath(path1)
        val resolved2 = resolveToCanonicalPath(path2)
        return resolved1 != null && resolved2 != null && resolved1.equals(resolved2, ignoreCase = true)
    }

    internal fun resolveToCanonicalPathStatic(pathStr: String): String? = resolveToCanonicalPath(pathStr)

    private fun resolveToCanonicalPath(pathStr: String): String? {
        if (pathStr.startsWith("content://")) {
            val decoded = runCatching { URLDecoder.decode(pathStr, "UTF-8") }.getOrDefault(pathStr)
            if (decoded.contains("com.android.externalstorage.documents") && decoded.contains("primary:")) {
                val relativePath = decoded.substringAfter("primary:").substringBefore('?')
                val base = runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrDefault("/storage/emulated/0")
                return File(base, relativePath).absolutePath
            }
            return null
        }
        return runCatching { File(pathStr).absolutePath }.getOrNull()
    }

    fun deduplicate(games: List<GameFile>): List<GameFile> {
        val grouped = games.groupBy { duplicateKey(it.name, it.platform) }
        val result = mutableListOf<GameFile>()
        for ((_, group) in grouped) {
            val best = group.minWithOrNull(Comparator { a, b ->
                val aExists = a.path.startsWith("content://") || File(a.path).exists()
                val bExists = b.path.startsWith("content://") || File(b.path).exists()
                if (aExists != bExists) {
                    if (aExists) -1 else 1
                } else {
                    val aIsArchive = a.path.substringAfterLast('.', "").lowercase() in setOf("zip", "chd", "7z", "rar")
                    val bIsArchive = b.path.substringAfterLast('.', "").lowercase() in setOf("zip", "chd", "7z", "rar")
                    if (aIsArchive != bIsArchive) {
                        if (aIsArchive) -1 else 1
                    } else {
                        a.path.compareTo(b.path)
                    }
                }
            })
            if (best != null) {
                result.add(best)
            }
        }
        return result
    }

    fun scan(directory: File, recursive: Boolean = true): List<GameFile> {
        val games = mutableListOf<GameFile>()

        if (directory.exists() && directory.isDirectory) {
            // Group files by parent directory to handle multi-disc/multi-track sets as units
            directory.walkTopDown()
                .onFail { _, failure -> throw failure }
                .onEnter { 
                    (it == directory || recursive) && !shouldSkipDirectory(it)
                }
                .filter { file ->
                    isScannableFile(file)
                }
                .groupBy { it.parentFile?.absolutePath ?: "root" }
                .forEach { (_, folderFiles) ->
                    val selectedNames = selectPrimaryFileNames(folderFiles.map { it.name })
                    val folderGames = folderFiles.filter { it.name in selectedNames }

                    folderGames.forEach { file ->
                        var verified: Platform? = null
                        val platform = detectConsolePlatform(file.name, file.absolutePath, file.length(), file,
                            verified = { verified = it })

                        if (platform != Platform.UNKNOWN) {
                            var gameName = file.name.substringBeforeLast('.')
                            if (platform == Platform.AMIGA) {
                                gameName = gameName.replace(Regex("(?i)\\s*\\((Disc|Disk|Track|Part)\\s*\\d+.*?\\)|\\s*\\[(Disc|Disk|Track|Part)\\s*\\d+.*?]|\\s*disk\\s*\\d+", RegexOption.IGNORE_CASE), "").trim()
                            }
                            if (gameName.isNotEmpty() && !gameName.equals("disk", true)) {
                                games.add(GameFile(name = gameName, path = file.absolutePath, platform = platform)
                                    .apply { verifiedScanPlatform = verified })
                            }
                        }
                    }
                }

            (if (recursive) findWHDLoadInstallDirectories(directory) else listOf(directory).filter(::isWHDLoadInstallDirectory)).forEach { installDirectory ->
                games.add(
                    GameFile(
                        name = installDirectory.name,
                        path = installDirectory.absolutePath,
                        platform = Platform.AMIGA
                    )
                )
            }
        } else {
            Log.e("ArcScanner", "Directory does not exist or cannot be read")
        }
        // Deduplicate games by normalized title and platform to prevent multi-extension / region duplicates (.n64 and .z64, Pokemon Blue variants, etc.)
        return deduplicate(games)
    }
}

internal fun GameFile.reconcileScannedGame(scanned: GameFile): GameFile {
    // Preserve the launch path and save-state basename when correcting the old generic Sega rule.
    val segaCorrection = platform == Platform.GENESIS && scanned.platform == Platform.SATURN
    val commodoreCorrection = platform == Platform.AMIGA && scanned.platform == Platform.C64 &&
        scanned.verifiedScanPlatform == Platform.C64 && (name.equals("Bubble Burst (USA, Europe)", true) ||
        name.equals("LASTNINJA", true))
    if (segaCorrection || commodoreCorrection) {
        return copy(platform = scanned.platform,
            artworkProvider = if (hasAutomaticArtwork()) obsoleteArtworkProvider else artworkProvider)
    }
    if (platform != scanned.platform) return this
    return copy(path = scanned.path, name = scanned.name)
}
