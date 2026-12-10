package com.blinkchase.arc

import android.util.Log
import kotlinx.coroutines.currentCoroutineContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal class ArtworkTrace(
    val id: String, private val activity: (ArtworkProvider, ArtworkPhase) -> Unit = { _, _ -> }
) : AbstractCoroutineContextElement(Key) {
    private var remaining = 42
    fun provider(provider: ArtworkProvider, phase: ArtworkPhase) {
        activity(provider, phase)
        if (phase == ArtworkPhase.FALLBACK && permitFallback(provider)) {
            Log.i("ArcArtwork", "op=$id fallback=${provider.name}")
        }
        detail(provider.tag) { "activity=$phase" }
    }

    fun match(message: String) {
        Log.i("ArcArtwork.Match", "op=$id " + DiagnosticPolicy.redact(message).replace('\n', ' ').replace('\r', ' ').take(400))
    }

    fun retry(game: GameFile, cycle: ArtworkCycle, now: Long) {
        val action = cycle.nextAt?.let { "retryInMs=${(it - now).coerceAtLeast(0)} retryAt=$it" }
            ?: "suspended=true triggerRequired=REFRESH_OR_NEW_SESSION_OR_NEW_EVIDENCE"
        Log.i("ArcArtwork.Queue", "op=$id game=${artworkLogName(game.name)} platform=${game.platform} " +
            "attempt=${cycle.attempts}/3 reason=${cycle.reason} $action")
    }

    fun detail(tag: String, message: () -> String) {
        if (!advanced || remaining <= 0 || !permitDetail()) return
        remaining--
        Log.d("ArcArtwork.$tag", "op=$id " + DiagnosticPolicy.redact(message()).replace('\n', ' ').replace('\r', ' ').take(700))
    }

    companion object Key : CoroutineContext.Key<ArtworkTrace> {
        @Volatile var advanced = false
        private var bucket = 0L
        private var lines = 0
        private val lastFallback = mutableMapOf<ArtworkProvider, Long>()
        private val lastStored = object : LinkedHashMap<Int, String>(128, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>?) = size > 128
        }
        private val imageEvents = object : LinkedHashMap<Pair<Int, Boolean>, String>(256, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<Int, Boolean>, String>?) = size > 256
        }
        @Synchronized private fun permitDetail(): Boolean {
            val current = System.nanoTime() / 60_000_000_000L
            if (current != bucket) { bucket = current; lines = 0 }
            return lines++ < 180
        }
        @Synchronized private fun permitFallback(provider: ArtworkProvider): Boolean {
            val time = System.nanoTime() / 1_000_000
            if (lastFallback[provider]?.let { time - it < 60_000 } == true) return false
            lastFallback[provider] = time
            return true
        }

        fun outcome(id: String, event: ArtworkEvent) {
            val message = "op=$id outcome=${event.outcome}" + event.status?.let { " HTTP=$it" }.orEmpty()
            val warning = event.outcome in setOf(ArtworkOutcome.UNAVAILABLE, ArtworkOutcome.RATE_LIMITED,
                ArtworkOutcome.NETWORK_FAILURE, ArtworkOutcome.DATABASE_FAILURE, ArtworkOutcome.STORAGE_FAILURE)
            if (warning) Log.w("ArcArtwork.${event.provider.tag}", message)
            else Log.i("ArcArtwork.${event.provider.tag}", message)
        }

        @Synchronized fun committed(gameId: Int, id: String) { lastStored[gameId] = id }
        @Synchronized fun image(gameId: Int, reference: String, success: Boolean, result: String) {
            if (!advanced || !permitDetail()) return
            val stamp = reference.hashCode().toString()
            if (imageEvents.put(gameId to success, stamp) == stamp) return
            val operation = lastStored[gameId] ?: "display/$gameId"
            Log.d("ArcArtwork.UI", "op=$operation image=${if (success) "displayed" else "failed"} result=$result")
        }

        fun safeUrl(value: String): String {
            val url = value.toHttpUrlOrNull() ?: return "<invalid-url>"
            if (url.host in screenMediaHosts) {
                val endpoint = url.encodedPath.takeIf { it in setOf("/api2/jeuInfos.php", "/api2/jeuRecherche.php",
                    "/api2/ssuserInfos.php", "/api2/mediaJeu.php") } ?: "/<media>"
                return "https://${url.host}$endpoint"
            }
            if (url.host !in setOf(thumbnailHost, githubApiHost, githubRawHost)) return "<manual-artwork-url>"
            return "https://${url.host}${url.encodedPath}"
        }
    }
}

internal val ArtworkProvider.tag: String get() = when (this) {
    ArtworkProvider.ORIGINAL -> "Libretro"
    ArtworkProvider.GITHUB -> "GitHub"
    ArtworkProvider.GITHUB_CATALOGUE -> "Catalog"
    ArtworkProvider.SCREENSCRAPER -> "ScreenScraper"
    ArtworkProvider.LOCAL -> "Storage"
}

internal suspend fun artworkTrace(): ArtworkTrace? = currentCoroutineContext()[ArtworkTrace]

internal fun artworkLogName(name: String): String {
    val leaf = name.substringAfterLast('/').substringAfterLast('\\')
    return DiagnosticPolicy.redact(leaf).replace('\r', ' ').replace('\n', ' ').take(180)
}
