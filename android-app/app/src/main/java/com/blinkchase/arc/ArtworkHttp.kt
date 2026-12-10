package com.blinkchase.arc

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal enum class ArtworkProvider(val label: String) {
    ORIGINAL("Libretro"), GITHUB("Libretro GitHub"), GITHUB_CATALOGUE("GitHub catalogue"),
    SCREENSCRAPER("ScreenScraper"), LOCAL("Local artwork")
}

internal enum class ArtworkOutcome(val label: String) {
    DOWNLOADED("Downloaded"), RETAINED("Existing artwork retained"), NO_MATCH("No matching artwork"),
    AMBIGUOUS("Ambiguous game match"), INVALID_IMAGE("Invalid image"), UNAVAILABLE("Provider unavailable"),
    AUTH_REQUIRED("Authentication required"), RATE_LIMITED("Rate limited"), NETWORK_FAILURE("Network failure"),
    STORAGE_FAILURE("Could not save artwork"), DATABASE_FAILURE("Could not update library"),
    OFFLINE("Waiting for internet"), NO_VERIFIED_COVER("No verified release cover")
}

internal data class ArtworkEvent(val provider: ArtworkProvider, val outcome: ArtworkOutcome, val status: Int? = null,
    val retryAfterMs: Long? = null, val blocked: Boolean = false)
internal data class ArtworkHttpResponse(
    val status: Int,
    val type: String? = null,
    val etag: String? = null,
    val retryAfterMs: Long? = null,
    val quotaExhausted: Boolean = false,
    val tooLarge: Boolean = false
)

internal interface ArtworkHttp {
    suspend fun get(
        url: String, destination: File, maxBytes: Long, allowedHosts: Set<String>,
        headers: Map<String, String> = emptyMap()
    ): ArtworkHttpResponse
}

internal class ArtworkHttpClient : ArtworkHttp {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()

    override suspend fun get(url: String, destination: File, maxBytes: Long, allowedHosts: Set<String>,
        headers: Map<String, String>): ArtworkHttpResponse = withContext(Dispatchers.IO) {
        val trace = artworkTrace()
        val began = System.nanoTime()
        var next = url.toHttpUrlOrNull() ?: return@withContext ArtworkHttpResponse(400)
        val tag = when (next.host) {
            thumbnailHost -> "Libretro"
            githubApiHost -> "Catalog"
            githubRawHost -> "GitHub"
            in screenMediaHosts -> "ScreenScraper"
            else -> "Storage"
        }
        var retryClosedConnection = true
        repeat(4) { hop ->
            currentCoroutineContext().ensureActive()
            if (!next.isHttps || next.host !in allowedHosts || next.port != 443 ||
                next.username.isNotEmpty() || next.password.isNotEmpty()) return@withContext ArtworkHttpResponse(400)
            val request = Request.Builder().url(next).header("User-Agent", "ArcEmulator/Artwork")
            headers.forEach { (name, value) -> request.header(name, value) }
            val call = client.newCall(request.build())
            val redirect = try { execute(call, next, destination, maxBytes, hop) } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                trace?.detail(tag) { "GET ${ArtworkTrace.safeUrl(url)} failure=${failure.javaClass.simpleName} elapsedMs=${(System.nanoTime() - began) / 1_000_000}" }
                if (!retryClosedConnection || (failure !is EOFException && failure.cause !is EOFException)) throw failure
                retryClosedConnection = false
                client.connectionPool.evictAll()
                return@repeat
            }
            redirect.second?.let {
                trace?.detail(tag) { "GET ${ArtworkTrace.safeUrl(url)} HTTP=${it.status} bytes=${destination.length()} " +
                    "elapsedMs=${(System.nanoTime() - began) / 1_000_000} oversized=${it.tooLarge}" }
                return@withContext it
            }
            next = redirect.first ?: return@withContext ArtworkHttpResponse(400)
        }
        ArtworkHttpResponse(400)
    }

    private suspend fun execute(call: Call, url: HttpUrl, destination: File, maxBytes: Long, hop: Int):
        Pair<HttpUrl?, ArtworkHttpResponse?> = coroutineScope {
        // Closing the call interrupts both connect and reads. The parent waits for the stream
        // to close before removing its temporary file.
        val finished = AtomicBoolean(false)
        val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { if (!finished.get()) call.cancel() }
        }
        try {
            call.execute().use { response ->
                val code = response.code
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val target = response.header("Location")?.let(url::resolve)
                    if (hop < 3 && target != null && (target.host == url.host || url.query == null)) {
                        return@coroutineScope target to null
                    }
                    return@coroutineScope null to ArtworkHttpResponse(400)
                }
                val rateReset = response.header("X-RateLimit-Reset")?.toLongOrNull()
                val exhausted = response.header("X-RateLimit-Remaining") == "0"
                val retry = response.header("Retry-After")?.let(::retryDelay)
                    ?: rateReset?.takeIf { exhausted }?.let { (it - System.currentTimeMillis() / 1000) * 1000 }
                val result = ArtworkHttpResponse(code, response.header("Content-Type"),
                    response.header("ETag"), retry, exhausted)
                val body = response.body
                if (code != 200 || body == null) return@coroutineScope null to result
                if (body.contentLength() > maxBytes) return@coroutineScope null to result.copy(tooLarge = true)
                body.byteStream().use { input ->
                    destination.outputStream().buffered().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > maxBytes) return@coroutineScope null to result.copy(tooLarge = true)
                            output.write(buffer, 0, count)
                        }
                        if (body.contentLength() >= 0 && total != body.contentLength()) throw IOException("Incomplete response")
                    }
                }
                null to result
            }
        } finally {
            finished.set(true)
            cancellation.cancel()
        }
    }

    private fun retryDelay(value: String): Long? = value.toLongOrNull()?.coerceIn(0, 86400)?.times(1000)
        ?: runCatching {
            java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", java.util.Locale.US).parse(value)
                ?.let { it.time - System.currentTimeMillis() }
        }.getOrNull()
}

internal class ArtworkBackoff(private val clock: () -> Long,
    private val rateDeadline: (ArtworkProvider) -> Long = { 0 },
    private val saveRateDeadline: (ArtworkProvider, Long) -> Unit = { _, _ -> },
    private val wallClock: () -> Long = System::currentTimeMillis) {
    private data class State(val event: ArtworkEvent, val until: Long)
    private val blocked = mutableMapOf<ArtworkProvider, State>()
    private var originalBadRequests = 0

    fun blocked(provider: ArtworkProvider): ArtworkEvent? {
        val rateRemaining = rateDeadline(provider) - wallClock()
        if (rateRemaining > 0) return ArtworkEvent(provider, ArtworkOutcome.RATE_LIMITED, retryAfterMs = rateRemaining, blocked = true)
        val state = blocked[provider] ?: return null
        val remaining = state.until - clock()
        if (remaining > 0) return state.event.copy(retryAfterMs = remaining, blocked = true)
        blocked.remove(provider)
        return null
    }

    fun response(provider: ArtworkProvider, response: ArtworkHttpResponse): ArtworkEvent? {
        val status = response.status
        if (provider == ArtworkProvider.ORIGINAL) {
            if (status == 400) originalBadRequests++ else originalBadRequests = 0
        }
        val outcome = when {
            status == 200 || status == 304 -> return null
            status == 404 || status == 410 -> ArtworkOutcome.NO_MATCH
            status == 429 || status == 430 || status == 431 ||
                (status == 403 && (response.quotaExhausted || response.retryAfterMs != null)) -> ArtworkOutcome.RATE_LIMITED
            provider == ArtworkProvider.SCREENSCRAPER && status == 403 -> ArtworkOutcome.AUTH_REQUIRED
            else -> ArtworkOutcome.UNAVAILABLE
        }
        val event = ArtworkEvent(provider, outcome, status, response.retryAfterMs)
        when {
            outcome == ArtworkOutcome.RATE_LIMITED ->
                defer(event, response.retryAfterMs ?: if (status == 430 || status == 431) screenScraperQuotaResetMs() else 60_000)
            outcome == ArtworkOutcome.AUTH_REQUIRED -> defer(event, 5 * 60_000L)
            status in 500..599 || status in setOf(401, 403, 405, 423, 426) -> defer(event, 60_000)
            provider == ArtworkProvider.ORIGINAL && originalBadRequests >= 2 -> defer(event, 90_000)
        }
        return event
    }

    fun networkFailure(provider: ArtworkProvider): ArtworkEvent =
        ArtworkEvent(provider, ArtworkOutcome.NETWORK_FAILURE).also { defer(it, 30_000) }

    fun defer(event: ArtworkEvent, delayMs: Long) {
        val delay = delayMs.coerceAtLeast(1_000)
        blocked[event.provider] = State(event, clock() + delay)
        if (event.outcome == ArtworkOutcome.RATE_LIMITED) {
            saveRateDeadline(event.provider, maxOf(rateDeadline(event.provider), wallClock() + delay))
        }
    }

    fun clearScreenScraper() {
        if (blocked[ArtworkProvider.SCREENSCRAPER]?.event?.outcome != ArtworkOutcome.RATE_LIMITED) {
            blocked.remove(ArtworkProvider.SCREENSCRAPER)
        }
    }
    fun catalogueRecovered() {
        if (blocked[ArtworkProvider.GITHUB_CATALOGUE]?.event?.outcome != ArtworkOutcome.RATE_LIMITED) {
            blocked.remove(ArtworkProvider.GITHUB_CATALOGUE)
        }
    }
}

internal fun screenScraperQuotaResetMs(): Long {
    val paris = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Europe/Paris"))
    val now = paris.timeInMillis
    paris.add(java.util.Calendar.DAY_OF_MONTH, 1)
    paris.set(java.util.Calendar.HOUR_OF_DAY, 0)
    paris.set(java.util.Calendar.MINUTE, 0)
    paris.set(java.util.Calendar.SECOND, 0)
    paris.set(java.util.Calendar.MILLISECOND, 0)
    return paris.timeInMillis - now
}
