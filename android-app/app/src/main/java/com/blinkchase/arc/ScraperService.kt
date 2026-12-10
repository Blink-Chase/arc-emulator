package com.blinkchase.arc

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteException
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import android.util.Log
import com.blinkchase.arc.db.GameDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

internal data class ArtworkScrapeResult(
    val updated: Boolean = false, val available: Boolean = false, val events: List<ArtworkEvent> = emptyList(),
    val downloaded: Boolean = false, val identity: GameFile? = null
) {
    fun message(): String = when {
        updated -> "Artwork updated"
        available -> "Existing artwork retained"
        events.isEmpty() -> "Artwork checked recently"
        else -> events.distinctBy { it.provider to it.outcome }.joinToString(" · ") {
            "${it.provider.label}: ${it.outcome.label}"
        }
    }
}

internal data class ArtworkPass(
    val checked: Int = 0, val updated: Int = 0, val counts: Map<ArtworkEvent, Int> = emptyMap(),
    val nextRetry: Long? = null
) {
    val screenConfigurationRequired: Boolean get() = counts.keys.any {
        it.provider == ArtworkProvider.SCREENSCRAPER && it.outcome == ArtworkOutcome.AUTH_REQUIRED
    }
    fun message(): String = "$updated updated, $checked checked" +
        if (screenConfigurationRequired) " · ScreenScraper requires configuration" else ""
}

object ScraperService {
    private val requests = ArtworkRequestGate(retryMs = 15 * 60_000L, capacity = 2048)
    private val window = ArtworkWorkWindow()
    private val scanPass = kotlinx.coroutines.sync.Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val triggers = Channel<ArtworkTrigger>(Channel.CONFLATED)
    private val updates = ArtworkUpdates()
    private val cycles = ArtworkRetryCycles()
    private val resetRequested = java.util.concurrent.atomic.AtomicInteger()
    internal val updateStatus = updates.state
    internal val gameplayPaused = window.gameplayPaused
    private val commits = MutableSharedFlow<Int>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    internal val imageCommits = commits.asSharedFlow()
    private var automaticJob: Job? = null
    @Volatile private var connected = true
    @Volatile private var retryLedger: ArtworkRetryLedger? = null
    @Volatile private var credentials: ScreenScraperCredentials? = null
    @Volatile private var service: Service? = null
    private val recentLogs = mutableMapOf<ArtworkEvent, Long>()

    fun pauseForGameplay(): () -> Unit = window.pause()
    internal fun dismissUpdate(id: Long) = updates.dismiss(id)
    internal fun requestUpdate(reason: ArtworkTrigger) {
        if (reason == ArtworkTrigger.REFRESH) resetRequested.accumulateAndGet(1, ::maxOf)
        if (reason == ArtworkTrigger.CONFIGURATION) resetRequested.set(2)
        triggers.trySend(reason)
    }
    internal fun configureScreenScraper(value: ScreenScraperCredentials?) {
        credentials = value?.takeIf { it.configured }
        requests.clear()
        retryLedger?.clearMatching()
        requestUpdate(ArtworkTrigger.CONFIGURATION)
    }
    internal fun screenScraperConfiguration() = credentials

    private fun service(context: Context): Service = service ?: synchronized(this) {
        service ?: Service(context.applicationContext).also { service = it }
    }

    @Synchronized
    internal fun startAutomatic(context: Context, dao: GameDao): Job {
        automaticJob?.let { return it }
        val app = context.applicationContext
        retryLedger = ArtworkRetryLedger(app.getSharedPreferences("artwork_retry", Context.MODE_PRIVATE))
        watchNetwork(app)
        return scope.launch {
            launch {
                dao.getAllGames().artworkLibraryChanges().retryWhen { cause, _ ->
                    if (cause !is SQLiteException) return@retryWhen false
                    Log.e("ArcArtwork.Database", "Library observation deferred (${cause.javaClass.simpleName})")
                    delay(60_000)
                    true
                }.collect(::requestUpdate)
            }
            var nextRetry: Long? = null
            while (true) {
                val next = nextRetry
                val trigger = if (next == null || !connected) triggers.receive() else {
                    withTimeoutOrNull((next - System.currentTimeMillis()).coerceAtLeast(1000)) { triggers.receive() }
                        ?: ArtworkTrigger.RETRY
                }
                try {
                    nextRetry = repairLibrary(app, dao, automatic = trigger).nextRetry
                } catch (error: SQLiteException) {
                    Log.e("ArcArtwork.Database", "Library check failed (${error.javaClass.simpleName})")
                    nextRetry = System.currentTimeMillis() + 60_000L
                }
            }
        }.also { automaticJob = it }
    }

    private fun watchNetwork(context: Context) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        fun internetAvailable(): Boolean = manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        fun change() {
            val previous = connected
            connected = internetAvailable()
            if (connected && !previous) requestUpdate(ArtworkTrigger.CONNECTED)
        }
        try {
            connected = internetAvailable()
            manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = change()
                override fun onLost(network: Network) = change()
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    if (network == manager.activeNetwork) {
                        val previous = connected
                        connected = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        if (connected && !previous) requestUpdate(ArtworkTrigger.CONNECTED)
                    }
                }
            })
            change()
        } catch (_: SecurityException) { connected = true }
    }

    internal suspend fun scrapeGame(context: Context, game: GameFile, dao: GameDao, force: Boolean = false,
        retry: Boolean = false, trace: ArtworkTrace? = null):
        ArtworkScrapeResult = withContext(Dispatchers.IO) {
        requests.run(game.path, force || retry) {
            val current = trace ?: ArtworkTrace("manual-${game.id}")
            val found = withContext(current) {
                window.run { service(context).scrape(game, dao, force, credentials, connected) }
            }
            log(found, current.id)
            found
        }
    }

    internal suspend fun repairLibrary(context: Context, dao: GameDao, automatic: ArtworkTrigger? = null,
        progress: (Int, Int) -> Unit = { _, _ -> }): ArtworkPass {
        scanPass.lock()
        val id = automatic?.let { updates.begin(it == ArtworkTrigger.RETRY || it == ArtworkTrigger.CONNECTED) }
        try {
            val pass = withContext(Dispatchers.IO) { runLibraryPass(context, dao, id, automatic, progress) }
            return pass
        } catch (failure: Exception) {
            if (id != null) updates.clear(id)
            throw failure
        } finally {
            scanPass.unlock()
            if (automatic == null) requestUpdate(ArtworkTrigger.LIBRARY)
        }
    }

    private suspend fun runLibraryPass(context: Context, dao: GameDao, id: Long?, automatic: ArtworkTrigger?,
        progress: (Int, Int) -> Unit): ArtworkPass {
        val label = id?.toString() ?: "repair"
        Log.i("ArcArtwork.Queue", "op=$label start trigger=${automatic ?: "MANUAL_REPAIR"}")
        val latest = dao.getAllGamesSnapshot()
        val reset = resetRequested.getAndSet(0)
        if (reset == 2) cycles.reset(manual = false)
        else if (reset == 1 || automatic == null) cycles.reset(manual = true)
        cycles.retain(latest)
        val pending = mutableListOf<GameFile>()
        val ledger = retryLedger
        var skipped = 0
        var cooldown = 0
        var knownUnavailable = 0
        var authentication = 0
        var waiting = 0
        val unresolved = mutableListOf<String>()
        var rateCooldown = false
        var earliest: Long? = null
        fun next(deadline: Long) { earliest = earliest?.let { minOf(it, deadline) } ?: deadline }
        for (game in latest) {
            if (window.run { service(context).hasExistingArtwork(game) }) skipped++ else {
                val now = System.currentTimeMillis()
                val legacyRate = ledger?.read(game)?.takeIf { it.reason == ArtworkOutcome.RATE_LIMITED && it.deadline > now }
                var previous = cycles.get(game)
                if (previous != null && previous.reason != ArtworkOutcome.RATE_LIMITED &&
                    previous.evidence != window.run { service(context).catalogueRevision(game) }) {
                    cycles.remove(game)
                    previous = null
                }
                val deadline = legacyRate?.deadline ?: previous?.nextAt
                if ((previous == null && legacyRate == null) || (deadline != null && deadline <= now)) pending += game
                else {
                    val reason = legacyRate?.reason ?: requireNotNull(previous).reason
                    if (deadline != null) { next(deadline); waiting++ }
                    if (reason == ArtworkOutcome.NO_MATCH || reason == ArtworkOutcome.NO_VERIFIED_COVER) knownUnavailable++
                    else cooldown++
                    if (reason == ArtworkOutcome.AUTH_REQUIRED) authentication++
                    if (unresolved.size < 120) unresolved += "${artworkLogName(game.name)}=$reason"
                    rateCooldown = rateCooldown || reason == ArtworkOutcome.RATE_LIMITED
                    if (cooldown <= 120) Log.d("ArcArtwork.Queue",
                        "op=$label game=${artworkLogName(game.name)} platform=${game.platform} " +
                            "outcome=HELD reason=$reason retryAt=$deadline")
                }
            }
        }
        Log.i("ArcArtwork.Queue", "op=$label library=${latest.size} scheduled=${pending.size} existing=$skipped cooldown=$cooldown")
        if (id != null) updates.modify(id) { it.copy(phase = ArtworkPhase.PREPARING, total = pending.size,
            skipped = skipped, cooldown = cooldown, unavailable = knownUnavailable, libraryCount = latest.size) }
        val events = linkedMapOf<ArtworkEvent, Int>()
        var updated = 0
        var downloaded = 0
        var unavailable = knownUnavailable
        var deferred = 0
        var lastUi = 0L
        var lastActivity = 0L
        for ((i, scheduled) in pending.withIndex()) {
            val attempt = (cycles.get(scheduled)?.attempts ?: 0) + 1
            if (id != null) updates.modify(id) { it.copy(retryAttempt = attempt) }
            if (attempt > 1 && i < 120) Log.i("ArcArtwork.Queue", "op=$label/${scheduled.id} " +
                "game=${artworkLogName(scheduled.name)} retryAttempt=$attempt/3")
            val trace = ArtworkTrace("$label/${scheduled.id}") { provider, phase ->
                val now = System.nanoTime() / 1_000_000
                if (id != null && now - lastActivity >= 200) {
                    lastActivity = now
                    updates.modify(id) { it.copy(provider = provider, phase = phase) }
                }
            }
            val result = scrapeGame(context, scheduled, dao, retry = true, trace = trace)
            val game = result.identity ?: dao.getGameByPath(scheduled.path) ?: continue
            when {
                result.updated -> {
                    updated++
                    if (result.downloaded) downloaded++
                    cycles.remove(game)
                    ledger?.remove(game)
                    if (i < 120) Log.i("ArcArtwork", "op=${trace.id} game=${artworkLogName(game.name)} " +
                        "platform=${game.platform} outcome=COMMITTED providers=" +
                        result.events.distinct().joinToString { "${it.provider}/${it.outcome}/${it.status ?: "-"}" })
                }
                result.available -> { skipped++; cycles.remove(game); ledger?.remove(game) }
                else -> {
                    val retry = artworkRetry(result.events)
                    if (retry.reason == ArtworkOutcome.AUTH_REQUIRED) authentication++
                    if (unresolved.size < 120) unresolved += "${artworkLogName(game.name)}=${retry.reason}"
                    if (retry.unavailable) unavailable++ else deferred++
                    val revision = if (retry.reason == ArtworkOutcome.RATE_LIMITED) null
                        else window.run { service(context).catalogueRevision(game) }
                    val cycle = cycles.record(game, retry, revision)
                    cycle?.nextAt?.let { next(it); waiting++ }
                    if (i < 120 && cycle != null) trace.retry(game, cycle, System.currentTimeMillis())
                    if (i < 120) Log.i("ArcArtwork", "op=${trace.id} game=${artworkLogName(game.name)} " +
                        "platform=${game.platform} outcome=${if (retry.unavailable) "UNAVAILABLE" else "DEFERRED"} " +
                        "reason=${retry.reason} attempts=${cycle?.attempts ?: 0}/3 retryAt=${cycle?.nextAt} " +
                        "suspended=${cycle != null && cycle.nextAt == null} providers=" +
                        result.events.distinct().joinToString { "${it.provider}/${it.outcome}/${it.status ?: "-"}" })
                }
            }
            result.events.map { it.copy(retryAfterMs = null, blocked = false) }.distinct()
                .forEach { events[it] = (events[it] ?: 0) + 1 }
            val now = System.nanoTime() / 1_000_000
            if (id != null && (now - lastUi >= 250 || i + 1 == pending.size)) {
                lastUi = now
                updates.modify(id) { it.copy(processed = i + 1, downloaded = downloaded, local = updated - downloaded, skipped = skipped,
                    unavailable = unavailable, deferred = deferred) }
            }
            if (i % 10 == 0 || i + 1 == pending.size) progress(i + 1, pending.size)
            if (result.events.any { it.provider != ArtworkProvider.LOCAL && it.outcome != ArtworkOutcome.RETAINED }) delay(150)
        }
        if (id != null) {
            if (pending.isEmpty() && cooldown == 0 && unavailable == 0) updates.clear(id)
            else {
                val phase = when {
                    deferred == 0 && cooldown == 0 -> ArtworkPhase.COMPLETE
                    !connected -> ArtworkPhase.OFFLINE
                    else -> ArtworkPhase.DEFERRED
                }
                updates.modify(id) { it.copy(phase = phase, provider = null, authentication = authentication,
                    waitingToRetry = waiting, rateLimited = rateCooldown || events.keys.any { event -> event.outcome == ArtworkOutcome.RATE_LIMITED }) }
                if (phase == ArtworkPhase.COMPLETE && unavailable == 0) scope.launch { delay(5000); updates.clear(id) }
            }
        }
        Log.i("ArcArtwork.Queue", "op=$label finish processed=${pending.size} updated=$updated unavailable=$unavailable " +
            "deferred=$deferred cooldown=$cooldown unresolved=${unavailable + deferred + cooldown} existing=$skipped outcomes=" +
            events.entries.joinToString {
                "${it.key.provider.name}/${it.key.outcome.name}${it.key.status?.let { code -> "($code)" }.orEmpty()}=${it.value}"
            })
        unresolved.chunked(10).forEach { entries ->
            Log.i("ArcArtwork.Queue", "op=$label unresolvedGames=${entries.joinToString()}")
        }
        return ArtworkPass(pending.size, updated, events, earliest)
    }

    private fun log(result: ArtworkScrapeResult, id: String) {
        val now = System.nanoTime() / 1_000_000
        synchronized(recentLogs) {
            for (event in result.events) {
                if (event.outcome == ArtworkOutcome.RETAINED) continue
                val key = event.copy(retryAfterMs = null, blocked = false)
                val last = recentLogs[key]
                if (last != null && now - last < 60_000) continue
                recentLogs[key] = now
                ArtworkTrace.outcome(id, event)
            }
        }
    }

    internal class Service(
        private val context: Context,
        http: ArtworkHttp = ArtworkHttpClient(),
        private val store: ArtworkStore = ArtworkStore(File(context.filesDir, "library-artwork"))
    ) {
        private val limits = context.getSharedPreferences("artwork_provider_limits", Context.MODE_PRIVATE)
        private val lookup = ArtworkLookup(http, store, { System.nanoTime() / 1_000_000 },
            resolveSystem = ::systemForGame,
            identify = { game -> artworkRomIdentity(game, { document ->
                if (document.startsWith("content://")) context.contentResolver.openInputStream(Uri.parse(document)) else null
            }, documentFilename(game)) }, originalName = ::documentFilename,
            openDocument = { context.contentResolver.openInputStream(Uri.parse(it)) }, documentSize = { game ->
                if (!game.path.startsWith("content://")) -1L else runCatching {
                    context.contentResolver.query(Uri.parse(game.path), arrayOf(OpenableColumns.SIZE),
                        null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L }
                }.getOrNull() ?: -1L
            },
            localAlternative = { game, suffix -> publicLibraryArtwork(game.copy(name = "LASTNINJA.ahoy-1986.$suffix")) },
            backoffOverride = ArtworkBackoff({ System.nanoTime() / 1_000_000 },
                { limits.getLong(it.name, 0) }, { provider, deadline -> limits.edit().putLong(provider.name, deadline).apply() }))

        suspend fun catalogueRevision(game: GameFile) = lookup.catalogueRevision(game)

        private suspend fun systemForGame(game: GameFile): LibretroSystem? {
            val system = artworkSystem(game)
            if (game.platform != Platform.WONDERSWAN || system == wonderSwanColorSystem ||
                !game.path.startsWith("content://")) return system
            val filename = documentFilename(game) ?: return system
            if (filename.endsWith(".wsc", true)) return wonderSwanColorSystem
            if (!filename.endsWith(".zip", true)) return system
            return try {
                context.contentResolver.openInputStream(Uri.parse(game.path))?.use { stream ->
                    ZipInputStream(stream.buffered()).use { zip ->
                        val buffer = ByteArray(8192)
                        var budget = 2 * 1024 * 1024
                        repeat(64) {
                            currentCoroutineContext().ensureActive()
                            val entry = zip.nextEntry ?: return system
                            if (!entry.isDirectory && entry.name.endsWith(".wsc", true)) return wonderSwanColorSystem
                            if (!entry.isDirectory && entry.name.endsWith(".ws", true)) return system
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val size = zip.read(buffer)
                                if (size < 0) break
                                budget -= size
                                if (budget < 0) return system
                            }
                        }
                    }
                }
                system
            } catch (_: IOException) { system } catch (_: SecurityException) { system }
        }

        private fun documentFilename(game: GameFile): String? {
            if (!game.path.startsWith("content://")) return null
            return try {
                context.contentResolver.query(Uri.parse(game.path), arrayOf(OpenableColumns.DISPLAY_NAME),
                    null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }
        }

        suspend fun hasExistingArtwork(game: GameFile): Boolean {
            if (game.coverIssue() != null) return false
            if (connected && lookup.preferredReleaseMissing(game)) return false
            return hasLocalArtwork(game)
        }

        private suspend fun hasLocalArtwork(game: GameFile): Boolean {
            val reference = game.artworkReference()
            val assigned = localFile(reference)
            return if (assigned != null) !sharedGenericArtwork(game, assigned) && store.valid(assigned)
                else validContent(reference)
        }

        suspend fun scrape(game: GameFile, dao: GameDao, force: Boolean, credentials: ScreenScraperCredentials? = null,
            online: Boolean = true): ArtworkScrapeResult {
            val latest = dao.getGameByPath(game.path) ?: return ArtworkScrapeResult()
            return scrapeCurrent(latest, dao, force, credentials, online).copy(identity = latest)
        }

        private suspend fun scrapeCurrent(latest: GameFile, dao: GameDao, force: Boolean,
            credentials: ScreenScraperCredentials?, online: Boolean): ArtworkScrapeResult {
            val previous = latest.artworkReference()
            val assigned = localFile(previous)
            val badGeneric = assigned != null && sharedGenericArtwork(latest, assigned)
            val issue = latest.coverIssue()
            val retained = issue == null && !badGeneric && (assigned?.let(store::valid) == true || validContent(previous))
            val manual = !latest.hasAutomaticArtwork()
            if (issue != null) artworkTrace()?.detail("Match") { "action=RECOVER_BOXART existingType=${latest.artworkType} reason=$issue" }
            if (retained && (manual || (!force && (!online || !lookup.preferredReleaseMissing(latest))))) return retained()
            val local = discoverLocal(latest)
            if (local != null) {
                return install(latest, dao, ArtworkLookupResult(
                    StoredArtwork(local.absolutePath, ArtworkProvider.LOCAL, null, null),
                    listOf(ArtworkEvent(ArtworkProvider.LOCAL, ArtworkOutcome.DOWNLOADED))
                ))
            }
            if (!online) {
                val offline = listOf(ArtworkEvent(ArtworkProvider.LOCAL, ArtworkOutcome.OFFLINE))
                return if (retained) retained(offline) else ArtworkScrapeResult(events = offline)
            }
            val remoteManual = manual && previous?.startsWith("https://", true) == true
            val result = try {
                if (remoteManual) lookup.manualRemote(latest, requireNotNull(previous))
                else lookup.find(latest, credentials)
            } catch (_: IOException) {
                ArtworkLookupResult(events = listOf(ArtworkEvent(ArtworkProvider.LOCAL, ArtworkOutcome.STORAGE_FAILURE)))
            }
            return if (result.artwork != null) install(latest, dao, result)
            else if (retained) retained(result.events) else ArtworkScrapeResult(events = result.events)
        }

        private fun retained(events: List<ArtworkEvent> = emptyList()) = ArtworkScrapeResult(
            available = true, events = events + ArtworkEvent(ArtworkProvider.LOCAL, ArtworkOutcome.RETAINED)
        )

        private suspend fun install(game: GameFile, dao: GameDao, result: ArtworkLookupResult): ArtworkScrapeResult {
            val art = result.artwork ?: return ArtworkScrapeResult(events = result.events)
            currentCoroutineContext().ensureActive()
            val trace = currentCoroutineContext()[ArtworkTrace]
            val rows = try {
                dao.replaceArtwork(game.id, game.path, game.platform, game.coverUrl, game.artworkProvider,
                    art.reference, art.provider.name, art.source, art.type)
            } catch (failure: SQLiteException) {
                trace?.detail("Database") { "replace failed=${failure.javaClass.simpleName}" }
                val failureEvent = ArtworkEvent(ArtworkProvider.LOCAL, ArtworkOutcome.DATABASE_FAILURE)
                return ArtworkScrapeResult(available = hasExistingArtwork(game), events =
                    result.events.filterNot { it.outcome == ArtworkOutcome.DOWNLOADED } + failureEvent)
            }
            trace?.detail("Database") { "conditional update rows=$rows" }
            if (rows == 1) {
                store.removeReplaced(game.coverUrl, art.reference)
                trace?.let { ArtworkTrace.committed(game.id, it.id) }
                Log.i("ArcArtwork.Database", "op=${trace?.id} game=${artworkLogName(game.name)} " +
                    "platform=${game.platform} provider=${art.provider} type=${art.type} committed=true")
                commits.tryEmit(game.id)
                return ArtworkScrapeResult(updated = true, available = true, events = result.events,
                    downloaded = File(art.reference).parentFile == store.root)
            }
            val current = dao.getGameByPath(game.path)
            return if (current != null && hasExistingArtwork(current)) retained()
                else ArtworkScrapeResult(events = listOf(ArtworkEvent(ArtworkProvider.LOCAL, ArtworkOutcome.DATABASE_FAILURE)))
        }

        private suspend fun validContent(value: String?): Boolean {
            if (value?.startsWith("content://") != true) return false
            return try {
                val temp = artworkTemp(store.root)
                try {
                    val read = context.contentResolver.openInputStream(Uri.parse(value))?.use { stream ->
                        temp.outputStream().use { output ->
                            val buffer = ByteArray(8192)
                            var size = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = stream.read(buffer)
                                if (n < 0) break
                                size += n
                                if (size > artworkImageLimit) return false
                                output.write(buffer, 0, n)
                            }
                        }
                        true
                    } ?: false
                    read && androidImageFormat(temp) != null
                } finally { temp.delete() }
            } catch (_: IOException) { false } catch (_: SecurityException) { false }
        }

        private fun discoverLocal(game: GameFile): File? {
            publicLibraryArtwork(game).firstOrNull(store::valid)?.let { return it }
            val rom = File(game.path).takeIf { game.path.startsWith('/') }
            val name = artworkStem(game.name)
            if (name.isEmpty() || name.any { it == '/' || it == '\\' }) return null
            val bases = listOfNotNull(name, rom?.takeIf { !it.isDirectory }?.name?.let(::artworkStem)).distinct()
            val dirs = listOfNotNull(rom?.let { if (it.isDirectory) it else it.parentFile })
            for (directory in dirs) {
                for (base in bases) for (extension in localExtensions) {
                    File(directory, "$base.$extension").takeIf(store::valid)?.let { return it }
                }
            }
            val folder = rom?.let { if (it.isDirectory) it else it.parentFile } ?: return null
            for (generic in genericNames) {
                val file = File(folder, generic)
                if (file.isFile && !sharedGenericArtwork(game, file) && store.valid(file)) return file
            }
            return null
        }
    }

    fun getLibretroPlatform(platform: Platform): String? = libretroSystems[platform]?.playlist

    fun generateLibretroUrl(game: GameFile, nameOverride: String? = null, type: String = "Named_Boxarts"): String? =
        artworkSystem(game)?.original(type, nameOverride ?: artworkStem(game.name))

    fun fuzzyMatch(name: String): String = artworkTitle(name).title

    internal fun closestArtworkName(gameName: String, artworkNames: List<String>): String? {
        val index = ArtworkIndex(artworkNames.map { ArtworkEntry(it, it) })
        val title = artworkStem(gameName)
        val result = index.match(listOf(title))
        if (result.choices.isNotEmpty()) return result.choices.single()
        // The WonderSwan catalogue spells this specific title with a platform suffix.
        if (title.equals("beatmania", true) && artworkNames.count { artworkTitle(it).key.startsWith("beatmania ") } == 1) {
            return index.match(listOf("beatmania for WonderSwan"), allowFuzzy = false).choices.singleOrNull()
        }
        return null
    }

    internal fun amigaNameVariants(name: String): List<String> = amigaBases(name).flatMap { title ->
        listOf(title, "$title (Europe)", "$title (USA)", "$title (World)")
    }.distinct()
}

internal data class RetryRecord(val deadline: Long, val reason: ArtworkOutcome, val catalogue: Int?)
internal class ArtworkRetryLedger(private val prefs: SharedPreferences) {
    private fun key(game: GameFile) = java.security.MessageDigest.getInstance("SHA-256")
        .digest("${game.platform}\n${game.path}\n${game.name}".toByteArray()).hex()
    private val matchingPrefix = "match-$artworkMatchPolicy-"
    private val ratePrefix = "transport-rate-"

    fun read(game: GameFile): RetryRecord? {
        val id = key(game)
        val raw = prefs.getString(ratePrefix + id, null) ?: prefs.getString(matchingPrefix + id, null) ?: return null
        val fields = raw.split('|')
        if (fields.size != 3) return null
        val outcome = ArtworkOutcome.entries.firstOrNull { it.name == fields[1] } ?: return null
        return RetryRecord(fields[0].toLongOrNull() ?: return null, outcome, fields[2].toIntOrNull())
    }
    fun remove(game: GameFile) { prefs.edit().remove(matchingPrefix + key(game)).remove(ratePrefix + key(game)).apply() }
    fun clearMatching() {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith("match-") }.forEach { editor.remove(it) }
        editor.apply()
    }
    fun put(game: GameFile, record: RetryRecord) {
        val id = key(game)
        val rate = record.reason == ArtworkOutcome.RATE_LIMITED
        val prefix = if (rate) ratePrefix else matchingPrefix
        prefs.edit().remove((if (rate) matchingPrefix else ratePrefix) + id)
            .putString(prefix + id, "${record.deadline}|${record.reason}|${record.catalogue ?: ""}").apply()
    }
}

private val localExtensions = listOf("png", "jpg", "jpeg", "webp")
private val genericNames = listOf("cover", "boxart", "folder", "front").flatMap { base ->
    localExtensions.map { "$base.$it" }
}

internal fun publicLibraryArtwork(game: GameFile): Sequence<File> {
    val name = artworkStem(game.name)
    if (name.isEmpty() || name.any { it == '/' || it == '\\' }) return emptySequence()
    val covers = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "Arc/Covers")
    return sequenceOf(File(covers, game.platform.name), covers).flatMap { directory ->
        localExtensions.asSequence().map { File(directory, "$name.$it") }
    }
}

internal fun localFile(value: String?): File? = when {
    value == null -> null
    value.startsWith('/') -> File(value)
    value.startsWith("file://") -> Uri.parse(value).path?.let(::File)
    else -> null
}

internal fun GameFile.artworkReference(): String? =
    coverUrl?.takeIf(String::isNotBlank) ?: thumbnailUrl?.takeIf(String::isNotBlank)

internal fun GameFile.withPreferredArtwork(other: GameFile): GameFile {
    fun GameFile.rating(): Int {
        val reference = artworkReference() ?: return 0
        val file = localFile(reference)
        if (file != null) {
            if (!file.isFile || file.length() <= 0) return 0
            return if (artworkProvider == null || artworkProvider == ArtworkProvider.LOCAL.name) 4 else 3
        }
        return when {
            reference.startsWith("content://") -> 4
            legacyArtworkProvider(reference) != null -> 1
            reference.startsWith("https://", true) -> 2
            else -> 0
        }
    }
    return if (other.rating() > rating()) copy(coverUrl = other.coverUrl, thumbnailUrl = other.thumbnailUrl,
        artworkProvider = other.artworkProvider, artworkSourceUrl = other.artworkSourceUrl, artworkType = other.artworkType)
    else this
}

internal fun sharedGenericArtwork(game: GameFile, image: File): Boolean {
    if (image.name.lowercase() !in genericNames || !game.path.startsWith('/')) return false
    val rom = File(game.path)
    if (rom.isDirectory || image.parentFile != rom.parentFile) return false
    // A valid generic sibling belongs to this ROM only when the folder has a single playable title.
    val siblings = image.parentFile?.listFiles()?.filter(RomScanner::isScannableFile) ?: return true
    val identity = artworkTitle(rom.name).key
    return identity.isEmpty() || siblings.none { it.name == rom.name } ||
        siblings.any { artworkTitle(it.name).key != identity }
}
