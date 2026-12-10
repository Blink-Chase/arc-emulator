package com.blinkchase.arc

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/** A single lookup owner. Waiters share the result, and cancellation never counts as a miss. */
internal class ArtworkRequestGate(private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val retryMs: Long = 30 * 1000L, private val capacity: Int = 256) {
    private val active = mutableMapOf<String, CompletableDeferred<ArtworkScrapeResult?>>()
    private val misses = LinkedHashMap<String, Long>()
    @Synchronized fun acquire(key: String, force: Boolean): Boolean {
        val time = now()
        misses.entries.removeAll { time - it.value >= retryMs }
        if (key in active || (!force && key in misses)) return false
        active[key] = CompletableDeferred()
        return true
    }
    @Synchronized fun finish(key: String, success: Boolean?) {
        active.remove(key)?.complete(null)
        if (success == false) {
            misses.remove(key); misses[key] = now()
            while (misses.size > capacity) misses.remove(misses.keys.first())
        } else if (success == true) misses.remove(key)
    }
    @Synchronized fun clear() {
        misses.clear()
    }

    suspend fun run(key: String, force: Boolean, lookup: suspend () -> ArtworkScrapeResult): ArtworkScrapeResult {
        while (true) {
            currentCoroutineContext().ensureActive()
            val (owned, result) = synchronized(this) {
                val existing = active[key]
                if (existing != null) false to existing
                else if (acquire(key, force)) true to active.getValue(key)
                else return ArtworkScrapeResult()
            }
            if (!owned) {
                val shared = result.await()
                if (shared != null) return shared.copy(updated = false)
                continue
            }
            var answer: ArtworkScrapeResult? = null
            try {
                answer = lookup()
                return answer
            } finally {
                synchronized(this) {
                    result.complete(answer)
                    val miss = answer?.takeUnless { it.available }?.events?.let { events ->
                        events.isNotEmpty() && events.all {
                            it.outcome in setOf(ArtworkOutcome.NO_MATCH, ArtworkOutcome.AMBIGUOUS)
                        }
                    }
                    finish(key, if (answer?.available == true) true else if (miss == true) false else null)
                }
            }
        }
    }
}

/** A single global IO slot also bounds concurrent image decoding, hashing and catalogue expansion. */
internal class ArtworkWorkWindow {
    private class GameplayPause : CancellationException("Artwork suspended during gameplay")
    private val busy = Mutex()
    private val paused = MutableStateFlow(false)
    val gameplayPaused: kotlinx.coroutines.flow.StateFlow<Boolean> get() = paused
    private var owners = 0
    private var active: Deferred<*>? = null

    fun pause(): () -> Unit {
        synchronized(this) {
            owners++
            paused.value = true
            active?.cancel(GameplayPause())
        }
        val released = AtomicBoolean(false)
        return {
            if (released.compareAndSet(false, true)) synchronized(this) {
                owners--
                paused.value = owners > 0
            }
        }
    }

    suspend fun <T> run(work: suspend () -> T): T = busy.withLock {
        supervisorScope {
            while (true) {
                paused.first { !it }
                val request = synchronized(this@ArtworkWorkWindow) {
                    if (owners != 0) null else async(start = CoroutineStart.LAZY) { work() }.also { active = it }
                } ?: continue
                try {
                    return@supervisorScope request.await()
                } catch (_: GameplayPause) {
                    currentCoroutineContext().ensureActive()
                    // An interrupted request is retried after all gameplay pause owners release.
                } finally {
                    withContext(NonCancellable) {
                        request.join()
                        synchronized(this@ArtworkWorkWindow) { if (active == request) active = null }
                    }
                }
            }
            error("Unreachable")
        }
    }
}
