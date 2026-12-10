package com.blinkchase.arc

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val obsoleteArtworkProvider = "OBSOLETE"
internal const val artworkMatchPolicy = 6
internal const val primaryLibretroArtwork = "Named_Boxarts"

internal fun GameFile.hasAutomaticArtwork(): Boolean =
    artworkProvider == obsoleteArtworkProvider ||
        artworkProvider in setOf(ArtworkProvider.ORIGINAL.name, ArtworkProvider.GITHUB.name, ArtworkProvider.SCREENSCRAPER.name) ||
        (artworkProvider == null && legacyArtworkProvider(artworkSourceUrl ?: artworkReference()) != null)

internal fun GameFile.coverIssue(): String? {
    if (!hasAutomaticArtwork()) return null
    if (artworkProvider == obsoleteArtworkProvider) return "previous platform"
    val source = (artworkSourceUrl ?: artworkReference())?.toHttpUrlOrNull()
    val type = artworkType ?: source?.pathSegments?.firstOrNull { it in artworkTypes }
    val ahoyAlternative = platform == Platform.C64 && (hasAmbiguousAhoyNinjaLabel() ||
        artworkStem(name).equals("The Last Ninja", ignoreCase = true)) && type in setOf("Named_Titles", "Named_Snaps") &&
        source?.pathSegments?.lastOrNull()?.let(::artworkStem) in ahoyNinjaArtworkNames &&
        source?.pathSegments?.getOrNull(source.pathSegments.lastIndex - 1) == type &&
        legacyArtworkProvider(source?.toString()) in setOf(ArtworkProvider.ORIGINAL, ArtworkProvider.GITHUB)
    if (type != primaryLibretroArtwork && type != "box-2D" && !ahoyAlternative) return "non-cover or unknown media"
    if (source != null) {
        val system = libretroSystems[platform] ?: return "unmapped platform"
        val systems = if (platform == Platform.WONDERSWAN) listOf(system, wonderSwanColorSystem) else listOf(system)
        val parts = source.pathSegments
        when (legacyArtworkProvider(source.toString())) {
            ArtworkProvider.ORIGINAL -> if (systems.none { it.playlist == parts.firstOrNull() }) return "wrong platform"
            ArtworkProvider.GITHUB -> if (systems.none { it.repository == parts.getOrNull(1) }) return "wrong platform"
            else -> Unit
        }
        if (legacyArtworkProvider(source.toString()) in setOf(ArtworkProvider.ORIGINAL, ArtworkProvider.GITHUB)) {
            val sourceName = source.pathSegments.lastOrNull().orEmpty()
            val release = amigaArtworkRelease(this)
            if (release != null && artworkStem(sourceName) !in release.boxNames) return "wrong Amiga release"
            if (platform == Platform.PS2 && artworkTitle(name).key == "gran turismo 4" &&
                artworkTitle(sourceName).key != "gran turismo 4") return "wrong Gran Turismo release"
        }
    }
    return null
}
