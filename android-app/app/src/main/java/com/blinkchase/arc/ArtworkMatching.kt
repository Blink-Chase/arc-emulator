package com.blinkchase.arc

import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale

internal val artworkTypes = listOf("Named_Boxarts", "Named_Snaps", "Named_Titles")
internal val ahoyNinjaArtworkNames = listOf("Last Ninja, The (1986)(Ahoy!-Ion International)",
    "Last Ninja, The (1986)(Ahoy! - Ion International)", "The Last Ninja (1986) (Ahoy!)")
internal fun GameFile.hasAmbiguousAhoyNinjaLabel() = platform == Platform.C64 &&
    artworkStem(name).lowercase(Locale.ROOT) in setOf("lastninja", "lastninj", "lastninj_09747_01", "the last ninja")
internal const val thumbnailHost = "thumbnails.libretro.com"
internal const val githubRawHost = "raw.githubusercontent.com"
internal const val githubApiHost = "api.github.com"

internal data class LibretroSystem(val playlist: String, val screenScraperId: Int, val branch: String = "master") {
    // All of Arc's current playlists use this repository naming rule in Libretro's .gitmodules.
    val repository = playlist.replace(' ', '_')
    fun original(type: String, stem: String) = originalExact(type, sanitizeThumbnail(stem) + ".png")
    fun originalExact(type: String, filename: String) =
        "https://$thumbnailHost/${artworkSegment(playlist)}/$type/${artworkSegment(filename)}"
    fun raw(path: String) =
        "https://$githubRawHost/libretro-thumbnails/$repository/${artworkSegment(branch)}/" +
            path.split('/').joinToString("/") { artworkSegment(it) }
}

internal val libretroSystems = mapOf(
    Platform.SNES to LibretroSystem("Nintendo - Super Nintendo Entertainment System", 4),
    Platform.TURBOGRAFX to LibretroSystem("NEC - PC Engine - TurboGrafx 16", 31),
    Platform.WONDERSWAN to LibretroSystem("Bandai - WonderSwan", 45),
    Platform.ATARI to LibretroSystem("Atari - 2600", 26),
    Platform.ATARI_7800 to LibretroSystem("Atari - 7800", 41),
    Platform.LYNX to LibretroSystem("Atari - Lynx", 28),
    Platform.GBA to LibretroSystem("Nintendo - Game Boy Advance", 12),
    Platform.GB to LibretroSystem("Nintendo - Game Boy", 9),
    Platform.GBC to LibretroSystem("Nintendo - Game Boy Color", 10),
    Platform.GENESIS to LibretroSystem("Sega - Mega Drive - Genesis", 1),
    Platform.N64 to LibretroSystem("Nintendo - Nintendo 64", 14),
    Platform.PS1 to LibretroSystem("Sony - PlayStation", 57),
    Platform.GAMECUBE to LibretroSystem("Nintendo - GameCube", 13),
    Platform.WII to LibretroSystem("Nintendo - Wii", 16),
    Platform.PS2 to LibretroSystem("Sony - PlayStation 2", 58),
    Platform.DS to LibretroSystem("Nintendo - Nintendo DS", 15),
    Platform.SATURN to LibretroSystem("Sega - Saturn", 22),
    Platform.DREAMCAST to LibretroSystem("Sega - Dreamcast", 23),
    Platform.AMIGA to LibretroSystem("Commodore - Amiga", 64),
    Platform.C64 to LibretroSystem("Commodore - 64", 66)
)
internal val wonderSwanColorSystem = LibretroSystem("Bandai - WonderSwan Color", 46)

internal fun artworkSegment(value: String): String =
    URLEncoder.encode(value, "UTF-8").replace("+", "%20").replace("*", "%2A")
        .replace("%28", "(").replace("%29", ")")

internal fun sanitizeThumbnail(stem: String): String =
    stem.map { if (it in "&*/:" + '"' + "<>?\u0060\\|") '_' else it }.joinToString("")

internal val artworkRomExtensions = setOf(
    "a26", "a78", "adf", "adz", "bin", "cdi", "chd", "cue", "d64", "d71", "d81", "dms", "fdi", "gb",
    "gba", "gbc", "gcm", "gc", "gen", "gdi", "hdf", "ipf", "iso", "lha", "m3u", "7z", "rom",
    "lnx", "md", "n64", "nds", "pbp", "pce", "rvz", "sfc", "smc", "smd", "ss", "v64",
    "wbfs", "wii", "ws", "wsc", "z64", "zip", "crt", "d2m", "d4m", "d6z", "d7z", "d80",
    "d82", "d8z", "g41", "g4z", "g64", "g6z", "nib", "p00", "prg", "sgx", "t64", "tap"
)

internal fun artworkStem(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return (if (ext in artworkRomExtensions || ext == "png") name.dropLast(ext.length + 1) else name)
        .replace(Regex("""(?i)\.nkit$"""), "").trim()
}

private val serialPattern = Regex(
    """\b((?:S[CL][A-Z][A-Z]|SLES|SCES|PAPX|PBPX))[-_ .]?(\d{3})[.]?(\d{2})\b""",
    RegexOption.IGNORE_CASE
)
private val wonderSwanSerialPattern = Regex("""(?i)\[(SWJ-[A-Z]{3}\d{3})]$""")
internal fun artworkSerial(name: String): String? = serialPattern.find(name)?.let {
    "${it.groupValues[1].uppercase(Locale.ROOT)}-${it.groupValues[2]}${it.groupValues[3]}"
} ?: wonderSwanSerialPattern.find(name)?.groupValues?.get(1)?.uppercase(Locale.ROOT)

private val regions = mapOf(
    "usa" to "us", "na" to "us", "north america" to "us", "europe" to "eu", "japan" to "jp", "world" to "wor", "australia" to "au",
    "france" to "fr", "germany" to "de", "spain" to "es", "italy" to "it", "korea" to "kr",
    "china" to "cn", "taiwan" to "tw", "brazil" to "br", "canada" to "ca", "asia" to "asi",
    "uk" to "uk", "united kingdom" to "uk", "netherlands" to "nl", "sweden" to "se"
)
private val releaseTag = Regex("""(?i)\(([^()]*)\)|\[([^\[\]]*)]""")
private val revisionTag = Regex("""(?i)(?:rev(?:ision)?[ ._-]*[a-z0-9.]+|v(?:er(?:sion)?)?[ ._-]*\d+(?:\.\d+)*)""")
private val discTag = Regex("""(?i)(?:disc|disk|cd|side)\s*([0-9]+|[a-d])(?:\s+of\s+\d+)?""")
private val languages = setOf("en", "fr", "de", "es", "it", "ja", "ko", "zh", "pt", "nl", "sv", "no", "da", "fi", "ru", "pl")
private val hardwareTags = setOf("ndsi enhanced", "sgb enhanced", "gb compatible", "rumble version", "pal", "ntsc")
private val goodToolsRegions = mapOf("u" to "us", "e" to "eu", "j" to "jp", "w" to "wor")
private val goodToolsRevision = Regex("""v1\.(\d)""", RegexOption.IGNORE_CASE)

internal data class ArtworkTitle(
    val title: String, val key: String, val region: Set<String>, val revision: String?, val disc: String?
)

internal fun artworkTitle(name: String): ArtworkTitle {
    val region = linkedSetOf<String>()
    var revision: String? = null
    var disc: String? = null
    val verifiedDump = "[!]" in name
    val stripped = releaseTag.replace(serialPattern.replace(artworkStem(name), "")) { match ->
        val tag = match.groupValues.drop(1).firstOrNull { it.isNotBlank() }.orEmpty().trim().lowercase(Locale.ROOT)
        val parts = tag.split(',').map(String::trim)
        when {
            tag.isEmpty() -> ""
            verifiedDump && tag == "!" && match.value.startsWith('[') -> ""
            verifiedDump && tag in goodToolsRegions && match.value.startsWith('(') -> {
                region.add(goodToolsRegions.getValue(tag)); ""
            }
            parts.all { it in regions } -> { region.addAll(parts.mapNotNull(regions::get)); "" }
            parts.all { it in languages } || tag in hardwareTags -> ""
            revisionTag.matches(tag) -> {
                revision = if (verifiedDump) goodToolsRevision.matchEntire(tag)?.let { "rev" + it.groupValues[1] }
                    ?: tag.replace(" ", "") else tag.replace(" ", "")
                ""
            }
            discTag.matches(tag) -> { disc = discTag.matchEntire(tag)?.groupValues?.get(1)?.trimStart('0'); "" }
            else -> match.value
        }
    }.trim().replace(Regex("\\s+"), " ")
    val title = if (stripped.endsWith(", The", true)) "The " + stripped.dropLast(5) else stripped
    val key = Normalizer.normalize(title.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
        .replace(Regex("\\p{M}+"), "").replace("'", "").replace("’", "")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    return ArtworkTitle(title, key, region, revision, disc)
}

private val serialTitles = mapOf(
    "SCUS-97328" to "Gran Turismo 4 (USA, Canada) (v1.01)",
    "SCES-51719" to "Gran Turismo 4 (Europe, Australia) (En,Fr,De,Es,It)"
)
private val lynxLegacyBoxNames = mapOf(
    "battlezone 2000 (1996)" to "Battlezone 2000 (USA, Europe)",
    "pinball jam (1992)" to "Pinball Jam (USA, Europe)"
)
private const val klonoaTitle = "Kaze no Klonoa - Moonlight Museum"
private const val beatmaniaSource = "Beatmania (1999-04-28)(Konami)[SWJ-KNM001]"
private const val beatmaniaCover = "beatmania for WonderSwan (Japan)"
private const val wormsTitle = "Worms - The Director's Cut"
internal fun GameFile.isCceSpaceInvaders() = platform == Platform.ATARI &&
    artworkStem(name).equals("Space Invaders (1983) (CCE) (C-820)", true)
private val wormsAliases = setOf("wormsdc", "wdc", "wdc30", "worms the directors cut 1996 team 17 aga",
    "worms the directors cut aga", "worms the directors cut")
private val amigaAliases = mapOf(
    "wdc" to "Worms - The Director's Cut", "wdc30" to "Worms - The Director's Cut",
    "bombfusion" to "Bomb Fusion", "pop" to "Prince of Persia", "lastninja" to "Last Ninja, The",
    "sotb" to "Shadow of the Beast"
)
internal data class AmigaArtworkRelease(
    val title: String, val year: Int, val publisher: String, val developer: String, val boxNames: List<String>
)
private val afterBurnerPackages = Regex(
    """(?i)^after[ _-]*burner(?:[ _-]?(88|89)|_v\d+(?:\.\d+)*_(88|89)(?=_[0-9]+\b))(?:_v\d+(?:\.\d+)*)?(?:_[a-z0-9]+)*$"""
)
internal fun amigaArtworkRelease(game: GameFile): AmigaArtworkRelease? {
    if (game.platform != Platform.AMIGA) return null
    val rom = java.io.File(game.path)
    val stems = listOf(artworkStem(game.name), artworkStem(rom.name)) +
        if (rom.isDirectory) rom.listFiles().orEmpty().asSequence().filter { it.extension.equals("slave", true) }
            .take(16).map { it.nameWithoutExtension }.toList() else emptyList()
    val ids = stems.mapNotNull { stem ->
        afterBurnerPackages.matchEntire(stem)?.groupValues?.drop(1)?.firstOrNull(String::isNotBlank)
    }.distinct()
    return when (ids.singleOrNull()) {
        "88" -> AmigaArtworkRelease("After Burner", 1988, "Activision", "Argonaut",
            listOf("After Burner", "Afterburner"))
        "89" -> AmigaArtworkRelease("After Burner 2", 1989, "Sega", "WeeBee",
            listOf("After Burner (USA) (Sega)", "After Burner 2"))
        else -> null
    }
}

internal fun amigaBases(name: String): List<String> {
    val stem = artworkStem(name)
    val clean = stem.replace(Regex("""(?i)_v(?:er)?\d+(?:\.\d+)*(?:_\d{2}_\d{4,})?(?=_|$)"""), "")
        .replace(Regex("""(?i)_(?:chip|fast|other)?\d+(?:k|mb)(?=_|$)"""), "")
        .replace('_', ' ').trim()
    val title = artworkTitle(clean).title
    val spaced = title.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ")
    val alias = amigaAliases[title.lowercase(Locale.ROOT)]
    return listOfNotNull(alias, title, spaced, title.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() })
        .filter(String::isNotBlank).distinct()
}

internal fun artworkNames(game: GameFile): List<String> {
    amigaArtworkRelease(game)?.let { return it.boxNames }
    if (game.isCceSpaceInvaders()) return listOf(artworkStem(game.name), "Space Invaders (USA)", "Space Invaders (Europe)")
    val name = artworkStem(game.name)
    val serial = if (game.platform in setOf(Platform.PS1, Platform.PS2)) {
        artworkSerial(game.name) ?: artworkSerial(game.path.substringAfterLast('/'))
    } else null
    val title = artworkTitle(name)
    // WHDLoad install versions are not sequel numbers. Prefer verified spelling
    // before bounded direct requests, whose GitHub paths are case-sensitive.
    val whdBox = if (game.platform == Platform.AMIGA) {
        when (name.replace(Regex("""(?i)_v\d+(?:\.\d+)*$"""), "").lowercase(Locale.ROOT)) {
            "mortalkombat" -> "Mortal Kombat"
            "princeofpersia" -> "Prince of Persia"
            else -> null
        }
    } else null
    val canonical = when {
        whdBox != null -> whdBox
        game.platform == Platform.WONDERSWAN && name.equals(beatmaniaSource, true) -> beatmaniaCover
        game.platform == Platform.AMIGA && artworkTitle(amigaBases(name).firstOrNull() ?: name).key in wormsAliases ->
            "$wormsTitle (Europe) (AGA)"
        game.platform == Platform.TURBOGRAFX && title.key == "ninja spirit" && title.region == setOf("us") ->
            "Ninja Spirit (USA)"
        game.platform == Platform.PS2 -> serialTitles[serial] ?: if (title.key == "gran turismo 4") when {
            title.region.all { it in setOf("us", "ca") } &&
                (title.revision == null || title.revision == "v1.01") -> serialTitles["SCUS-97328"]
            title.region.isNotEmpty() && title.region.all { it in setOf("eu", "au") } &&
                title.revision == null -> serialTitles["SCES-51719"]
            else -> null
        } else null
        game.platform == Platform.WONDERSWAN && artworkSerial(name) == "SWJ-BAN008" &&
            artworkTitle(name.substringBefore(" (")).key == artworkTitle(klonoaTitle).key ->
            "$klonoaTitle (Japan)"
        game.platform == Platform.LYNX -> lynxLegacyBoxNames[name.lowercase(Locale.ROOT)]
        else -> null
    }
    val rom = java.io.File(game.path)
    val filename = if (rom.isFile && rom.extension.lowercase(Locale.ROOT) in artworkRomExtensions) artworkStem(rom.name) else null
    val alias = when {
        game.platform == Platform.SATURN && artworkTitle(name).key == "sega rally" -> "Sega Rally Championship"
        game.platform == Platform.WONDERSWAN && artworkTitle(name).key == "beatmania" -> "beatmania for WonderSwan"
        game.platform == Platform.WONDERSWAN && wonderSwanSerialPattern.containsMatchIn(name) ->
            name.replace(Regex("""(?i)\[tr [a-z]{2}](?=\[SWJ-[A-Z]{3}\d{3}]$)"""), "")
        game.platform == Platform.LYNX -> name.replace(Regex("""\s*\((?:19|20)\d{2}\)$"""), "")
        else -> null
    }
    val withoutSerial = serialPattern.replace(name, "").replace(Regex("""\(\s*\)|\[\s*]"""), "").trim(' ', '-', '_')
    if (canonical == "$wormsTitle (Europe) (AGA)") return listOf(canonical, "$wormsTitle (Europe)")
    return (listOfNotNull(canonical, filename, name, withoutSerial, alias) +
        if (game.platform in setOf(Platform.AMIGA, Platform.C64)) amigaBases(name) else emptyList())
        .filter(String::isNotBlank).distinct()
}

internal fun directArtworkNames(names: List<String>): List<String> {
    val best = names.firstOrNull() ?: return emptyList()
    if ("[!]" in best) {
        val release = artworkTitle(best)
        val region = when (release.region.singleOrNull()) {
            "us" -> "USA"
            "eu" -> "Europe"
            "jp" -> "Japan"
            "wor" -> "World"
            else -> null
        }
        if (region != null && release.title.isNotBlank()) {
            val regional = "${release.title} ($region)"
            val revision = release.revision?.removePrefix("rev")?.takeIf { it.toIntOrNull()?.let { n -> n > 0 } == true }
            val exactRevision = revision?.let { "$regional (Rev $it)" }
            // A revisionless cover for the same explicit region is the next safe fallback.
            return (listOfNotNull(best, exactRevision, regional) + names).map(::sanitizeThumbnail).distinct().take(3)
        }
    }
    val withoutRevisionOrDisc = releaseTag.replace(best) {
        val tag = it.groupValues.drop(1).firstOrNull(String::isNotBlank).orEmpty().trim()
        if (revisionTag.matches(tag) || discTag.matches(tag)) "" else it.value
    }.trim().replace(Regex("\\s+"), " ")
    return (names + withoutRevisionOrDisc + artworkTitle(best).title).map(::sanitizeThumbnail)
        .filter(String::isNotBlank).distinct().take(3)
}

internal data class ArtworkMatch<T>(val choices: List<T> = emptyList(), val ambiguous: Boolean = false,
    val confidence: String? = null, val ranking: List<String> = emptyList())
internal data class ArtworkEntry<T>(val value: T, val filename: String) {
    val stem = artworkStem(filename)
    val title = artworkTitle(stem)
}

private val roman = Regex("""(?:ii|iii|iv|v|vi|vii|viii|ix|x|xi|xii|xiii|xiv|xv)""")
private val editionWords = setOf("edition", "deluxe", "special", "platinum", "gold", "remastered", "director",
    "cut", "arcade", "simulation", "mode", "demo", "beta", "prototype", "version")

// Single insertion, removal or substitution within one long word. Extra words and numeric changes never qualify.
private fun nearTitle(first: String, second: String): Boolean {
    val a = first.split(' ')
    val b = second.split(' ')
    if (a.size != b.size || a.size < 2) return false
    val different = a.indices.filter { a[it] != b[it] }
    if (different.size != 1) return false
    val (left, right) = different.single().let { a[it] to b[it] }
    if (minOf(left.length, right.length) < 5 || left.first() != right.first() ||
        listOf(left, right).any { word -> word.any(Char::isDigit) || roman.matches(word) || word in editionWords }) return false
    val (shorter, longer) = if (left.length <= right.length) left to right else right to left
    if (longer.length - shorter.length > 1) return false
    val index = shorter.indices.firstOrNull { shorter[it] != longer[it] } ?: return true
    return shorter.substring(index + if (shorter.length == longer.length) 1 else 0) == longer.substring(index + 1)
}

internal class ArtworkIndex<T>(entries: List<ArtworkEntry<T>>) {
    private val raw = entries.groupBy { it.stem }
    private val normalized = entries.groupBy { it.title.key }
    private val fuzzy = normalized.keys.groupBy(::fuzzyBucket)

    private fun fuzzyBucket(key: String) = key.firstOrNull() to key.count { it == ' ' }

    fun matchN64(retail: N64ArtworkRelease): ArtworkMatch<T> {
        val candidates = retail.keys.flatMap { normalized[it].orEmpty() }.distinctBy { it.value }
            .filter { it.title.region.isNotEmpty() && it.title.disc == null }
            .map { it to retail.score(it.title) }
            .sortedWith(compareByDescending<Pair<ArtworkEntry<T>, Int>> { it.second }.thenBy { it.first.filename })
            .take(4)
        val selected = candidates.firstOrNull()?.first ?: return ArtworkMatch()
        return ArtworkMatch(candidates.map { it.first.value }, confidence = retail.selection(selected.title),
            ranking = candidates.map { "${it.first.filename}=${it.second}" })
    }

    fun match(names: List<String>, allowFuzzy: Boolean = true, exactOnly: Boolean = false,
        equivalentReleases: Boolean = false): ArtworkMatch<T> {
        val exactReleaseMatches = mutableListOf<T>()
        for (name in names) {
            val exact = (raw[name].orEmpty() + raw[sanitizeThumbnail(name)].orEmpty()).distinctBy { it.value }
            if (exactOnly) {
                if (exact.size == 1) exactReleaseMatches += exact.single().value
                continue
            }
            if (exact.size > 1) return ArtworkMatch(ambiguous = true, confidence = "multiple exact catalogue entries",
                ranking = exact.take(4).map { it.filename })
            exact.singleOrNull()?.let { selected ->
                val alternatives = if (equivalentReleases) rank(selected.title,
                    normalized[selected.title.key].orEmpty().filter {
                        it.value != selected.value && it.title.region == selected.title.region &&
                            it.title.disc == selected.title.disc
                    }, true).choices else emptyList()
                return ArtworkMatch((listOf(selected.value) + alternatives).take(3), confidence = "exact filename")
            }
        }
        if (exactOnly) return ArtworkMatch(exactReleaseMatches.distinct().take(3), confidence = "verified release filename")
        val queries = names.map(::artworkTitle).filter { it.key.isNotEmpty() }
        for (query in queries) {
            val found = rank(query, normalized[query.key].orEmpty(), equivalentReleases)
            if (found.ambiguous || found.choices.isNotEmpty()) return found
        }
        if (allowFuzzy) for (query in queries.take(1)) {
            val near = fuzzy[fuzzyBucket(query.key)].orEmpty().asSequence().filter { nearTitle(query.key, it) }.take(2).toList()
            if (near.size > 1) return ArtworkMatch(ambiguous = true)
            if (near.size == 1) return rank(query, normalized[near.single()].orEmpty()).copy(confidence = "single-word typo")
        }
        return ArtworkMatch()
    }

    private fun rank(query: ArtworkTitle, entries: List<ArtworkEntry<T>>, equivalentReleases: Boolean = false): ArtworkMatch<T> {
        val ranked = entries.mapNotNull { entry ->
            val other = entry.title
            if (query.disc != null && other.disc != null && query.disc != other.disc) return@mapNotNull null
            if (query.disc == null && other.disc != null && other.disc != "1") return@mapNotNull null
            if (query.revision != null && other.revision != null && query.revision != other.revision &&
                equivalentReleases) return@mapNotNull null
            val sharedRegion = query.region.intersect(other.region)
            if (query.region.isNotEmpty() && other.region.isNotEmpty() && sharedRegion.isEmpty() &&
                "wor" !in other.region && "wor" !in query.region) return@mapNotNull null
            val regionScore = when {
                query.region.isNotEmpty() && query.region == other.region -> 40
                sharedRegion.isNotEmpty() -> 30
                "wor" in other.region -> 20
                other.region.isEmpty() -> 15
                else -> 10
            }
            val revisionScore = when {
                query.revision != null && query.revision == other.revision -> 8
                other.revision == null -> 4
                else -> 0
            }
            val discScore = if (query.disc == other.disc) 2 else 0
            entry to regionScore + revisionScore + discScore
        }.groupBy({ it.second }, { it.first })
        val best = ranked.maxByOrNull { it.key }?.value?.distinctBy { it.value }.orEmpty()
        // Only catalogue filenames with the same normalized identity and release region are
        // interchangeable. Keep equally plausible but different regions ambiguous.
        val sameRelease = best.firstOrNull()?.title?.let { selected ->
            equivalentReleases && best.all { it.title.region == selected.region && it.title.disc == selected.disc }
        } == true
        if (sameRelease) {
            val selected = best.first().title
            val choices = ranked.entries.sortedByDescending { it.key }.flatMap { (_, items) ->
                items.filter { it.title.region == selected.region && it.title.disc == selected.disc }
                    .sortedBy { it.filename }
            }.map { it.value }.distinct().take(3)
            return ArtworkMatch(choices, confidence = "equivalent catalogue release")
        }
        return when (best.size) {
            0 -> ArtworkMatch()
            1 -> ArtworkMatch(listOf(best.single().value), confidence = "normalized title / release")
            else -> ArtworkMatch(ambiguous = true, confidence = "distinct releases tied at ${ranked.keys.maxOrNull()}",
                ranking = best.take(4).map { it.filename })
        }
    }
}
