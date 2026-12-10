package com.blinkchase.arc

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

private const val screenApi = "https://api.screenscraper.fr/api2/"
internal val screenMediaHosts = setOf("api.screenscraper.fr", "www.screenscraper.fr", "screenscraper.fr")
private val mediaTypes = listOf("box-2D")
private val provider = ArtworkProvider.SCREENSCRAPER

internal class ScreenScraperCredentials(
    val developer: String, val developerPassword: String, val application: String,
    val user: String = "", val userPassword: String = ""
) {
    val configured get() = developer.isNotBlank() && developerPassword.isNotBlank() && application.isNotBlank()
    val hasUser get() = user.isNotBlank() && userPassword.isNotBlank()
    fun parameters() = buildMap {
        put("devid", developer)
        put("devpassword", developerPassword)
        put("softname", application)
        if (hasUser) {
            put("ssid", user)
            put("sspassword", userPassword)
        }
    }
}

internal data class ScreenRomIdentity(
    val name: String, val type: String, val size: Long, val hashes: Map<String, String>, val serial: String?
) {
    fun parameters() = hashes + mapOf("romnom" to name, "romtype" to type, "romtaille" to size.toString()) +
        (serial?.let { mapOf("serialnum" to it) } ?: emptyMap())
}

private val hashable = setOf("a26", "a78", "adf", "bin", "d64", "gb", "gba", "gbc", "gcm", "iso",
    "lnx", "md", "gen", "nds", "pce", "sfc", "smc", "ws", "wsc", "z64")
private const val maxHashBytes = 64 * 1024 * 1024L

internal suspend fun artworkRomIdentity(
    game: GameFile, openDocument: (String) -> InputStream?, documentName: String? = null
): ScreenRomIdentity? {
    val direct = File(game.path)
    val name = if (direct.isFile) direct.name else documentName ?: game.name
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val serial = if (game.platform in setOf(Platform.PS1, Platform.PS2)) artworkSerial(name) else null
    return try {
        if (extension == "zip" && direct.isFile) {
            ZipFile(direct).use { zip ->
                val playable = zip.entries().asSequence().filter { !it.isDirectory &&
                    it.name.substringAfterLast('.', "").lowercase(Locale.ROOT) in hashable + setOf("cue", "gdi", "chd", "rvz", "pbp") }
                    .take(2).toList()
                val entry = playable.singleOrNull() ?: return null
                val member = entry.name.substringAfterLast('/').substringAfterLast('\\')
                val memberExtension = member.substringAfterLast('.').lowercase(Locale.ROOT)
                if (memberExtension !in hashable || entry.crc < 0 || entry.size <= 0) return null
                // ZIP-directory CRC and size describe the uncompressed member, never the container.
                ScreenRomIdentity(member, romType(memberExtension), entry.size,
                    mapOf("crc" to entry.crc.toString(16).padStart(8, '0')), artworkSerial(member) ?: serial)
            }
        } else if (extension == "zip") {
            openDocument(game.path)?.use { identifyStreamZip(it, serial) }
        } else if (extension in hashable && (!direct.isFile || direct.length() in 1..maxHashBytes)) {
            val input = if (direct.isFile) direct.inputStream() else openDocument(game.path)
            input?.use { hashRom(it, name, extension, serial) }
        } else null
    } catch (_: IOException) { null } catch (_: SecurityException) { null }
}

private fun romType(extension: String) = if (extension in setOf("iso", "gcm")) "iso" else "rom"

private suspend fun identifyStreamZip(input: InputStream, serial: String?): ScreenRomIdentity? =
    ZipInputStream(input.buffered()).use { zip ->
        var budget = maxHashBytes
        var member: ScreenRomIdentity? = null
        val scratch = ByteArray(8192)
        repeat(64) {
            currentCoroutineContext().ensureActive()
            val entry = zip.nextEntry ?: return member
            val name = entry.name.substringAfterLast('/').substringAfterLast('\\')
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (!entry.isDirectory && ext in hashable) {
                if (member != null) return null
                member = hashRom(zip, name, ext, artworkSerial(name) ?: serial, budget) ?: return null
                budget -= member.size
            } else {
                if (!entry.isDirectory && ext in setOf("cue", "gdi", "chd", "rvz", "pbp", "wbfs", "zip", "7z")) return null
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = zip.read(scratch)
                    if (n < 0) break
                    budget -= n
                    if (budget < 0) return null
                }
            }
        }
        null
    }

private suspend fun hashRom(input: InputStream, name: String, extension: String, serial: String?,
    limit: Long = maxHashBytes): ScreenRomIdentity? {
    val md5 = MessageDigest.getInstance("MD5")
    val sha1 = MessageDigest.getInstance("SHA-1")
    val crc = CRC32()
    val buffer = ByteArray(64 * 1024)
    var size = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = input.read(buffer)
        if (n < 0) break
        size += n
        if (size > limit) return null
        crc.update(buffer, 0, n)
        md5.update(buffer, 0, n)
        sha1.update(buffer, 0, n)
    }
    if (size == 0L) return null
    return ScreenRomIdentity(name, romType(extension), size,
        mapOf("crc" to crc.value.toString(16).padStart(8, '0'), "md5" to md5.digest().hex(), "sha1" to sha1.digest().hex()),
        serial)
}

internal data class ScreenMedia(val url: String, val type: String)
internal data class ScreenMediaResult(val media: List<ScreenMedia> = emptyList(), val events: List<ArtworkEvent> = emptyList())

internal class ScreenScraperArtwork(
    private val root: File, private val http: ArtworkHttp, private val backoff: ArtworkBackoff,
    private val clock: () -> Long, private val identify: suspend (GameFile) -> ScreenRomIdentity?
) {
    private var configuration: ScreenScraperCredentials? = null
    private var intervalMs = 1200L
    private var nextRequest = 0L
    private var userChecked = false

    suspend fun find(game: GameFile, names: List<String>, system: LibretroSystem,
        credentials: ScreenScraperCredentials?, ahoyNinja: Boolean = false): ScreenMediaResult {
        if (credentials == null || !credentials.configured) return result(ArtworkOutcome.AUTH_REQUIRED)
        if (configuration !== credentials) {
            configuration = credentials
            intervalMs = 1200
            nextRequest = 0
            userChecked = false
            backoff.clearScreenScraper()
        }
        backoff.blocked(provider)?.let { return ScreenMediaResult(events = listOf(it)) }
        var event: ArtworkEvent? = null
        val release = amigaArtworkRelease(game)
        val matchNames = if (ahoyNinja) listOf("The Last Ninja") else names
        fun isExpectedRelease(candidate: JSONObject) = !ahoyNinja || supportsAhoyNinja(candidate)
        val base = mapOf("systemeid" to system.screenScraperId.toString())
        if (credentials.hasUser && !userChecked) {
            val (user, failure) = api("ssuserInfos.php", emptyMap(), credentials)
            userChecked = user != null
            if (failure?.outcome == ArtworkOutcome.AUTH_REQUIRED) return ScreenMediaResult(events = listOf(failure))
        }
        val identity = identify(game)
        if (identity != null && identity.hashes.isNotEmpty()) {
            val (response, failure) = api("jeuInfos.php", base + identity.parameters(), credentials)
            event = failure
            val found = response?.optJSONObject("jeu")?.takeIf { onSystem(it, system) }
            val verified = found?.let { verifiedRom(it, identity) }
            if (found != null && isExpectedRelease(found) && (verified == true || (supportsRelease(found, release) &&
                        gamesMatching(listOf(found), matchNames).choices.isNotEmpty()))) {
                val media = media(found, artworkTitle(names.first()).region, credentials)
                if (media.isNotEmpty()) return ScreenMediaResult(media)
            }
        }
        backoff.blocked(provider)?.let { return ScreenMediaResult(events = listOf(it)) }
        val title = matchNames.firstOrNull()?.let(::artworkTitle)?.title?.takeIf { it.isNotBlank() }
            ?: return result(ArtworkOutcome.NO_MATCH)
        val (response, failure) = api("jeuRecherche.php", base + ("recherche" to title), credentials)
        val candidates = objects(response?.optJSONArray("jeux")).filter { onSystem(it, system) }
        val matches = gamesMatching(candidates.filter { isExpectedRelease(it) && supportsRelease(it, release) }, matchNames)
        if (release != null && matches.choices.isEmpty() && candidates.isNotEmpty()) return result(ArtworkOutcome.AMBIGUOUS)
        if (matches.ambiguous) return result(ArtworkOutcome.AMBIGUOUS)
        var selected = matches.choices.singleOrNull()
            ?: return ScreenMediaResult(events = listOfNotNull(failure ?: event ?: ArtworkEvent(provider, ArtworkOutcome.NO_MATCH)))
        var media = media(selected, artworkTitle(names.first()).region, credentials)
        val selectedId = selected.optString("id")
        if (media.isEmpty() && selectedId.matches(Regex("\\d+"))) {
            val (detail, detailError) = api("jeuInfos.php", base + ("gameid" to selectedId), credentials)
            selected = detail?.optJSONObject("jeu")?.takeIf { onSystem(it, system) && isExpectedRelease(it) && it.optString("id") == selectedId }
                ?: return ScreenMediaResult(events = listOfNotNull(detailError ?: ArtworkEvent(provider, ArtworkOutcome.NO_MATCH)))
            media = media(selected, artworkTitle(names.first()).region, credentials)
        }
        return if (media.isEmpty()) result(ArtworkOutcome.NO_MATCH) else ScreenMediaResult(media)
    }

    private fun result(outcome: ArtworkOutcome) = ScreenMediaResult(events = listOf(ArtworkEvent(provider, outcome)))

    private suspend fun api(endpoint: String, parameters: Map<String, String>, credentials: ScreenScraperCredentials):
        Pair<JSONObject?, ArtworkEvent?> {
        beforeRequest()?.let { return null to it }
        val url = (screenApi + endpoint).toHttpUrl().newBuilder().apply {
            (credentials.parameters() + parameters + ("output" to "json")).forEach { (key, value) ->
                addQueryParameter(key, value)
            }
        }.build().toString()
        val temp = artworkTemp(root)
        try {
            val reply = http.get(url, temp, 2 * 1024 * 1024L, setOf("api.screenscraper.fr"))
            backoff.response(provider, reply)?.let { return null to it }
            if (reply.status != 200 || reply.tooLarge) return null to ArtworkEvent(provider, ArtworkOutcome.UNAVAILABLE)
            val data = JSONObject(temp.readText()).optJSONObject("response")
                ?: return null to ArtworkEvent(provider, ArtworkOutcome.UNAVAILABLE)
            data.optJSONObject("ssuser")?.let(::quota)
            return data to null
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            return null to backoff.networkFailure(provider)
        } catch (_: JSONException) {
            return null to ArtworkEvent(provider, ArtworkOutcome.UNAVAILABLE)
        } finally {
            temp.delete()
        }
    }

    suspend fun beforeRequest(): ArtworkEvent? {
        backoff.blocked(provider)?.let { return it }
        val wait = nextRequest - clock()
        if (wait > 0) delay(wait)
        nextRequest = clock() + intervalMs
        return null
    }

    private fun quota(user: JSONObject) {
        val perMinute = user.optInt("maxrequestspermin", user.optInt("maxrequestsperdmin"))
        if (perMinute > 0) {
            intervalMs = maxOf(1200, (60_000L + perMinute - 1) / perMinute)
            nextRequest = maxOf(nextRequest, clock() + intervalMs)
        }
        val totalLimit = user.optInt("maxrequestsperday")
        val missLimit = user.optInt("maxrequestskoperday")
        if ((totalLimit > 0 && user.optInt("requeststoday") >= totalLimit) ||
            (missLimit > 0 && user.optInt("requestskotoday") >= missLimit)) {
            backoff.defer(ArtworkEvent(provider, ArtworkOutcome.RATE_LIMITED), screenScraperQuotaResetMs())
        }
    }

    private fun onSystem(game: JSONObject, system: LibretroSystem): Boolean =
        game.optJSONObject("systeme")?.optInt("id") == system.screenScraperId && !game.optBoolean("notgame")

    private fun supportsRelease(game: JSONObject, release: AmigaArtworkRelease?): Boolean {
        if (release == null) return true
        val publisher = game.optJSONObject("editeur")?.optString("text") ?: game.optString("editeur")
        val developer = game.optJSONObject("developpeur")?.optString("text") ?: game.optString("developpeur")
        val year = release.year.toString()
        return publisher.contains(release.publisher, true) && developer.contains(release.developer, true) &&
            objects(game.optJSONArray("dates")).any { it.optString("text").startsWith(year) }
    }

    private fun supportsAhoyNinja(game: JSONObject): Boolean {
        val publisher = game.optJSONObject("editeur")?.optString("text") ?: game.optString("editeur")
        return !publisher.contains("System 3", true) &&
            (publisher.contains("Ahoy", true) || publisher.contains("Ion International", true)) &&
            objects(game.optJSONArray("dates")).any { it.optString("text").startsWith("1986") }
    }

    private fun verifiedRom(game: JSONObject, identity: ScreenRomIdentity): Boolean {
        val rom = game.optJSONObject("rom") ?: return false
        return identity.hashes.any { (kind, value) -> value.equals(rom.optString("rom$kind"), true) }
    }

    private fun gamesMatching(games: List<JSONObject>, names: List<String>): ArtworkMatch<JSONObject> {
        val entries = games.flatMap { game ->
            val titleEntries = objects(game.optJSONArray("noms"))
            val titleNames = titleEntries.mapNotNull { item ->
                val text = item.optString("text").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val region = when (item.optString("region")) {
                    "us" -> "USA"; "eu" -> "Europe"; "jp" -> "Japan"; "wor" -> "World"; else -> null
                }
                if (region == null) text else "$text ($region)"
            }
            (titleNames + game.optString("nom")).filter(String::isNotBlank).map { ArtworkEntry(game, it) }
        }
        return ArtworkIndex(entries).match(names, allowFuzzy = false)
    }

    private fun media(game: JSONObject, regions: Set<String>, credentials: ScreenScraperCredentials): List<ScreenMedia> =
        objects(game.optJSONArray("medias")).mapNotNull { item ->
            val type = item.optString("type")
            val typeRank = mediaTypes.indexOf(type)
            if (typeRank < 0) return@mapNotNull null
            val url = item.optString("url").toHttpUrlOrNull() ?: return@mapNotNull null
            if (!url.isHttps || url.host !in screenMediaHosts || url.port != 443 ||
                url.username.isNotEmpty() || url.password.isNotEmpty()) return@mapNotNull null
            val canonical = if (url.encodedPath == "/api2/mediaJeu.php") url.newBuilder().apply {
                listOf("devid", "devpassword", "softname", "ssid", "sspassword").forEach(::removeAllQueryParameters)
                credentials.parameters().forEach { (key, value) -> addQueryParameter(key, value) }
            }.build() else url
            val regionRank = when (item.optString("region")) {
                in regions -> 0; "wor" -> 1; "", "ss" -> 2; else -> 3
            }
            (typeRank * 4 + regionRank) to ScreenMedia(canonical.toString(), type)
        }.sortedBy { it.first }.map { it.second }.distinctBy { it.url }.take(5)

    private fun objects(array: JSONArray?): List<JSONObject> =
        if (array == null) emptyList() else (0 until minOf(array.length(), 128)).mapNotNull(array::optJSONObject)
}
