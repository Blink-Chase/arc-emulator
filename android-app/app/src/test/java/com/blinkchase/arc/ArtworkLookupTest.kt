package com.blinkchase.arc

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.SocketTimeoutException
import javax.imageio.ImageIO

class ArtworkLookupTest {
    @get:Rule val tmp = TemporaryFolder()
    private val game = GameFile(name = "Pokémon - White Version 2 (USA)", path = "/roms/white2.nds", platform = Platform.DS)
    private val exactPath = "Named_Boxarts/Pokemon - White Version 2 (USA) (NDSi Enhanced).png"
    private val png by lazy { ByteArrayOutputStream().also { ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray() }
    private val credentials = ScreenScraperCredentials("fixture", "fixture password", "Fixture client")

    private data class Call(val url: String, val headers: Map<String, String>) {
        val host get() = url.toHttpUrl().host
        val path get() = url.toHttpUrl().encodedPath
        fun param(name: String) = url.toHttpUrl().queryParameter(name)
    }

    private class FakeHttp(val respond: suspend (Call, File) -> ArtworkHttpResponse) : ArtworkHttp {
        val calls = mutableListOf<Call>()
        override suspend fun get(url: String, destination: File, maxBytes: Long, allowedHosts: Set<String>,
            headers: Map<String, String>): ArtworkHttpResponse {
            val call = Call(url, headers)
            assertTrue(call.host in allowedHosts)
            calls += call
            return respond(call, destination)
        }
    }

    private fun png(file: File) = ArtworkHttpResponse(200, "image/png").also { file.writeBytes(png) }
    private fun json(file: File, value: String, etag: String? = null) =
        ArtworkHttpResponse(200, "application/json", etag).also { file.writeText(value) }

    private fun tree(path: String = exactPath, mode: String = "100644") =
        """{"truncated":false,"tree":[{"path":"$path","mode":"$mode","type":"blob"}]}"""

    private fun store(root: File) = ArtworkStore(root) { file ->
        runCatching { if (ImageIO.read(file) != null) "png" else null }.getOrNull()
    }

    private fun lookup(http: ArtworkHttp, root: File = tmp.newFolder(), clock: () -> Long = { 0L },
        expiry: Long = catalogueTtl, identity: ScreenRomIdentity? = null) =
        ArtworkLookup(http, store(root), clock, clock, expiry) { identity }

    @Test fun originalSuccessStopsAllFallbacks() = runBlocking {
        val http = FakeHttp { _, file -> png(file) }
        val result = lookup(http).find(game, credentials)
        assertEquals(ArtworkProvider.ORIGINAL, result.artwork?.provider)
        assertEquals(listOf(thumbnailHost), http.calls.map { it.host })
        assertTrue(http.calls.single().url.contains("Pok%C3%A9mon"))
        assertTrue(File(result.artwork!!.reference).isFile)
    }

    private suspend fun assertGithubFallback(originalStatus: Int?) {
        val http = FakeHttp { call, file ->
            when (call.host) {
                thumbnailHost -> originalStatus?.let(::ArtworkHttpResponse) ?: throw SocketTimeoutException()
                githubApiHost -> json(file, tree())
                githubRawHost -> png(file)
                else -> error("Unexpected fallback")
            }
        }
        val result = lookup(http).find(game, credentials)
        assertEquals(ArtworkProvider.GITHUB, result.artwork?.provider)
        assertEquals("/libretro-thumbnails/Nintendo_-_Nintendo_DS/master/$exactPath",
            http.calls.last().url.toHttpUrl().pathSegments.joinToString("/", prefix = "/"))
        assertEquals(1, http.calls.count { it.host == githubRawHost })
        assertTrue(http.calls.any { it.host == githubApiHost })
        assertTrue(http.calls.all { it.host in setOf(thumbnailHost, githubApiHost, githubRawHost) })
    }

    @Test fun original400FallsBackToGithub() = runBlocking { assertGithubFallback(400) }
    @Test fun original404FallsBackToGithub() = runBlocking { assertGithubFallback(404) }
    @Test fun originalTimeoutFallsBackToGithub() = runBlocking { assertGithubFallback(null) }

    @Test fun amigaPackagesFindOfficialBoxArtEvenWithoutACatalogue() = runBlocking {
        for ((folder, title) in listOf("MortalKombat_V0" to "Mortal Kombat", "PrinceOfPersia_v4" to "Prince of Persia")) {
            val fixture = GameFile(name = folder, platform = Platform.AMIGA, path = tmp.newFolder(folder).path)
            assertEquals(title, directArtworkNames(artworkNames(fixture)).first())
            for (indexed in listOf(false, true)) {
                val http = FakeHttp { call, file -> when (call.host) {
                    thumbnailHost -> ArtworkHttpResponse(404)
                    githubApiHost -> if (indexed) json(file, tree("Named_Boxarts/$title.png")) else throw SocketTimeoutException()
                    githubRawHost -> if (call.url.toHttpUrl().pathSegments.last() == "$title.png") png(file)
                        else ArtworkHttpResponse(404)
                    else -> error("Unexpected fallback")
                } }
                val result = lookup(http).find(fixture, null)
                assertEquals("$folder indexed=$indexed", ArtworkProvider.GITHUB, result.artwork?.provider)
                assertEquals("Named_Boxarts", result.artwork?.type)
                assertTrue(File(result.artwork!!.reference).isFile)
                assertFalse(http.calls.any { "Kombat%20II" in it.path || "Persia%202" in it.path })
            }
        }
    }

    @Test fun unverifiedDisplayNameCannotSelectSystemThreeForAhoy() = runBlocking {
        val http = FakeHttp { _, _ -> error("Unverified release") }
        val result = lookup(http).find(game.copy(platform = Platform.C64, name = "The Last Ninja"), null)
        assertNull(result.artwork)
        assertTrue(result.events.any { it.outcome == ArtworkOutcome.AMBIGUOUS })
    }

    private fun ahoyFixture(): GameFile {
        val archive = tmp.newFile("LASTNINJ_09747_01.zip")
        java.util.zip.ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("LASTNINJ.T64"))
            zip.write("C64 tape image file".toByteArray()); zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("VERSION.NFO"))
            zip.write("""Filename: l\LASTNINJ_09747_01.zip
                |Unique-ID: 9747
                |Name: Last Ninja, The
                |Published: 1986 Ahoy!/Ion International, Inc.
                |Coding: Cleveland M. Blakemore""".trimMargin().toByteArray())
            zip.closeEntry()
        }
        return game.copy(name = "LASTNINJA", path = archive.path, platform = Platform.C64)
    }

    @Test fun verifiedAhoyUsesExactTitleFallbackAfterTheBoxArtChain() = runBlocking {
        val title = "Named_Titles/${ahoyNinjaArtworkNames.first()}.png"
        val system3 = "Named_Boxarts/Last Ninja, The (USA).png"
        val fixture = ahoyFixture()
        val http = FakeHttp { call, file -> when (call.host) {
            thumbnailHost -> ArtworkHttpResponse(404)
            githubApiHost -> json(file, """{"tree":[{"path":"$system3","type":"blob"},{"path":"$title","type":"blob"}]}""")
            githubRawHost -> { assertTrue(call.url.toHttpUrl().pathSegments.last() == title.substringAfter('/')); png(file) }
            else -> error("Unexpected provider")
        } }
        val result = lookup(http).find(fixture, null)
        assertEquals("Named_Titles", result.artwork?.type)
        assertTrue(result.events.any { it.provider == ArtworkProvider.SCREENSCRAPER && it.outcome == ArtworkOutcome.AUTH_REQUIRED })
        assertTrue(http.calls.first().path.contains("Named_Boxarts"))
        assertFalse(http.calls.any { it.path.contains("Named_Snaps") })
        val source = result.artwork!!.source
        assertNull(fixture.copy(artworkProvider = "GITHUB", artworkType = "Named_Titles", artworkSourceUrl = source).coverIssue())
        assertNotNull(game.copy(platform = Platform.PS2, name = "Gran Turismo 4", artworkProvider = "GITHUB",
            artworkType = "Named_Titles", artworkSourceUrl = source).coverIssue())
    }

    @Test fun verifiedAhoyUsesExplicitLocalMagazineArtBeforeScreenshots() = runBlocking {
        val fixture = ahoyFixture()
        val magazine = tmp.newFile("magazine.png").apply { writeBytes(png) }
        val http = FakeHttp { call, file -> if (call.host == githubApiHost)
            json(file, tree("Named_Snaps/Last Ninja, The (USA).png")) else ArtworkHttpResponse(404) }
        val result = ArtworkLookup(http, store(tmp.newFolder()), { 0 }, localAlternative = { _, suffix ->
            if (suffix == "magazine") sequenceOf(magazine) else emptySequence()
        }).find(fixture, null)
        assertEquals("magazine_artwork", result.artwork?.type)
        assertEquals(ArtworkProvider.LOCAL, result.artwork?.provider)
        assertEquals(magazine.toURI().toString(), result.artwork?.source)
        assertTrue(magazine.isFile && File(result.artwork!!.reference).isFile)
        assertFalse(http.calls.any { it.path.contains("Named_Snaps") })
    }

    @Test fun ambiguousTapeNameCannotFallThroughToAStandardLastNinjaCover() = runBlocking {
        val http = FakeHttp { _, _ -> error("An unreadable tape must not be attributed to System 3 by filename") }
        val result = lookup(http).find(game.copy(name = "LASTNINJA", path = "/fixture/LASTNINJA.T64", platform = Platform.C64), null)
        assertEquals(ArtworkOutcome.AMBIGUOUS, result.events.single().outcome)
    }

    @Test fun cceSpaceInvadersUsesAtari2600StandardCoverOnlyAfterExactOriginalMiss() = runBlocking {
        val standard = "Named_Boxarts/Space Invaders (USA).png"
        val http = FakeHttp { call, file -> when (call.host) {
            thumbnailHost -> ArtworkHttpResponse(404)
            githubApiHost -> json(file, tree(standard))
            githubRawHost -> png(file)
            else -> error("Unexpected provider")
        } }
        val result = lookup(http).find(game.copy(name = "Space Invaders (1983) (CCE) (C-820)",
            path = "/fixture/game.a26", platform = Platform.ATARI), null)
        assertTrue(http.calls.first().url.toHttpUrl().pathSegments.last().contains("CCE"))
        assertTrue(result.artwork!!.source!!.contains("Atari_-_2600/master/Named_Boxarts/"))
        assertEquals("Space Invaders (USA).png", result.artwork.source!!.toHttpUrl().pathSegments.last())
    }

    @Test fun primaryArtworkUsesBoxArtsAndTriesAnotherVerifiedCandidateAfterInvalidImage() = runBlocking {
        val first = "Named_Boxarts/Gran Turismo 4 (USA) (En).png"
        val second = "Named_Boxarts/Gran Turismo 4 (USA) (En,Fr).png"
        val http = FakeHttp { call, file ->
            when (call.host) {
                thumbnailHost -> {
                    assertTrue("Named_Boxarts" in call.path)
                    ArtworkHttpResponse(404)
                }
                githubApiHost -> json(file, """{"tree":[{"path":"$first","type":"blob"},{"path":"$second","type":"blob"},
                    {"path":"Named_Snaps/Gran Turismo 4 (USA).png","type":"blob"}]}""")
                githubRawHost -> {
                    assertTrue("Named_Boxarts" in call.path)
                    if (call.url.toHttpUrl().pathSegments.last() == first.substringAfter('/')) {
                        ArtworkHttpResponse(200, "image/png").also { file.writeText("not an image") }
                    } else png(file)
                }
                else -> error("Unexpected provider")
            }
        }
        val ps2 = game.copy(name = "Gran Turismo 4 (USA)", platform = Platform.PS2, path = "/disc.chd")
        val result = lookup(http).find(ps2, null)
        assertEquals("Named_Boxarts", result.artwork?.type)
        assertTrue(result.events.any { it.outcome == ArtworkOutcome.INVALID_IMAGE })
        assertEquals(2, http.calls.count { it.host == githubRawHost })
    }

    @Test fun imageMimeCannotMakeHtmlAnImage() = runBlocking {
        val http = FakeHttp { call, file ->
            when (call.host) {
                thumbnailHost -> ArtworkHttpResponse(200, "image/png").also { file.writeText("<html>not artwork</html>") }
                githubApiHost -> json(file, tree())
                else -> png(file)
            }
        }
        val found = lookup(http).find(game, null)
        assertEquals(ArtworkProvider.GITHUB, found.artwork?.provider)
        assertTrue(found.events.any { it.provider == ArtworkProvider.ORIGINAL && it.outcome == ArtworkOutcome.INVALID_IMAGE })
    }

    @Test fun pngDiagnosticsDistinguishBadEndAndTruncatedImage() {
        val file = tmp.newFile()
        file.writeBytes(png)
        assertNull(pngValidationFailure(file))
        file.writeBytes(png + byteArrayOf(0))
        assertEquals("bytes after PNG end marker", pngValidationFailure(file))
        file.writeBytes(png.copyOf(png.size - 3))
        assertEquals("missing PNG end marker", pngValidationFailure(file))
    }

    @Test fun catalogueUsesExactUnicodeAndPercentFilenameWithoutDoubleEncoding() = runBlocking {
        val path = "Named_Boxarts/Pokémon - White Version 2 (USA) (NDSi Enhanced).png"
        val http = FakeHttp { call, file ->
            when (call.host) {
                thumbnailHost -> ArtworkHttpResponse(404)
                githubApiHost -> json(file, tree(path))
                else -> png(file)
            }
        }
        val result = lookup(http).find(game, null)
        assertNotNull(result.artwork)
        assertTrue(http.calls.last().url.contains("Pok%C3%A9mon"))
        assertFalse(http.calls.last().url.contains("%25C3"))
        assertEquals("R_Type_ 100%", sanitizeThumbnail("R:Type? 100%"))
        assertTrue(LibretroSystem("Sample", 1).raw("Named_Boxarts/X%20z.png").endsWith("X%2520z.png"))
    }

    @Test fun bothLibretroProvidersFailBeforeScreenScraperReturnsValidatedMedia() = runBlocking {
        val identity = ScreenRomIdentity("White 2.nds", "rom", 1024, mapOf("crc" to "deadbeef"), null)
        val http = FakeHttp { call, file ->
            when {
                call.host == thumbnailHost || call.host == githubRawHost -> ArtworkHttpResponse(404)
                call.host == githubApiHost -> json(file, tree())
                call.path.endsWith("jeuInfos.php") -> {
                    assertEquals("15", call.param("systemeid"))
                    assertEquals("White 2.nds", call.param("romnom"))
                    assertEquals("1024", call.param("romtaille"))
                    assertEquals("rom", call.param("romtype"))
                    assertEquals("deadbeef", call.param("crc"))
                    ArtworkHttpResponse(404)
                }
                call.path.endsWith("jeuRecherche.php") -> {
                    assertEquals("Pokémon - White Version 2", call.param("recherche"))
                    json(file, """{"response":{"jeux":[{"id":"2","systeme":{"id":"15"},
                        "noms":[{"text":"Pokemon White Version 2","region":"us"}],
                        "medias":[{"type":"box-2D","region":"jp","url":"https://api.screenscraper.fr/japan.png"},
                        {"type":"box-2D","region":"us","url":"https://api.screenscraper.fr/api2/mediaJeu.php?jeuid=2"}]}]}}""")
                }
                call.path.endsWith("mediaJeu.php") -> {
                    assertEquals("fixture password", call.param("devpassword"))
                    png(file)
                }
                else -> error("Unexpected media")
            }
        }
        val result = lookup(http, identity = identity).find(game, credentials)
        assertEquals(ArtworkProvider.SCREENSCRAPER, result.artwork?.provider)
        assertNull(result.artwork?.source)
        assertEquals("box-2D", result.artwork?.type)
        assertEquals("mediaJeu.php", http.calls.last().path.substringAfterLast('/'))
    }

    @Test fun screenScraperMissingCredentialsSkipsNetworkAndInvalidCredentialsBackOff() = runBlocking {
        val http = FakeHttp { _, _ -> ArtworkHttpResponse(403) }
        val scraper = lookup(http)
        val missing = scraper.find(game, null)
        assertTrue(missing.events.any { it.provider == ArtworkProvider.SCREENSCRAPER && it.outcome == ArtworkOutcome.AUTH_REQUIRED })
        assertFalse(http.calls.any { it.host in screenMediaHosts })
        val invalid = scraper.find(game, credentials)
        assertTrue(invalid.events.any { it.provider == ArtworkProvider.SCREENSCRAPER && it.outcome == ArtworkOutcome.AUTH_REQUIRED && it.status == 403 })
        scraper.find(game.copy(path = "/other.nds"), credentials)
        assertEquals(1, http.calls.count { it.host in screenMediaHosts })
    }

    @Test fun screenScraperQuotaStopsFurtherLookups() = runBlocking {
        val http = FakeHttp { call, _ -> ArtworkHttpResponse(if (call.host in screenMediaHosts) 430 else 404) }
        val scraper = lookup(http)
        repeat(2) {
            val result = scraper.find(game.copy(path = "/game$it.nds"), credentials)
            assertTrue(result.events.any { it.provider == ArtworkProvider.SCREENSCRAPER && it.outcome == ArtworkOutcome.RATE_LIMITED })
        }
        assertEquals(1, http.calls.count { it.host in screenMediaHosts })
    }

    @Test fun originalBackoffRecoversAndHonorsPriorityAfterExpiry() = runBlocking {
        var now = 0L
        var outage = true
        val http = FakeHttp { call, file ->
            when (call.host) {
                thumbnailHost -> if (outage) ArtworkHttpResponse(503) else png(file)
                githubApiHost -> json(file, tree())
                else -> png(file)
            }
        }
        val scraper = lookup(http, clock = { now })
        assertEquals(ArtworkProvider.GITHUB, scraper.find(game, null).artwork?.provider)
        outage = false
        assertEquals(ArtworkProvider.GITHUB, scraper.find(game, null).artwork?.provider)
        assertEquals(1, http.calls.count { it.host == thumbnailHost })
        now += 61_000
        assertEquals(ArtworkProvider.ORIGINAL, scraper.find(game, null).artwork?.provider)
    }

    @Test fun cataloguePersistsRevalidatesAndSurvivesRefreshFailure() = runBlocking {
        val root = tmp.newFolder()
        var now = 0L
        var apiCode = 200
        val http = FakeHttp { call, file ->
            when (call.host) {
                thumbnailHost -> ArtworkHttpResponse(404)
                githubApiHost -> if (apiCode == 200) json(file, tree(), "\"tree1\"") else {
                    assertEquals("\"tree1\"", call.headers["If-None-Match"])
                    ArtworkHttpResponse(apiCode)
                }
                else -> png(file)
            }
        }
        suspend fun restart() = lookup(http, root, { now }, 1000).find(game, null).artwork
        assertNotNull(restart())
        assertNotNull(restart())
        assertEquals(1, http.calls.count { it.host == githubApiHost })
        now = 1100
        apiCode = 304
        assertNotNull(restart())
        now = 2200
        apiCode = 503
        assertNotNull(restart())
        assertEquals(3, http.calls.count { it.host == githubApiHost })
    }

    @Test fun staleCatalogueMissStillTriesBoundedExactFilename() = runBlocking {
        var now = 0L
        val title = "New Fixture (USA)"
        val exact = "Named_Boxarts/$title.png"
        val http = FakeHttp { call, file ->
            when (call.host) {
                thumbnailHost -> ArtworkHttpResponse(404)
                githubApiHost -> if (now == 0L) json(file, tree()) else ArtworkHttpResponse(503)
                githubRawHost -> when (call.url.toHttpUrl().pathSegments.takeLast(2).joinToString("/")) {
                    exactPath, exact -> png(file)
                    else -> ArtworkHttpResponse(404)
                }
                else -> error("Unexpected provider")
            }
        }
        val scraper = lookup(http, clock = { now }, expiry = 1000)
        assertNotNull(scraper.find(game, null).artwork)
        now = 1100
        val newest = scraper.find(game.copy(name = title, path = "/new-fixture.nds"), null)
        assertEquals(ArtworkProvider.GITHUB, newest.artwork?.provider)
        assertEquals(exact, http.calls.last().url.toHttpUrl().pathSegments.takeLast(2).joinToString("/"))
        assertTrue(newest.events.any { it.provider == ArtworkProvider.GITHUB_CATALOGUE && it.status == 503 })
    }

    @Test fun rateLimitedCatalogueStillAllowsExactGoodToolsRegionFallback() = runBlocking {
        val cover = "Cruis'n USA (USA).png"
        val http = FakeHttp { call, file ->
            when (call.host) {
                githubApiHost -> ArtworkHttpResponse(403, quotaExhausted = true)
                githubRawHost -> if (call.url.toHttpUrl().pathSegments.last() == cover) png(file) else ArtworkHttpResponse(404)
                else -> ArtworkHttpResponse(404)
            }
        }
        val fixture = game.copy(name = "Cruis'n USA (U) (V1.2) [!]", platform = Platform.N64)
        val result = lookup(http).find(fixture, null)
        assertEquals(ArtworkProvider.GITHUB, result.artwork?.provider)
        assertEquals(cover, http.calls.last().url.toHttpUrl().pathSegments.last())
        assertEquals(1, http.calls.count { it.host == githubApiHost })
        assertTrue(http.calls.count { it.host == githubRawHost } <= 3)
    }

    @Test fun truncatedTreeIsRebuiltAndSafeSymlinkIsResolved() = runBlocking {
        val rootSha = "1".repeat(40)
        val typeSha = "2".repeat(40)
        val target = "Artwork % 2.png"
        val entry = exactPath.substringAfter('/')
        val http = FakeHttp { call, file ->
            when {
                call.host == thumbnailHost -> ArtworkHttpResponse(404)
                call.url.endsWith("?recursive=1") -> json(file, """{"sha":"$rootSha","truncated":true,"tree":[]}""")
                call.path.endsWith(rootSha) -> json(file, """{"tree":[{"path":"Named_Boxarts","type":"tree","sha":"$typeSha"}]}""")
                call.path.endsWith(typeSha) -> json(file, """{"tree":[
                    {"path":"$entry","type":"blob","mode":"120000"},
                    {"path":"$target","type":"blob","mode":"100644"}]}""")
                call.url.toHttpUrl().pathSegments.last() == entry ->
                    ArtworkHttpResponse(200, "text/plain").also { file.writeText(target) }
                call.url.toHttpUrl().pathSegments.last() == target -> png(file)
                else -> error("Unexpected request")
            }
        }
        assertNotNull(lookup(http).find(game, null).artwork)
        assertTrue(http.calls.last().url.endsWith("Artwork%20%25%202.png"))
    }

    @Test fun recursiveTreeTimeoutRecoversThroughSmallerTrees() = runBlocking {
        val leaf = "3".repeat(40)
        val http = FakeHttp { call, file ->
            when {
                call.host == thumbnailHost -> ArtworkHttpResponse(404)
                call.url.endsWith("?recursive=1") -> throw SocketTimeoutException()
                call.path.endsWith("/master") -> json(file, """{"tree":[{"path":"Named_Boxarts","type":"tree","sha":"$leaf"}]}""")
                call.path.endsWith(leaf) -> json(file, tree(exactPath.substringAfter('/')))
                else -> png(file)
            }
        }
        assertEquals(ArtworkProvider.GITHUB, lookup(http).find(game, null).artwork?.provider)
        assertEquals(3, http.calls.count { it.host == githubApiHost })
    }

    @Test fun titleMatchingRejectsSequelsAndAmbiguityAndPrefersRegionAndRevision() {
        fun match(query: String, vararg names: String) = ArtworkIndex(names.map { ArtworkEntry(it, it) }).match(listOf(query))
        assertTrue(match("Gran Turismo 4", "Gran Turismo 3 (USA)").choices.isEmpty())
        assertTrue(match("Pokémon White Version 2", "Pokemon White Version (USA)").choices.isEmpty())
        assertTrue(match("Final Fantasy IV", "Final Fantasy III").choices.isEmpty())
        assertTrue(match("Gran Turismo 2 (Arcade Mode)", "Gran Turismo 2 (Simulation Mode)").choices.isEmpty())
        assertTrue(match("Worms Director's Cut", "Worms").choices.isEmpty())
        assertTrue(match("Ridge Racer", "Ridge Racer (Japan)", "Ridge Racer (USA)").ambiguous)
        val exact = "Ridge Racer (Europe) (Rev 2) (En,Fr,De)"
        assertEquals(exact, match("Ridge Racer (Europe) (Rev 2)", "Ridge Racer (USA)", "Ridge Racer (Europe)", exact).choices.single())
    }

    @Test fun coalescingJoinsOwnerAndCancellingWaiterLeavesOwnerRunning() = runBlocking {
        val gate = ArtworkRequestGate()
        val start = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val owner = async {
            gate.run("game", false) {
                start.complete(Unit)
                release.await()
                ArtworkScrapeResult(updated = true, available = true)
            }
        }
        start.await()
        val waiter = async { gate.run("game", true) { error("Duplicate lookup") } }
        val cancelled = async { gate.run("game", false) { error("Duplicate lookup") } }
        yield()
        gate.clear()
        cancelled.cancelAndJoin()
        release.complete(Unit)
        assertTrue(owner.await().updated)
        assertTrue(waiter.await().available)
        assertFalse(waiter.await().updated)
    }

    @Test fun gameplayCancelsActiveWorkAndPreventsQueuedWorkUntilAllOwnersRelease() = runBlocking {
        val window = ArtworkWorkWindow()
        val started = CompletableDeferred<Unit>()
        val interrupted = CompletableDeferred<Unit>()
        var attempts = 0
        val active = async {
            window.run {
                if (++attempts == 1) {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { interrupted.complete(Unit) }
                }
                "completed"
            }
        }
        started.await()
        val release1 = window.pause()
        val release2 = window.pause()
        interrupted.await()
        val queued = async { window.run { "queued" } }
        release1()
        yield()
        assertFalse(queued.isCompleted)
        assertEquals(1, attempts)
        release2()
        assertEquals("completed", active.await())
        assertEquals("queued", queued.await())
        assertEquals(2, attempts)
    }
}
