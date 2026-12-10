package com.blinkchase.arc

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

internal enum class ArtworkTrigger { LIBRARY, REFRESH, RETRY, CONNECTED, CONFIGURATION, DISPLAY }
internal enum class ArtworkPhase { CHECKING, PREPARING, CATALOGUE, UPDATING, FALLBACK, OFFLINE, DEFERRED, COMPLETE }

internal data class ArtworkUpdate(
    val id: Long, val phase: ArtworkPhase = ArtworkPhase.CHECKING, val provider: ArtworkProvider? = null,
    val total: Int? = null, val processed: Int = 0, val downloaded: Int = 0, val local: Int = 0, val skipped: Int = 0,
    val unavailable: Int = 0, val deferred: Int = 0, val dismissed: Boolean = false,
    val rateLimited: Boolean = false, val cooldown: Int = 0, val libraryCount: Int = 0,
    val authentication: Int = 0, val retryAttempt: Int = 0, val waitingToRetry: Int = 0
) {
    val remaining get() = unavailable + deferred + cooldown
    val coversAvailable get() = (libraryCount - remaining).coerceAtLeast(0)
    val running get() = phase in setOf(ArtworkPhase.CHECKING, ArtworkPhase.PREPARING, ArtworkPhase.CATALOGUE,
        ArtworkPhase.UPDATING, ArtworkPhase.FALLBACK)
    val percent get() = total?.takeIf { it > 0 }?.let { (100L * processed / it).toInt().coerceIn(0, 100) }
}

internal class ArtworkUpdates {
    private val counter = AtomicLong()
    private val current = MutableStateFlow<ArtworkUpdate?>(null)
    val state = current.asStateFlow()

    fun begin(resume: Boolean = false): Long {
        val next = counter.incrementAndGet()
        var id = next
        current.update { previous ->
            val reuse = resume && previous != null && previous.phase in setOf(ArtworkPhase.OFFLINE, ArtworkPhase.DEFERRED)
            id = if (reuse) requireNotNull(previous).id else next
            ArtworkUpdate(id, dismissed = reuse && previous.dismissed)
        }
        return id
    }

    fun modify(id: Long, change: (ArtworkUpdate) -> ArtworkUpdate) {
        current.update { if (it?.id == id) change(it) else it }
    }

    fun dismiss(id: Long) = modify(id) { it.copy(dismissed = true) }
    fun clear(id: Long) { current.update { if (it?.id == id) null else it } }
}

internal data class ArtworkRetry(val unavailable: Boolean, val afterMs: Long, val reason: ArtworkOutcome,
    val countsAttempt: Boolean = true)

internal data class ArtworkCycle(val attempts: Int, val nextAt: Long?, val reason: ArtworkOutcome, val evidence: Int?)

/** Process-owned, used under the library-pass lock. Only explicit refresh starts a new cycle. */
internal class ArtworkRetryCycles(private val clock: () -> Long = System::currentTimeMillis) {
    private val state = mutableMapOf<ArtworkLibraryEntry, ArtworkCycle>()
    private var lastReset: Long? = null

    fun reset(manual: Boolean) {
        val now = clock()
        if (manual && lastReset?.let { now - it < 15_000L } == true) return
        if (manual) lastReset = now
        state.clear()
    }

    fun get(game: GameFile): ArtworkCycle? = state[game.artworkEntry()]
    fun remove(game: GameFile) { state.remove(game.artworkEntry()) }
    fun retain(library: List<GameFile>) { state.keys.retainAll(library.map(GameFile::artworkEntry).toSet()) }

    fun record(game: GameFile, retry: ArtworkRetry, evidence: Int?): ArtworkCycle? {
        val previous = get(game)
        if (retry.reason == ArtworkOutcome.OFFLINE) return null
        val delay = retry.afterMs
        val attempts = (previous?.attempts ?: 0) + if (retry.countsAttempt && retry.reason != ArtworkOutcome.RATE_LIMITED) 1 else 0
        val next = when {
            retry.reason == ArtworkOutcome.RATE_LIMITED || !retry.countsAttempt -> clock() + delay
            delay > 0 && attempts < 3 -> clock() + if (attempts == 1) 30_000 else 60_000
            else -> null
        }
        return ArtworkCycle(attempts, next, retry.reason, evidence).also { state[game.artworkEntry()] = it }
    }
}

internal fun artworkRetry(events: List<ArtworkEvent>): ArtworkRetry {
    val outcome = listOf(ArtworkOutcome.OFFLINE, ArtworkOutcome.RATE_LIMITED, ArtworkOutcome.NETWORK_FAILURE,
        ArtworkOutcome.UNAVAILABLE, ArtworkOutcome.DATABASE_FAILURE, ArtworkOutcome.STORAGE_FAILURE,
        ArtworkOutcome.INVALID_IMAGE).firstOrNull { problem -> events.any { it.outcome == problem } }
    return when (outcome) {
        ArtworkOutcome.OFFLINE -> ArtworkRetry(false, 0, outcome)
        ArtworkOutcome.RATE_LIMITED -> ArtworkRetry(false, maxOf(
            events.mapNotNull { it.retryAfterMs }.maxOrNull()?.coerceIn(1000, 24 * 60 * 60_000L) ?: 0,
            if (events.any { it.status == 430 || it.status == 431 }) screenScraperQuotaResetMs() else 5 * 60_000L
        ), outcome)
        ArtworkOutcome.NETWORK_FAILURE, ArtworkOutcome.UNAVAILABLE -> {
            val temporary = events.filter { it.outcome in setOf(ArtworkOutcome.NETWORK_FAILURE, ArtworkOutcome.UNAVAILABLE) }
            val held = temporary.all { it.blocked }
            ArtworkRetry(false, if (held) temporary.mapNotNull { it.retryAfterMs }.minOrNull() ?: 30_000L else 30_000L,
                outcome, countsAttempt = !held)
        }
        ArtworkOutcome.DATABASE_FAILURE, ArtworkOutcome.STORAGE_FAILURE, ArtworkOutcome.INVALID_IMAGE ->
            ArtworkRetry(false, if (outcome == ArtworkOutcome.INVALID_IMAGE) 0L else 30_000L, outcome)
        else -> {
            when {
                events.any { it.outcome == ArtworkOutcome.NO_VERIFIED_COVER } ->
                    ArtworkRetry(true, 0, ArtworkOutcome.NO_VERIFIED_COVER)
                events.any { it.outcome == ArtworkOutcome.AMBIGUOUS } ->
                    ArtworkRetry(false, 0, ArtworkOutcome.AMBIGUOUS)
                events.any { it.outcome == ArtworkOutcome.AUTH_REQUIRED } ->
                    ArtworkRetry(false, 0, ArtworkOutcome.AUTH_REQUIRED)
                else -> ArtworkRetry(true, 0, ArtworkOutcome.NO_MATCH)
            }
        }
    }
}

private data class ArtworkLibraryEntry(val id: Int, val path: String, val name: String, val platform: Platform)
private fun GameFile.artworkEntry() = ArtworkLibraryEntry(id, path, name, platform)
internal fun Flow<List<GameFile>>.artworkLibraryChanges(): Flow<ArtworkTrigger> =
    map { games -> games.map(GameFile::artworkEntry) }
        .distinctUntilChanged().map { ArtworkTrigger.LIBRARY }
