package com.blinkchase.arc

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.zip.ZipFile

internal data class ArtworkLookupResult(val artwork: StoredArtwork? = null, val events: List<ArtworkEvent> = emptyList())
internal enum class ArtworkMatchKind { EXACT_RELEASE, SAME_GAME_REGIONAL_FALLBACK, SAME_GAME_STANDARD_COVER }

internal fun artworkSystem(game: GameFile): LibretroSystem? {
    if (game.platform != Platform.WONDERSWAN) return libretroSystems[game.platform]
    val path = if (game.path.startsWith("content://")) runCatching { URI(game.path).path }.getOrNull() ?: game.path
        else game.path
    val parts = path.replace('\\', '/').split('/', ':')
    if (parts.any { it.replace(Regex("[^A-Za-z]"), "").equals("WonderSwanColor", true) } ||
        path.substringBefore('?').endsWith(".wsc", true) || game.name.endsWith(".wsc", true)) return wonderSwanColorSystem
    if (game.name.endsWith(".zip", true) || game.path.endsWith(".zip", true)) {
        try {
            val file = File(game.path)
            if (file.isFile && ZipFile(file).use { zip ->
                    zip.entries().asSequence().take(8192).any { !it.isDirectory && it.name.endsWith(".wsc", true) }
                }) return wonderSwanColorSystem
        } catch (_: IOException) {
            // An unreadable archive can still have a matching title.
        }
    }
    return libretroSystems[game.platform]
}

internal fun legacyArtworkProvider(url: String?): ArtworkProvider? {
    val parsed = url?.toHttpUrlOrNull() ?: return null
    return when {
        parsed.host == thumbnailHost -> ArtworkProvider.ORIGINAL
        parsed.host == githubRawHost && parsed.pathSegments.firstOrNull() == "libretro-thumbnails" -> ArtworkProvider.GITHUB
        parsed.host in screenMediaHosts -> ArtworkProvider.SCREENSCRAPER
        else -> null
    }
}

internal class ArtworkLookup(
    private val http: ArtworkHttp, private val store: ArtworkStore, clock: () -> Long,
    wallClock: () -> Long = System::currentTimeMillis, catalogueExpiryMs: Long = catalogueTtl,
    private val resolveSystem: suspend (GameFile) -> LibretroSystem? = { artworkSystem(it) },
    private val originalName: (GameFile) -> String? = { null },
    private val openDocument: (String) -> java.io.InputStream? = { null },
    private val documentSize: (GameFile) -> Long = { -1 },
    private val localAlternative: (GameFile, String) -> Sequence<File> = { _, _ -> emptySequence() },
    backoffOverride: ArtworkBackoff? = null,
    identify: suspend (GameFile) -> ScreenRomIdentity? = { null }
) {
    private val backoff = backoffOverride ?: ArtworkBackoff(clock)
    private val catalogue = LibretroArtworkCatalogue(File(store.root, "catalogues"), http, backoff, wallClock, catalogueExpiryMs)
    private val screenScraper = ScreenScraperArtwork(store.root, http, backoff, clock, identify)
    suspend fun catalogueRevision(game: GameFile): Int? = resolveSystem(game)?.let { catalogue.cached(it)?.contentRevision }

    private fun inspect(game: GameFile): LocalRomMetadata {
        if (game.platform !in setOf(Platform.N64, Platform.C64)) return LocalRomMetadata()
        val direct = (if (game.path.startsWith("content://")) RomScanner.resolveToCanonicalPathStatic(game.path) else game.path)
            ?.let(::File)?.takeIf(File::isFile)
        if (direct != null) return localRomMetadata(direct.name, direct.length(), direct, openSibling = { name ->
            direct.parentFile?.resolve(name)?.takeIf(File::isFile)?.inputStream()
        })
        return localRomMetadata(originalName(game) ?: game.name, documentSize(game), open = { openDocument(game.path) })
    }

    fun preferredReleaseMissing(game: GameFile): Boolean {
        if (game.platform != Platform.N64 || !game.hasAutomaticArtwork()) return false
        val source = game.artworkSourceUrl?.toHttpUrlOrNull()?.pathSegments?.lastOrNull() ?: return false
        val metadata = inspect(game)
        val member = metadata.memberName?.let(::artworkStem) ?: return false
        val release = n64ArtworkRelease(listOf(member, artworkStem(game.name)), metadata.n64) ?: return false
        val cover = artworkTitle(source)
        val query = release.query
        // Libretro's five observed US Rev 1 entries link to the same retail cover.
        return query.region.isNotEmpty() && cover.region.isNotEmpty() && !release.matchesRegion(cover)
    }

    suspend fun find(game: GameFile, credentials: ScreenScraperCredentials?): ArtworkLookupResult {
        val system = resolveSystem(game) ?: return ArtworkLookupResult(events =
            listOf(ArtworkEvent(ArtworkProvider.ORIGINAL, ArtworkOutcome.NO_MATCH)))
        val trace = artworkTrace()
        val metadata = inspect(game)
        val ahoyNinja = game.platform == Platform.C64 && metadata.platform == Platform.C64 &&
            (metadata.ahoyNinja || metadata.info?.isAhoyNinja == true)
        if (!ahoyNinja && game.hasAmbiguousAhoyNinjaLabel()) {
            trace?.match("game=${artworkLogName(game.name)} release=UNVERIFIED outcome=AMBIGUOUS")
            return ArtworkLookupResult(events = listOf(ArtworkEvent(ArtworkProvider.LOCAL, ArtworkOutcome.AMBIGUOUS)))
        }
        if (ahoyNinja) trace?.match("game=The Last Ninja platform=C64 year=1986 publisher=Ahoy! gameBaseId=9747")
        val documentName = if (game.platform == Platform.N64) metadata.memberName ?: originalName(game) else null
        val names = if (ahoyNinja) ahoyNinjaArtworkNames else
            (listOfNotNull(documentName?.let(::artworkStem)) + artworkNames(game)).distinct()
        val release = amigaArtworkRelease(game)
        if (names.isEmpty()) return ArtworkLookupResult(events = listOf(ArtworkEvent(ArtworkProvider.ORIGINAL, ArtworkOutcome.NO_MATCH)))
        val n64 = if (game.platform == Platform.N64) n64ArtworkRelease(names, metadata.n64) else null
        val strict = release != null || game.isCceSpaceInvaders() || ahoyNinja
        val direct = if (ahoyNinja) names else n64?.direct(names) ?: directArtworkNames(names)
        trace?.match("game=${artworkLogName(game.name)} platform=${game.platform} identity=${n64?.title ?: release?.title ?: artworkTitle(names.first()).title}")
        trace?.detail("Match") {
            val title = n64?.query ?: artworkTitle(names.first())
            val filename = documentName ?: if (game.path.startsWith("content://")) game.name else File(game.path).name
            "game=${artworkLogName(game.name)} filename=${artworkLogName(filename)} normalized=${title.key} " +
                "platform=${game.platform} repo=${system.repository} " +
                "region=${title.region} revision=${title.revision} serial=${artworkSerial(game.name)} " +
                "identity=${release ?: n64} candidates=$direct"
        }
        val events = linkedSetOf<ArtworkEvent>()
        val original = ArtworkProvider.ORIGINAL
        val github = ArtworkProvider.GITHUB

        suspend fun tryOriginal(type: String): ArtworkLookupResult? {
            val originalBlock = backoff.blocked(original)
            if (originalBlock != null) { events += originalBlock; return null }
            trace?.provider(original, ArtworkPhase.UPDATING)
            val cached = catalogue.cached(system)
            val exact = cached?.match(type, names, exactOnly = strict, retail = n64)?.choices.orEmpty()
                .filter { n64 == null || n64.matchesRegion(artworkTitle(it.name)) }
                .map { system.originalExact(type, it.name) }
            val urls = exact + direct.map { system.original(type, it) } +
                if (ahoyNinja) emptyList() else listOfNotNull(legacyUrl(game, original, system, type, names))
            for (url in urls.distinct().take(4)) {
                val found = download(game, url, type, original, setOf(thumbnailHost))
                if (found.artwork != null) {
                    traceSelection(trace, game, n64, url, original)
                    return found.withEarlier(events)
                }
                events += found.events
                if (found.events.any(::stopProvider)) break
            }
            return null
        }

        var indexResult: CatalogueResult? = null
        suspend fun tryGithub(type: String): ArtworkLookupResult? {
            val githubBlock = backoff.blocked(github)
            if (githubBlock != null) { events += githubBlock; return null }
            trace?.provider(ArtworkProvider.GITHUB_CATALOGUE, ArtworkPhase.CATALOGUE)
            val index = indexResult ?: catalogue.get(system).also { indexResult = it }
            index.event?.let { events += it }
            trace?.provider(github, ArtworkPhase.FALLBACK)
            val matched = index.catalogue?.match(type, names, exactOnly = strict, retail = n64)
            trace?.detail("Match") {
                "type=$type confidence=${matched?.confidence ?: "none"} ambiguous=${matched?.ambiguous == true} " +
                    "file=${matched?.choices?.firstOrNull()?.name} ranking=${matched?.ranking}"
            }
            if (matched?.ambiguous == true) {
                events += ArtworkEvent(github, ArtworkOutcome.AMBIGUOUS)
                return null
            }
            val indexed = index.catalogue?.let { available ->
                matched?.choices.orEmpty().mapNotNull { path ->
                    if (!path.symlink) system.raw(path.path) else if (ahoyNinja) null else resolveLink(system, available, path, events)
                }
            }.orEmpty()
            val directUrls = if (index.catalogue == null || index.event != null) {
                direct.map { system.raw("$type/${sanitizeThumbnail(it)}.png") } +
                    if (ahoyNinja) emptyList() else listOfNotNull(legacyUrl(game, github, system, type, names))
            } else emptyList()
            val urls = indexed + directUrls
            for (url in urls.distinct().take(4)) {
                val found = download(game, url, type, github, setOf(githubRawHost))
                if (found.artwork != null) {
                    traceSelection(trace, game, n64, url, github)
                    return found.withEarlier(events)
                }
                events += found.events
                if (found.events.any(::stopProvider)) break
            }
            if (events.none { it.provider == github }) events += ArtworkEvent(github, ArtworkOutcome.NO_MATCH)
            return null
        }

        tryOriginal(primaryLibretroArtwork)?.let { return it }
        tryGithub(primaryLibretroArtwork)?.let { return it }
        if (credentials?.configured == true) trace?.provider(ArtworkProvider.SCREENSCRAPER, ArtworkPhase.FALLBACK)
        val media = screenScraper.find(game, names, system, credentials, ahoyNinja = ahoyNinja)
        events += media.events
        for (entry in media.media.filter { it.type == "box-2D" }) {
            val blocked = screenScraper.beforeRequest()
            if (blocked != null) {
                events += blocked
                break
            }
            val found = download(game, entry.url, entry.type, ArtworkProvider.SCREENSCRAPER, screenMediaHosts)
            if (found.artwork != null) return found.withEarlier(events)
            events += found.events
            if (found.events.any(::stopProvider)) break
        }
        if (ahoyNinja) {
            for ((suffix, type) in listOf("magazine" to "magazine_artwork", "title" to "Named_Titles", "gameplay" to "Named_Snaps")) {
                if (type != "magazine_artwork") {
                    tryOriginal(type)?.let { return it }
                    tryGithub(type)?.let { return it }
                }
                val local = installAhoyReference(game, suffix, type)
                if (local != null) {
                    trace?.match("provider=LOCAL type=$type storage=VALIDATED_AND_SAVED")
                    return local.withEarlier(events)
                }
            }
        }
        return ArtworkLookupResult(events = events.toList())
    }

    private suspend fun installAhoyReference(game: GameFile, suffix: String, type: String): ArtworkLookupResult? {
        val source = localAlternative(game, suffix).firstOrNull(store::valid) ?: return null
        val temp = artworkTemp(store.root)
        try {
            source.inputStream().use { input -> temp.outputStream().use { output ->
                val buffer = ByteArray(8192)
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > artworkImageLimit) return null
                    output.write(buffer, 0, read)
                }
            } }
            val saved = store.commit(temp, "${game.platform}:${game.path}", ArtworkProvider.LOCAL, source.toURI().toString(), type)
                ?: return null
            return ArtworkLookupResult(saved, listOf(ArtworkEvent(ArtworkProvider.LOCAL, ArtworkOutcome.DOWNLOADED)))
        } finally { temp.delete() }
    }

    suspend fun manualRemote(game: GameFile, url: String): ArtworkLookupResult {
        val parsed = url.toHttpUrlOrNull()
            ?: return ArtworkLookupResult(events = listOf(ArtworkEvent(ArtworkProvider.LOCAL, ArtworkOutcome.INVALID_IMAGE)))
        return download(game, url, null, ArtworkProvider.LOCAL, setOf(parsed.host))
    }

    private fun ArtworkLookupResult.withEarlier(events: Set<ArtworkEvent>) = copy(events = (events + this.events).toList())

    private fun traceSelection(trace: ArtworkTrace?, game: GameFile, retail: N64ArtworkRelease?, url: String,
        provider: ArtworkProvider) {
        val filename = url.toHttpUrlOrNull()?.pathSegments?.lastOrNull().orEmpty()
        val kind = when {
            game.isCceSpaceInvaders() && !artworkStem(filename).equals(artworkStem(game.name), true) -> ArtworkMatchKind.SAME_GAME_STANDARD_COVER
            retail != null && retail.query.region.isNotEmpty() && retail.query.region.none(artworkTitle(filename).region::contains) ->
                ArtworkMatchKind.SAME_GAME_REGIONAL_FALLBACK
            retail != null && (retail.query.region.isEmpty() || retail.query.revision != artworkTitle(filename).revision) ->
                ArtworkMatchKind.SAME_GAME_STANDARD_COVER
            else -> ArtworkMatchKind.EXACT_RELEASE
        }
        trace?.match("selected=${artworkLogName(filename)} provider=$provider match=$kind storage=VALIDATED_AND_SAVED")
    }

    private fun stopProvider(event: ArtworkEvent) =
        event.outcome in setOf(ArtworkOutcome.UNAVAILABLE, ArtworkOutcome.AUTH_REQUIRED,
            ArtworkOutcome.RATE_LIMITED, ArtworkOutcome.NETWORK_FAILURE, ArtworkOutcome.STORAGE_FAILURE)

    private fun legacyUrl(game: GameFile, provider: ArtworkProvider, system: LibretroSystem, type: String,
        names: List<String>): String? {
        val value = game.artworkReference() ?: return null
        if (legacyArtworkProvider(value) != provider) return null
        val url = value.toHttpUrlOrNull()?.takeIf { it.isHttps && it.query == null } ?: return null
        val parts = url.pathSegments
        val validPath = when (provider) {
            ArtworkProvider.ORIGINAL -> parts.size == 3 && parts[0] == system.playlist && parts[1] == type
            ArtworkProvider.GITHUB -> parts.size == 5 && parts[1] == system.repository &&
                parts[2] == system.branch && parts[3] == type
            else -> false
        }
        if (!validPath || !safeCataloguePath("$type/${parts.last()}")) return null
        val match = ArtworkIndex(listOf(ArtworkEntry(value, parts.last()))).match(names, allowFuzzy = false,
            exactOnly = amigaArtworkRelease(game) != null)
        return match.choices.singleOrNull()
    }

    private suspend fun resolveLink(system: LibretroSystem, index: LibretroCatalogue, path: CataloguePath,
        events: MutableSet<ArtworkEvent>): String? {
        var current = path
        val visited = mutableSetOf<String>()
        repeat(3) {
            if (!current.symlink) return system.raw(current.path)
            if (!visited.add(current.path)) return null
            if (backoff.blocked(ArtworkProvider.GITHUB) != null) return null
            val temp = artworkTemp(store.root)
            try {
                val response = http.get(system.raw(current.path), temp, 2048, setOf(githubRawHost))
                val event = backoff.response(ArtworkProvider.GITHUB, response)
                if (event != null || response.status != 200 || response.tooLarge) {
                    events += event ?: ArtworkEvent(ArtworkProvider.GITHUB, ArtworkOutcome.INVALID_IMAGE)
                    return null
                }
                val target = temp.readText().trim()
                // Only relative targets in the same checked-out catalogue and media category.
                if (target.startsWith('/') || target.any { it == '\\' || it.isISOControl() }) return null
                val parts = mutableListOf(current.path.substringBefore('/'))
                for (segment in target.split('/')) when (segment) {
                    "", "." -> Unit
                    ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
                    else -> parts += segment
                }
                if (parts.firstOrNull() != path.path.substringBefore('/')) return null
                current = index.get(parts.joinToString("/")) ?: return null
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                events += backoff.networkFailure(ArtworkProvider.GITHUB)
                return null
            } finally {
                temp.delete()
            }
        }
        return if (current.symlink) null else system.raw(current.path)
    }

    private suspend fun download(game: GameFile, url: String, type: String?, provider: ArtworkProvider,
        allowedHosts: Set<String>): ArtworkLookupResult {
        fun outcome(value: ArtworkOutcome, status: Int? = null) =
            ArtworkLookupResult(events = listOf(ArtworkEvent(provider, value, status)))
        val temp = try { artworkTemp(store.root) } catch (_: IOException) {
            return outcome(ArtworkOutcome.STORAGE_FAILURE)
        }
        try {
            val response = try { http.get(url, temp, artworkImageLimit, allowedHosts) } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                val failure = if (provider == ArtworkProvider.LOCAL) ArtworkEvent(provider, ArtworkOutcome.NETWORK_FAILURE)
                    else backoff.networkFailure(provider)
                return ArtworkLookupResult(events = listOf(failure))
            }
            backoff.response(provider, response)?.let { return ArtworkLookupResult(events = listOf(it)) }
            val mime = response.type?.substringBefore(';')?.trim()?.lowercase()
            if (response.tooLarge || response.status != 200 || (mime != null && !mime.startsWith("image/") &&
                    mime != "application/octet-stream")) {
                artworkTrace()?.detail("Storage") {
                    "rejected file=${ArtworkTrace.safeUrl(url)} reason=${if (response.tooLarge) "download size limit" else "non-image response"}"
                }
                return outcome(ArtworkOutcome.INVALID_IMAGE, response.status)
            }
            currentCoroutineContext().ensureActive()
            val saved = try {
                val safeSource = url.takeIf {
                    provider == ArtworkProvider.ORIGINAL || provider == ArtworkProvider.GITHUB
                }?.toHttpUrlOrNull()?.newBuilder()?.query(null)?.fragment(null)?.build()?.toString()
                store.commit(temp, "${game.platform}:${game.path}", provider, safeSource, type)
            } catch (_: IOException) { return outcome(ArtworkOutcome.STORAGE_FAILURE) }
            artworkTrace()?.detail("Storage") {
                val sizes = saved?.let {
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(it.reference, bounds)
                    " dimensions=${bounds.outWidth}x${bounds.outHeight} bytes=${File(it.reference).length()}"
                }.orEmpty()
                if (saved == null) "rejected file=${ArtworkTrace.safeUrl(url)} type=$mime bytes=${temp.length()} " +
                    "reason=${artworkValidationFailure(temp)}"
                else "decoded=true committed=true type=$type$sizes"
            }
            return if (saved == null) outcome(ArtworkOutcome.INVALID_IMAGE, response.status)
            else ArtworkLookupResult(saved, listOf(ArtworkEvent(provider, ArtworkOutcome.DOWNLOADED, response.status)))
        } finally {
            temp.delete()
        }
    }
}
