package com.blinkchase.arc

import java.io.InputStream

private val n64RetailTitles = listOf("Banjo-Kazooie", "Conker's Bad Fur Day", "Donkey Kong 64", "Doom 64",
    "F-Zero X", "Perfect Dark", "Pokemon Stadium 2", "Resident Evil 2", "Star Fox 64")
    .associateBy { artworkTitle(it).key }
private val lylatKeys = setOf("lylat wars", "lylatwars")
private val europeanRegions = setOf("eu", "fr", "de", "es", "it", "uk", "nl", "se")

internal data class N64ArtworkRelease(val title: String, val keys: Set<String>, val query: ArtworkTitle) {
    fun matchesRegion(cover: ArtworkTitle): Boolean = query.region.any(cover.region::contains) ||
        (query.region.any(europeanRegions::contains) && "eu" in cover.region)

    fun score(cover: ArtworkTitle): Int {
        val region = when {
            query.region.isNotEmpty() && query.region == cover.region -> 100
            query.region.any(cover.region::contains) -> 80
            matchesRegion(cover) -> 65
            "us" in cover.region -> 30
            "wor" in cover.region -> 25
            "eu" in cover.region -> 20
            else -> 10
        }
        return region + when {
            query.revision != null && query.revision == cover.revision -> 6
            cover.revision == null -> 3
            else -> 0
        }
    }

    fun selection(cover: ArtworkTitle): String = when {
        query.region.isEmpty() -> "retail identity / default region"
        query.region.none(cover.region::contains) -> "retail identity / regional fallback"
        query.revision != null && query.revision != cover.revision -> "retail identity / compatible revision"
        else -> "retail identity / requested region"
    }

    fun direct(names: List<String>): List<String> {
        val region = when (query.region.singleOrNull()) {
            "us" -> "USA"
            "eu" -> "Europe"
            "jp" -> "Japan"
            else -> null
        }
        val regional = region?.let { "$title ($it)" }
        val revision = query.revision?.takeIf { it.startsWith("rev") }?.removePrefix("rev")?.uppercase()
        return (names.filter { artworkTitle(it).region.isNotEmpty() }.take(1) +
            listOfNotNull(if (regional != null && revision != null) "$regional (Rev $revision)" else null,
                regional, "$title (USA)")).map(::sanitizeThumbnail).distinct()
    }
}

internal fun n64ArtworkRelease(names: List<String>, header: N64ArtworkHeader?): N64ArtworkRelease? {
    val identities = names.map(::artworkTitle)
    val source = identities.firstOrNull() ?: return null
    val key = if (source.key in lylatKeys) "star fox 64" else source.key
    val title = n64RetailTitles[key] ?: return null
    val keys = if (key == "star fox 64") lylatKeys + key else setOf(key)
    // The original filename can contain edition evidence omitted from a simplified display name.
    if (identities.any { it.key !in keys }) return null
    val identified = identities.firstOrNull { it.region.isNotEmpty() } ?: source
    return N64ArtworkRelease(title, keys, identified.copy(
        region = header?.region?.let(::setOf) ?: identified.region,
        revision = identified.revision ?: header?.revision))
}

internal data class N64ArtworkHeader(val region: String, val revision: String?)

internal fun readN64ArtworkHeader(stream: InputStream): N64ArtworkHeader? {
    val bytes = ByteArray(64)
    var offset = 0
    while (offset < bytes.size) {
        val count = stream.read(bytes, offset, bytes.size - offset)
        if (count <= 0) return null
        offset += count
    }
    val order = when (bytes.take(4).map { it.toInt() and 255 }) {
        listOf(0x80, 0x37, 0x12, 0x40) -> 0
        listOf(0x37, 0x80, 0x40, 0x12) -> 1
        listOf(0x40, 0x12, 0x37, 0x80) -> 3
        else -> return null
    }
    val region = when (bytes[0x3e xor order].toInt().toChar()) {
        'E' -> "us"
        'J' -> "jp"
        'P', 'X', 'Y' -> "eu"
        'D' -> "de"
        'F' -> "fr"
        'I' -> "it"
        'S' -> "es"
        'U' -> "au"
        else -> return null
    }
    val revision = (bytes[0x3f xor order].toInt() and 255).takeIf { it > 0 }?.let { "rev$it" }
    return N64ArtworkHeader(region, revision)
}
