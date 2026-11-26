package com.example.ui.cache

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import com.example.data.local.ExplicitContentDetector
import com.example.data.local.TrackEntity
import com.example.data.remote.FullStreamResolver
import com.example.ui.PlaylistSortMode
import com.example.ui.formatDuration
import com.example.ui.shaders.PreBlurredCoverTransformation
import com.example.ui.theme.resolveCoverImageData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

@Immutable
data class PreparedTrackRow(
    val track: TrackEntity,
    val subtitle: String,
    val accentColor: Color,
    val isExplicit: Boolean,
)

@Immutable
data class PreparedPlaylistData(
    val sortedTracks: List<TrackEntity>,
    val rows: List<PreparedTrackRow>,
)

/**
 * Multi-tier RAM + Disk cache dedicated to playlists and track lists:
 * 1. Persistent disk + RAM LRU cache for pre-blurred playlist cover backdrops (`playlist_blurred_covers/`).
 * 2. Persistent disk cache for pre-downscaled 144x144 track thumbnails (`playlist_cover_thumbs/`)
 *    backed by a lock-free in-memory file index (zero main-thread disk I/O).
 * 3. Canonical Coil memory-cache keys shared between prefetchers, warmers, and row composables.
 * 4. Precomputed sorted playlist snapshots & row metadata (formatted subtitles, explicit flags, colors).
 */
object PlaylistVisualCache {

    const val BLURRED_COVERS_DIR = "playlist_blurred_covers"
    const val THUMB_COVERS_DIR = "playlist_cover_thumbs"
    const val STANDARD_THUMB_SIZE_PX = 144

    private const val MAX_RAM_BLURRED_BACKDROPS = 28
    private const val MAX_DISK_BLURRED_FILES = 160
    private const val MAX_DISK_THUMB_FILES = 1600
    private const val MAX_DISK_THUMB_BYTES = 24L * 1024L * 1024L // 24 MB cap
    private const val MAX_PREPARED_PLAYLISTS = 18

    private val backdropBlurTransform = PreBlurredCoverTransformation(
        radius = 10,
        maxDimension = 96,
    )

    private val keyHashCache = LruCache<String, String>(2048)
    private val durationLabelCache = LruCache<Long, String>(512)
    private val blurredBackdropRam = LruCache<String, ImageBitmap>(MAX_RAM_BLURRED_BACKDROPS)
    private val preparedPlaylistCache = LruCache<String, PreparedPlaylistData>(MAX_PREPARED_PLAYLISTS)

    // hash -> local 144x144 thumbnail File; read on main thread with 0 disk I/O
    private val thumbFileIndex = ConcurrentHashMap<String, File>()
    private val diskIndexWarmed = AtomicBoolean(false)

    // Deduplicate concurrent disk writes for the same artwork hash
    private val inFlightThumbHashes = ConcurrentHashMap.newKeySet<String>()
    private val inFlightBlurHashes = ConcurrentHashMap.newKeySet<String>()

    // Cap background thumbnail baking concurrency so playback & UI frames are never starved
    private val backgroundWarmSemaphore = Semaphore(permits = 1)
    private val scrollInProgressFlow = MutableStateFlow(false)

    fun setScrollInProgress(scrolling: Boolean) {
        if (scrollInProgressFlow.value != scrolling) {
            scrollInProgressFlow.value = scrolling
        }
    }

    /**
     * Releases transient RAM caches when Android signals memory pressure or backgrounding.
     */
    fun trimMemory(level: Int) {
        blurredBackdropRam.evictAll()
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            preparedPlaylistCache.evictAll()
        }
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            keyHashCache.evictAll()
            durationLabelCache.evictAll()
        }
    }

    private suspend fun awaitScrollIdle() {
        if (scrollInProgressFlow.value) {
            scrollInProgressFlow.first { !it }
            delay(180L)
        }
    }

    fun hashKey(raw: String): String {
        keyHashCache.get(raw)?.let { return it }
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(32)
        for (i in 0 until 16) {
            val b = digest[i].toInt() and 0xFF
            if (b < 16) sb.append('0')
            sb.append(b.toString(16))
        }
        val hex = sb.toString()
        keyHashCache.put(raw, hex)
        return hex
    }

    /**
     * Unified Coil memory-cache key shared by `TrackCoverArtwork`, `PlaylistTrackCoverPrefetcher`,
     * and full-playlist background warmers so prefetched covers always hit RAM on first draw.
     */
    fun canonicalThumbMemoryKey(sourceKey: String, sizePx: Int): String {
        return "sl_thumb_${sizePx}_${hashKey(sourceKey)}"
    }

    /**
     * Populates the lock-free in-memory index of already-baked disk thumbnails off the main thread.
     */
    fun warmDiskIndexAsync(context: Context, scope: CoroutineScope) {
        if (!diskIndexWarmed.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        scope.launch(Dispatchers.IO) {
            runCatching {
                val thumbDir = File(appCtx.cacheDir, THUMB_COVERS_DIR)
                if (thumbDir.isDirectory) {
                    thumbDir.listFiles()?.forEach { file ->
                        if (file.isFile && file.name.endsWith(".jpg") && file.length() > 64L) {
                            val hash = file.name.removeSuffix(".jpg")
                            thumbFileIndex[hash] = file
                        }
                    }
                }
            }
        }
    }

    /**
     * Fast 0ms RAM lookup for a pre-downscaled 144x144 local thumbnail file.
     * Safe to call during Compose composition (performs zero filesystem calls).
     */
    fun getCachedThumbFileOrNull(sourceKey: String): File? {
        return thumbFileIndex[hashKey(sourceKey)]
    }

    /**
     * Fast 0ms RAM lookup for a pre-blurred playlist backdrop bitmap.
     */
    fun getBlurredBackdropFromRam(sourceKey: String): ImageBitmap? {
        return blurredBackdropRam.get(hashKey(sourceKey))
    }

    /**
     * Resolves a pre-blurred playlist backdrop from RAM -> Disk -> Coil+Blur bake (persisted to disk).
     */
    suspend fun getOrLoadBlurredBackdrop(
        context: Context,
        sourceKey: String,
        data: Any,
    ): ImageBitmap? {
        val hash = hashKey(sourceKey)
        blurredBackdropRam.get(hash)?.let { return it }

        return withContext(Dispatchers.IO) {
            blurredBackdropRam.get(hash)?.let { return@withContext it }

            val blurDir = File(context.applicationContext.cacheDir, BLURRED_COVERS_DIR)
            val diskFile = File(blurDir, "$hash.png")

            // Tier 1B: Disk cache hit (already blurred PNG — instant decode, ~4 KB)
            if (diskFile.isFile && diskFile.length() > 64L) {
                val decoded = runCatching { BitmapFactory.decodeFile(diskFile.absolutePath) }.getOrNull()
                if (decoded != null) {
                    runCatching { diskFile.setLastModified(System.currentTimeMillis()) }
                    val img = decoded.asImageBitmap()
                    blurredBackdropRam.put(hash, img)
                    return@withContext img
                } else {
                    runCatching { diskFile.delete() }
                }
            }

            // Tier 1C: Bake once off-main-thread via Coil + PreBlurredCoverTransformation, save to disk
            val bitmap = bakeBlurredBitmap(context.applicationContext, data)
                ?: run {
                    val remoteUrl = data as? String
                    val fallback = remoteUrl?.let { FullStreamResolver.fallbackArtworkUrl(it) }
                    if (fallback != null && fallback != remoteUrl) {
                        bakeBlurredBitmap(context.applicationContext, fallback)
                    } else {
                        null
                    }
                }
                ?: return@withContext null

            if (inFlightBlurHashes.add(hash)) {
                try {
                    if (!blurDir.exists()) blurDir.mkdirs()
                    writeBitmapAtomically(bitmap, diskFile, Bitmap.CompressFormat.PNG, 100)
                    trimDirectoryByCount(blurDir, MAX_DISK_BLURRED_FILES)
                } finally {
                    inFlightBlurHashes.remove(hash)
                }
            }

            val img = bitmap.asImageBitmap()
            blurredBackdropRam.put(hash, img)
            img
        }
    }

    private suspend fun bakeBlurredBitmap(context: Context, data: Any): Bitmap? {
        return runCatching {
            val request = ImageRequest.Builder(context)
                .data(data)
                .size(96)
                .precision(Precision.INEXACT)
                .allowHardware(false)
                .transformations(backdropBlurTransform)
                .crossfade(false)
                .build()
            val result = context.imageLoader.execute(request) as? SuccessResult ?: return null
            (result.drawable as? BitmapDrawable)?.bitmap
        }.getOrNull()
    }

    /**
     * Bakes a single cover into a tiny 144x144 JPEG on disk (`playlist_cover_thumbs/`) and
     * optionally warms Coil's hardware RAM cache under the canonical memory key.
     */
    suspend fun warmThumbnail(
        context: Context,
        sourceKey: String,
        data: Any,
        alsoWarmRam: Boolean,
    ) {
        val appCtx = context.applicationContext
        val hash = hashKey(sourceKey)
        val memKey = canonicalThumbMemoryKey(sourceKey, STANDARD_THUMB_SIZE_PX)
        val imageLoader = appCtx.imageLoader

        // Already cached on disk?
        val existingThumb = thumbFileIndex[hash]
        if (existingThumb != null) {
            if (alsoWarmRam && imageLoader.memoryCache?.get(MemoryCache.Key(memKey)) == null) {
                val req = ImageRequest.Builder(appCtx)
                    .data(existingThumb)
                    .size(STANDARD_THUMB_SIZE_PX)
                    .precision(Precision.INEXACT)
                    .memoryCacheKey(memKey)
                    .allowHardware(true)
                    .crossfade(false)
                    .build()
                imageLoader.enqueue(req)
            }
            return
        }

        val thumbDir = File(appCtx.cacheDir, THUMB_COVERS_DIR)
        val targetFile = File(thumbDir, "$hash.jpg")
        if (targetFile.isFile && targetFile.length() > 64L) {
            thumbFileIndex[hash] = targetFile
            if (alsoWarmRam && imageLoader.memoryCache?.get(MemoryCache.Key(memKey)) == null) {
                val req = ImageRequest.Builder(appCtx)
                    .data(targetFile)
                    .size(STANDARD_THUMB_SIZE_PX)
                    .precision(Precision.INEXACT)
                    .memoryCacheKey(memKey)
                    .allowHardware(true)
                    .crossfade(false)
                    .build()
                imageLoader.enqueue(req)
            }
            return
        }

        if (!inFlightThumbHashes.add(hash)) return
        try {
            awaitScrollIdle()
            backgroundWarmSemaphore.withPermit {
                awaitScrollIdle()
                val bitmap = decodeSmallBitmap(appCtx, data, STANDARD_THUMB_SIZE_PX)
                    ?: run {
                        val remoteUrl = data as? String
                        val fallback = remoteUrl?.let { FullStreamResolver.fallbackArtworkUrl(it) }
                        if (fallback != null && fallback != remoteUrl) {
                            decodeSmallBitmap(appCtx, fallback, STANDARD_THUMB_SIZE_PX)
                        } else {
                            null
                        }
                    }
                    ?: return@withPermit

                if (!thumbDir.exists()) thumbDir.mkdirs()
                val written = writeBitmapAtomically(bitmap, targetFile, Bitmap.CompressFormat.JPEG, 84)
                if (written) {
                    thumbFileIndex[hash] = targetFile
                    if (thumbFileIndex.size > MAX_DISK_THUMB_FILES) {
                        trimThumbDirectory(thumbDir)
                    }
                    if (alsoWarmRam && imageLoader.memoryCache?.get(MemoryCache.Key(memKey)) == null) {
                        val req = ImageRequest.Builder(appCtx)
                            .data(targetFile)
                            .size(STANDARD_THUMB_SIZE_PX)
                            .precision(Precision.INEXACT)
                            .memoryCacheKey(memKey)
                            .allowHardware(true)
                            .crossfade(false)
                            .build()
                        imageLoader.enqueue(req)
                    }
                }
            }
        } finally {
            inFlightThumbHashes.remove(hash)
        }
    }

    private suspend fun decodeSmallBitmap(context: Context, data: Any, targetSizePx: Int): Bitmap? {
        return runCatching {
            val req = ImageRequest.Builder(context)
                .data(data)
                .size(targetSizePx)
                .precision(Precision.INEXACT)
                .allowHardware(false)
                .crossfade(false)
                .build()
            val result = context.imageLoader.execute(req) as? SuccessResult ?: return null
            val src = (result.drawable as? BitmapDrawable)?.bitmap ?: return null
            val maxDim = maxOf(src.width, src.height)
            if (maxDim <= targetSizePx + 16) {
                src
            } else {
                val scale = targetSizePx.toFloat() / maxDim.toFloat()
                val w = (src.width * scale).toInt().coerceAtLeast(1)
                val h = (src.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(src, w, h, true)
            }
        }.getOrNull()
    }

    /**
     * Background warmer for an opened playlist:
     * 1. Pre-warms the blurred backdrop (RAM + Disk).
     * 2. Pre-warms the first 24 unique track covers into BOTH 144x144 disk thumbs and Coil RAM cache.
     * 3. Gently bakes all remaining track covers (up to 500) into tiny 144x144 disk thumbs
     *    (skipped for remote URLs when Data Saver is enabled).
     */
    suspend fun warmPlaylistCovers(
        context: Context,
        tracks: List<TrackEntity>,
        backdropUrl: String?,
        dataSaver: Boolean,
    ) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext

        if (!backdropUrl.isNullOrBlank()) {
            val resolvedBackdrop = resolveCoverImageData(backdropUrl, dataSaver = true)
            if (resolvedBackdrop != null) {
                getOrLoadBlurredBackdrop(
                    context = appCtx,
                    sourceKey = resolvedBackdrop.toString(),
                    data = resolvedBackdrop,
                )
            }
        }

        if (tracks.isEmpty()) return@withContext

        val seenCovers = HashSet<String>(tracks.size.coerceAtMost(512))
        val uniqueEntries = ArrayList<Pair<String, Any>>(tracks.size.coerceAtMost(512))
        for (track in tracks) {
            val raw = track.coverArtPath
            if (raw.isNullOrBlank()) continue
            val resolved = resolveCoverImageData(raw, dataSaver = dataSaver) ?: continue
            val key = resolved.toString()
            if (seenCovers.add(key)) {
                uniqueEntries.add(key to resolved)
            }
        }

        // Phase 1: Immediate top 16 tracks -> both tiny disk thumb AND RAM cache (pauses if user starts scrolling)
        val immediateCount = if (dataSaver) minOf(6, uniqueEntries.size) else minOf(16, uniqueEntries.size)
        for (i in 0 until immediateCount) {
            awaitScrollIdle()
            val (key, data) = uniqueEntries[i]
            warmThumbnail(
                context = appCtx,
                sourceKey = key,
                data = data,
                alsoWarmRam = true,
            )
            yield()
        }

        // Phase 2: Remaining playlist tracks -> tiny 144x144 disk thumbs only when idle (zero RAM/GC contention)
        if (!dataSaver && uniqueEntries.size > immediateCount) {
            delay(450L)
            for (i in immediateCount until uniqueEntries.size) {
                awaitScrollIdle()
                val (key, data) = uniqueEntries[i]
                if (thumbFileIndex.containsKey(hashKey(key))) continue
                warmThumbnail(
                    context = appCtx,
                    sourceKey = key,
                    data = data,
                    alsoWarmRam = false,
                )
                delay(24L)
                yield()
            }
        }
    }

    /**
     * Returns cached sorted playlist tracks + precomputed immutable row models (subtitles,
     * explicit flags, accent colors). Computes once and caches per playlist/sort/content signature.
     */
    fun getOrComputePreparedPlaylist(
        playlistId: String,
        tracks: List<TrackEntity>,
        sortMode: PlaylistSortMode,
        explicitIds: Set<String>,
    ): PreparedPlaylistData {
        val signature = computeTracksSignature(tracks)
        val cacheKey = "${playlistId}_${sortMode.raw}_${signature}_${explicitIds.hashCode()}"
        preparedPlaylistCache.get(cacheKey)?.let { return it }

        val sortedTracks = when (sortMode) {
            PlaylistSortMode.CUSTOM -> tracks
            PlaylistSortMode.TITLE_ASC -> tracks.sortedBy { it.title.lowercase() }
            PlaylistSortMode.ADDED_DESC -> tracks.asReversed()
            PlaylistSortMode.DURATION_DESC -> tracks.sortedByDescending { it.durationMs }
            PlaylistSortMode.ARTIST_ASC -> tracks.sortedBy { it.artist.lowercase() }
            PlaylistSortMode.ALBUM_ASC -> tracks.sortedBy { (it.albumTitle ?: "").lowercase() }
        }

        val rows = ArrayList<PreparedTrackRow>(sortedTracks.size)
        for (track in sortedTracks) {
            val durStr = formatDurationCached(track.durationMs)
            rows.add(
                PreparedTrackRow(
                    track = track,
                    subtitle = "${track.artist} • $durStr",
                    accentColor = Color(track.accentColorHex),
                    isExplicit = ExplicitContentDetector.isExplicit(track, explicitIds),
                ),
            )
        }

        val prepared = PreparedPlaylistData(
            sortedTracks = sortedTracks,
            rows = rows,
        )
        preparedPlaylistCache.put(cacheKey, prepared)
        return prepared
    }

    fun formatDurationCached(durationMs: Long): String {
        val totalSeconds = (durationMs.coerceAtLeast(0L)) / 1000L
        durationLabelCache.get(totalSeconds)?.let { return it }
        val formatted = formatDuration(durationMs)
        durationLabelCache.put(totalSeconds, formatted)
        return formatted
    }

    private fun computeTracksSignature(tracks: List<TrackEntity>): Long {
        var h = 1125899906842597L xor tracks.size.toLong()
        for (t in tracks) {
            h = h * 31L + t.id.hashCode()
            h = h * 31L + t.title.hashCode()
            h = h * 31L + t.artist.hashCode()
            h = h * 31L + (t.durationMs xor (t.durationMs ushr 32))
            h = h * 31L + (t.coverArtPath?.hashCode() ?: 0)
            h = h * 31L + (if (t.isLiked) 1231 else 1237)
            h = h * 31L + (t.albumTitle?.hashCode() ?: 0)
        }
        return h
    }

    fun diskUsageBytes(context: Context): Long {
        val appCtx = context.applicationContext
        return directoryBytes(File(appCtx.cacheDir, BLURRED_COVERS_DIR)) +
            directoryBytes(File(appCtx.cacheDir, THUMB_COVERS_DIR))
    }

    fun clearAll(context: Context): Long {
        val appCtx = context.applicationContext
        val blurDir = File(appCtx.cacheDir, BLURRED_COVERS_DIR)
        val thumbDir = File(appCtx.cacheDir, THUMB_COVERS_DIR)
        val freed = directoryBytes(blurDir) + directoryBytes(thumbDir)

        blurredBackdropRam.evictAll()
        preparedPlaylistCache.evictAll()
        keyHashCache.evictAll()
        durationLabelCache.evictAll()
        thumbFileIndex.clear()
        inFlightThumbHashes.clear()
        inFlightBlurHashes.clear()

        runCatching { blurDir.deleteRecursively() }
        runCatching { thumbDir.deleteRecursively() }
        return freed
    }

    private fun writeBitmapAtomically(
        bitmap: Bitmap,
        targetFile: File,
        format: Bitmap.CompressFormat,
        quality: Int,
    ): Boolean {
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        return runCatching {
            FileOutputStream(tmpFile).use { out ->
                val ok = bitmap.compress(format, quality, out)
                out.flush()
                if (!ok) {
                    tmpFile.delete()
                    return false
                }
            }
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            targetFile.isFile && targetFile.length() > 64L
        }.getOrElse {
            runCatching { tmpFile.delete() }
            false
        }
    }

    private fun trimDirectoryByCount(dir: File, maxFiles: Int) {
        val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: return
        if (files.size <= maxFiles) return
        val sorted = files.sortedBy { it.lastModified() }
        val toRemove = sorted.size - (maxFiles * 8 / 10)
        for (i in 0 until toRemove.coerceAtLeast(0)) {
            runCatching { sorted[i].delete() }
        }
    }

    private fun trimThumbDirectory(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".jpg") } ?: return
        var totalBytes = files.sumOf { it.length() }
        if (files.size <= MAX_DISK_THUMB_FILES && totalBytes <= MAX_DISK_THUMB_BYTES) return

        val sorted = files.sortedBy { it.lastModified() }
        val targetFiles = (MAX_DISK_THUMB_FILES * 8) / 10
        val targetBytes = (MAX_DISK_THUMB_BYTES * 8L) / 10L
        var remaining = sorted.size
        for (f in sorted) {
            if (remaining <= targetFiles && totalBytes <= targetBytes) break
            val len = f.length()
            val hash = f.name.removeSuffix(".jpg")
            if (runCatching { f.delete() }.getOrDefault(false)) {
                thumbFileIndex.remove(hash)
                totalBytes -= len
                remaining -= 1
            }
        }
    }

    private fun directoryBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        return dir.listFiles()?.sumOf { child ->
            if (child.isDirectory) directoryBytes(child) else child.length()
        } ?: 0L
    }
}
