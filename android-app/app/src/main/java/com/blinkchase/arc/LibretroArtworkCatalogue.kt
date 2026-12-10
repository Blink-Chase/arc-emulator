package com.blinkchase.arc

import com.google.gson.stream.JsonReader
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException

internal const val catalogueTtl = 7 * 24 * 60 * 60_000L
private const val treeLimit = 7 * 1024 * 1024L
private const val pathLimit = 70_000

internal data class CataloguePath(val path: String, val symlink: Boolean) {
    val name get() = path.substringAfter('/')
}

internal class LibretroCatalogue(val paths: List<CataloguePath>, val etag: String?, val checkedAt: Long) {
    private val byPath = paths.associateBy { it.path }
    private val byType = paths.groupBy { it.path.substringBefore('/') }.mapValues { (_, items) ->
        ArtworkIndex(items.map { ArtworkEntry(it, it.name) })
    }

    fun match(type: String, names: List<String>, exactOnly: Boolean = false, retail: N64ArtworkRelease? = null) =
        byType[type]?.let { if (retail == null) it.match(names, exactOnly = exactOnly, equivalentReleases = true)
            else it.matchN64(retail) } ?: ArtworkMatch()

    val contentRevision: Int by lazy { paths.hashCode() }
    fun get(path: String) = byPath[path]
}

internal data class CatalogueResult(val catalogue: LibretroCatalogue?, val event: ArtworkEvent? = null)

internal class LibretroArtworkCatalogue(
    private val root: File, private val http: ArtworkHttp, private val backoff: ArtworkBackoff,
    private val now: () -> Long = System::currentTimeMillis, private val ttlMs: Long = catalogueTtl
) {
    private val lock = Mutex()
    private val artworkCatalogCache = object : LinkedHashMap<String, LibretroCatalogue>(4, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LibretroCatalogue>?) = size > 4
    }
    private val retryAt = mutableMapOf<String, Pair<Long, ArtworkEvent>>()
    private val provider = ArtworkProvider.GITHUB_CATALOGUE

    private fun cacheKey(system: LibretroSystem) = system.repository + "-" + artworkSegment(system.branch)
    private fun cached(key: String, file: File) = artworkCatalogCache[key] ?: read(file)?.also { artworkCatalogCache[key] = it }

    suspend fun cached(system: LibretroSystem): LibretroCatalogue? = lock.withLock {
        val key = cacheKey(system)
        cached(key, File(root, "$key.idx"))
    }

    suspend fun get(system: LibretroSystem): CatalogueResult = lock.withLock {
        currentCoroutineContext().ensureActive()
        val key = cacheKey(system)
        val file = File(root, "$key.idx")
        val cached = cached(key, file)
        val trace = artworkTrace()
        trace?.detail("Catalog") { "repo=${system.repository} cache=${when {
            cached == null -> "miss"
            now() - cached.checkedAt in 0 until ttlMs -> "hit"
            else -> "stale"
        }}" }
        if (cached != null && now() - cached.checkedAt in 0 until ttlMs) return@withLock CatalogueResult(cached)
        backoff.blocked(provider)?.let { return@withLock CatalogueResult(cached, it) }
        retryAt[key]?.takeIf { it.first > now() }?.let { return@withLock CatalogueResult(cached, it.second) }
        val result = try {
            refresh(system, cached)
        } catch (_: IOException) {
            CatalogueResult(cached, backoff.networkFailure(provider))
        } catch (_: IllegalStateException) {
            CatalogueResult(cached, ArtworkEvent(provider, ArtworkOutcome.UNAVAILABLE))
        }
        val fresh = result.catalogue
        trace?.detail("Catalog") { "entries=${fresh?.paths?.size ?: 0} complete=${fresh != null} " +
            "staleReuse=${result.event != null && fresh != null} outcome=${result.event?.outcome ?: "ready"}" }
        if (result.event == null && fresh != null) {
            artworkCatalogCache[key] = fresh
            try { write(file, fresh) } catch (_: IOException) {
                return@withLock CatalogueResult(fresh, ArtworkEvent(provider, ArtworkOutcome.STORAGE_FAILURE))
            }
            retryAt.remove(key)
        } else if (result.event != null) {
            retryAt[key] = now() + 60_000 to result.event
        }
        result
    }

    private suspend fun refresh(system: LibretroSystem, cached: LibretroCatalogue?): CatalogueResult {
        val base = "https://$githubApiHost/repos/libretro-thumbnails/${system.repository}/git/trees/"
        val headers = mapOf("Accept" to "application/vnd.github+json", "X-GitHub-Api-Version" to "2022-11-28")
        val conditional = cached?.etag?.let { headers + ("If-None-Match" to it) } ?: headers
        val initial = try {
            request(base + artworkSegment(system.branch) + "?recursive=1", conditional)
        } catch (_: SocketTimeoutException) {
            currentCoroutineContext().ensureActive()
            // A large recursive tree can time out while smaller requests for the same repo succeed.
            TreeResult(ArtworkHttpResponse(0), timedOut = true)
        }
        if (initial.response.status == 304 && cached != null) {
            return CatalogueResult(LibretroCatalogue(cached.paths, cached.etag, now()))
        }
        val tree = initial.tree
        // Large recursive requests can time out on GitHub even when the top-level tree is healthy.
        val leafRefresh = initial.timedOut || tree?.truncated == true || initial.response.tooLarge ||
            initial.response.status in setOf(500, 502, 504)
        if (leafRefresh) artworkTrace()?.detail("Catalog") {
            "recursive timeout=${initial.timedOut} truncated=${tree?.truncated} HTTP=${initial.response.status} recovery=subtrees"
        }
        if (initial.event != null && !leafRefresh) return CatalogueResult(cached, initial.event)
        val paths = if (!leafRefresh) tree?.paths ?: return unavailable(cached) else {
            val rootRef = tree?.sha?.takeIf { it.matches(sha) } ?: artworkSegment(system.branch)
            val top = request(base + rootRef, headers)
            top.event?.let { return CatalogueResult(cached, it) }
            val directories = top.tree?.takeUnless { it.truncated }?.directories ?: return unavailable(cached)
            val complete = mutableListOf<CataloguePath>()
            for ((type, directorySha) in directories) {
                val next = request(base + directorySha, headers, type)
                next.event?.let { return CatalogueResult(cached, it) }
                val subtree = next.tree?.takeUnless { it.truncated } ?: return unavailable(cached)
                complete += subtree.paths
                if (complete.size > pathLimit) return unavailable(cached)
            }
            complete
        }
        if (paths.isEmpty()) return unavailable(cached)
        backoff.catalogueRecovered()
        return CatalogueResult(LibretroCatalogue(paths, initial.response.etag?.takeIf { initial.response.status == 200 }, now()))
    }

    private fun unavailable(cached: LibretroCatalogue?) =
        CatalogueResult(cached, ArtworkEvent(provider, ArtworkOutcome.UNAVAILABLE))

    private data class Tree(
        val sha: String?, val truncated: Boolean, val paths: List<CataloguePath>, val directories: Map<String, String>
    )
    private data class TreeResult(
        val response: ArtworkHttpResponse, val tree: Tree? = null, val event: ArtworkEvent? = null, val timedOut: Boolean = false
    )
    private val sha = Regex("[0-9a-f]{40}")

    private suspend fun request(url: String, headers: Map<String, String>, type: String? = null): TreeResult {
        val temp = artworkTemp(root)
        try {
            val response = http.get(url, temp, treeLimit, setOf(githubApiHost), headers)
            val event = backoff.response(provider, response)
            if (event != null || response.status != 200 || response.tooLarge) return TreeResult(response, event = event)
            return TreeResult(response, JsonReader(temp.reader(Charsets.UTF_8).buffered()).use { parse(it, type) })
        } finally {
            temp.delete()
        }
    }

    private suspend fun parse(reader: JsonReader, type: String?): Tree {
        var truncated = false
        var rootSha: String? = null
        val paths = mutableListOf<CataloguePath>()
        val directories = linkedMapOf<String, String>()
        reader.beginObject()
        while (reader.hasNext()) when (reader.nextName()) {
            "sha" -> rootSha = reader.nextString()
            "truncated" -> truncated = reader.nextBoolean()
            "tree" -> {
                reader.beginArray()
                var entries = 0
                while (reader.hasNext()) {
                    if (++entries % 256 == 0) currentCoroutineContext().ensureActive()
                    var path = ""
                    var kind = ""
                    var mode = ""
                    var hash = ""
                    reader.beginObject()
                    while (reader.hasNext()) when (reader.nextName()) {
                        "path" -> path = reader.nextString()
                        "type" -> kind = reader.nextString()
                        "mode" -> mode = reader.nextString()
                        "sha" -> hash = reader.nextString()
                        else -> reader.skipValue()
                    }
                    reader.endObject()
                    if (kind == "tree" && path in artworkTypes && sha.matches(hash)) directories[path] = hash
                    val fullPath = if (type == null) path else "$type/$path"
                    if (kind == "blob" && safeCataloguePath(fullPath)) {
                        if (paths.size >= pathLimit) throw IllegalStateException("Artwork tree exceeds entry limit")
                        paths += CataloguePath(fullPath, mode == "120000")
                    }
                }
                reader.endArray()
            }
            else -> reader.skipValue()
        }
        reader.endObject()
        return Tree(rootSha, truncated, paths, directories)
    }

    private fun read(file: File): LibretroCatalogue? = try {
        if (!file.isFile || file.length() !in 1..treeLimit) null else DataInputStream(file.inputStream().buffered()).use {
            if (it.readInt() != 1) return null
            val checked = it.readLong()
            val etag = it.readUTF().ifEmpty { null }
            val count = it.readInt()
            if (count !in 1..pathLimit) return null
            val paths = List(count) { _ ->
                val path = it.readUTF()
                if (!safeCataloguePath(path)) return null
                CataloguePath(path, it.readBoolean())
            }
            if (it.read() != -1) return null
            LibretroCatalogue(paths, etag, checked)
        }
    } catch (_: IOException) { null }

    private fun write(file: File, catalogue: LibretroCatalogue) {
        val temp = artworkTemp(root)
        try {
            DataOutputStream(temp.outputStream().buffered()).use { output ->
                output.writeInt(1)
                output.writeLong(catalogue.checkedAt)
                output.writeUTF(catalogue.etag.orEmpty())
                output.writeInt(catalogue.paths.size)
                catalogue.paths.forEach { entry ->
                    output.writeUTF(entry.path)
                    output.writeBoolean(entry.symlink)
                }
            }
            artworkAtomicReplace(temp, file)
        } finally {
            temp.delete()
        }
    }
}

internal fun safeCataloguePath(path: String): Boolean {
    val name = path.substringAfter('/', "")
    return path.length <= 1024 && path.substringBefore('/') in artworkTypes && name.endsWith(".png", true) &&
        name.none { it == '/' || it == '\\' || it.isISOControl() }
}

internal fun artworkTemp(root: File): File {
    if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) throw IOException("Artwork directory unavailable")
    return File.createTempFile("art-", ".part", root)
}

internal fun artworkAtomicReplace(temp: File, destination: File) {
    // Both paths are in the same app-owned directory. renameTo maps to an atomic rename on Android.
    if (!temp.renameTo(destination)) throw IOException("Could not commit artwork file")
}
