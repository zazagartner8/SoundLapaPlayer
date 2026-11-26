package com.example.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.example.data.local.SoundLapaDao
import com.example.data.local.TrackEntity
import com.example.data.remote.FullStreamResolver
import com.example.data.remote.isNetworkCurrentlyAvailable
import java.io.File
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class AudioPrefetchCacheStats(
    val usedBytes: Long = 0L,
    val maxBytes: Long = AUDIO_PREFETCH_CACHE_MAX_BYTES,
    val cachedTracksCount: Int = 0,
)

private const val AUDIO_PREFETCH_CACHE_MAX_BYTES: Long = 180L * 1024L * 1024L // 180 MB LRU disk cache
private const val PREFETCH_BYTES_PER_TRACK: Long = 2_621_440L // 2.5 MB per upcoming track (~1.5-2 min instant start)
private const val PREFETCH_ALREADY_WARM_THRESHOLD: Long = 524_288L // 512 KB already buffered on disk
private const val PREFETCH_PACE_CHUNK_BYTES: Long = 65_536L // Gentle pacing every 64 KB so active stream always wins TCP
private const val PREFETCH_PACE_DELAY_MS: Long = 16L

@OptIn(UnstableApi::class)
object AudioPrefetchCache {

    private const val TAG = "AudioPrefetchCache"
    private const val CACHE_DIR_NAME = "soundlap_audio_cache"

    private val lock = Any()
    @Volatile
    private var simpleCache: SimpleCache? = null
    private var databaseProvider: StandaloneDatabaseProvider? = null

    // Dedicated single-threaded low-priority executor so background prefetching NEVER competes
    // with active track decoding, UI rendering, or active track network resolution.
    private val lowPriorityDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SoundLap-SilentPrefetch").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.asCoroutineDispatcher()

    private val prefetchScope = CoroutineScope(SupervisorJob() + lowPriorityDispatcher)
    private var activeBatchJob: Job? = null
    private val inFlightKeys = ConcurrentHashMap.newKeySet<String>()
    private val batchToken = AtomicInteger(0)

    @Volatile
    private var activePlaybackBusy: Boolean = false
    private val activeBusyFlow = MutableStateFlow(false)
    private val activeCacheWriter = AtomicReference<CacheWriter?>(null)

    fun cacheKeyForTrack(trackId: String?): String? {
        val clean = trackId?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return "sl_trk_$clean"
    }

    /**
     * Signals whether the currently playing track is resolving, buffering, or low on buffer.
     * When busy = true, any in-flight background prefetch yields immediately so 100% of bandwidth
     * and CPU remain dedicated to the active track.
     */
    fun setActivePlaybackBusy(busy: Boolean) {
        if (activePlaybackBusy == busy) return
        activePlaybackBusy = busy
        activeBusyFlow.value = busy
        if (busy) {
            runCatching { activeCacheWriter.get()?.cancel() }
        }
    }

    fun hasWarmCachedAudio(context: Context, trackId: String?): Boolean {
        val key = cacheKeyForTrack(trackId) ?: return false
        return runCatching {
            val cache = simpleCache ?: getOrCreateCache(context)
            cache.getCachedBytes(key, 0L, PREFETCH_ALREADY_WARM_THRESHOLD) >= PREFETCH_ALREADY_WARM_THRESHOLD
        }.getOrDefault(false)
    }

    fun getOrCreateCache(context: Context): SimpleCache {
        simpleCache?.let { return it }
        synchronized(lock) {
            simpleCache?.let { return it }
            val appCtx = context.applicationContext
            val dir = File(appCtx.cacheDir, CACHE_DIR_NAME)
            if (!dir.exists()) {
                dir.mkdirs()
            }
            val dbProvider = databaseProvider ?: StandaloneDatabaseProvider(appCtx).also {
                databaseProvider = it
            }
            val evictor = LeastRecentlyUsedCacheEvictor(AUDIO_PREFETCH_CACHE_MAX_BYTES)
            return SimpleCache(dir, evictor, dbProvider).also {
                simpleCache = it
            }
        }
    }

    fun wrapDataSourceFactory(
        context: Context,
        upstreamFactory: DataSource.Factory,
    ): DataSource.Factory {
        return runCatching {
            val cache = getOrCreateCache(context)
            CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstreamFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        }.getOrElse {
            upstreamFactory
        }
    }

    private suspend fun awaitActivePlaybackQuiet(token: Int): Boolean {
        while (batchToken.get() == token) {
            if (!activePlaybackBusy) {
                return true
            }
            activeBusyFlow.first { !it || batchToken.get() != token }
            if (batchToken.get() != token) return false
            // Brief settle pause after active track stabilizes before resuming background download
            delay(1_000L)
            if (!activePlaybackBusy) return true
        }
        return false
    }

    /**
     * Silently resolves and disk-caches audio bytes for the next 2-3 upcoming tracks one by one
     * on a low-priority background thread, automatically yielding whenever the active track needs
     * bandwidth so active playback is never interrupted or slowed down.
     */
    fun prefetchUpcomingTracks(
        context: Context,
        tracks: List<TrackEntity>,
        dao: SoundLapaDao? = null,
    ) {
        if (tracks.isEmpty()) return
        if (FullStreamResolver.isDataSaverEnabled || FullStreamResolver.isBatterySaverEnabled) return
        val appCtx = context.applicationContext
        if (!isNetworkCurrentlyAvailable(appCtx)) return

        val targets = tracks
            .filter { track ->
                val uri = track.sourceUri.orEmpty()
                track.cachedFilePath.isNullOrBlank() &&
                    !uri.startsWith("content://") &&
                    !uri.startsWith("file://") &&
                    !uri.startsWith("android.resource://")
            }
            .distinctBy { it.id }
            .take(3)
        if (targets.isEmpty()) return

        val token = batchToken.incrementAndGet()
        runCatching { activeCacheWriter.get()?.cancel() }
        activeBatchJob?.cancel()
        activeBatchJob = prefetchScope.launch {
            val cache = runCatching { getOrCreateCache(appCtx) }.getOrNull() ?: return@launch

            for (track in targets) {
                if (!isActive || batchToken.get() != token) break
                if (FullStreamResolver.isDataSaverEnabled || FullStreamResolver.isBatterySaverEnabled) break
                if (!isNetworkCurrentlyAvailable(appCtx)) break
                if (!awaitActivePlaybackQuiet(token)) break

                val cacheKey = cacheKeyForTrack(track.id) ?: continue
                val rawUri = if (FullStreamResolver.isShortPreviewTrack(track)) {
                    FullStreamResolver.buildLegacyUpgradeUri(track)
                } else {
                    track.sourceUri.orEmpty()
                }
                if (rawUri.isBlank()) continue

                // Ensure the direct stream URL is resolved & warm even if audio bytes are already cached
                val resolved = FullStreamResolver.peekCachedOrDirectStreamSync(rawUri)
                    ?: runCatching {
                        FullStreamResolver.resolveAudioStreamForUri(
                            rawUri = rawUri,
                            fallbackTitle = track.title,
                            fallbackArtist = track.artist,
                            trackId = track.id,
                            originalSourceUri = track.sourceUri,
                            dao = dao,
                            expectedDurationMs = track.durationMs,
                        )
                    }.getOrNull()
                    ?: continue

                if (!isActive || batchToken.get() != token) break
                val cachedAlready = runCatching {
                    cache.getCachedBytes(cacheKey, 0L, PREFETCH_BYTES_PER_TRACK)
                }.getOrDefault(0L)
                if (cachedAlready >= PREFETCH_ALREADY_WARM_THRESHOLD) {
                    continue
                }
                if (resolved.isHls || resolved.directUrl.contains(".m3u8", ignoreCase = true)) {
                    continue
                }
                if (!resolved.directUrl.startsWith("http://", ignoreCase = true) &&
                    !resolved.directUrl.startsWith("https://", ignoreCase = true)
                ) {
                    continue
                }
                if (!inFlightKeys.add(cacheKey)) continue

                try {
                    // Retry cleanly up to 3 times if yielded mid-download for active playback priority
                    var yieldRetries = 0
                    while (isActive && batchToken.get() == token && yieldRetries < 3) {
                        if (!awaitActivePlaybackQuiet(token)) break
                        val alreadyBytes = runCatching {
                            cache.getCachedBytes(cacheKey, 0L, PREFETCH_BYTES_PER_TRACK)
                        }.getOrDefault(0L)
                        if (alreadyBytes >= PREFETCH_BYTES_PER_TRACK - 4_096L) break

                        val httpFactory = DefaultHttpDataSource.Factory()
                            .setAllowCrossProtocolRedirects(true)
                            .setConnectTimeoutMs(8_000)
                            .setReadTimeoutMs(12_000)
                            .setUserAgent(FullStreamResolver.DEFAULT_BROWSER_USER_AGENT)
                        if (resolved.headers.isNotEmpty()) {
                            httpFactory.setDefaultRequestProperties(resolved.headers)
                        }
                        val upstreamFactory = DefaultDataSource.Factory(appCtx, httpFactory)
                        val cacheDataSource = CacheDataSource.Factory()
                            .setCache(cache)
                            .setUpstreamDataSourceFactory(upstreamFactory)
                            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                            .createDataSource()

                        val dataSpec = DataSpec.Builder()
                            .setUri(Uri.parse(resolved.directUrl))
                            .setKey(cacheKey)
                            .setPosition(0L)
                            .setLength(PREFETCH_BYTES_PER_TRACK)
                            .build()

                        var bytesSincePace = 0L
                        var writerRef: CacheWriter? = null
                        val progressListener = CacheWriter.ProgressListener { _, _, newBytesCached ->
                            if (activePlaybackBusy || batchToken.get() != token) {
                                writerRef?.cancel()
                                return@ProgressListener
                            }
                            bytesSincePace += newBytesCached
                            if (bytesSincePace >= PREFETCH_PACE_CHUNK_BYTES) {
                                bytesSincePace = 0L
                                try {
                                    Thread.sleep(PREFETCH_PACE_DELAY_MS)
                                } catch (_: InterruptedException) {
                                    Thread.currentThread().interrupt()
                                    writerRef?.cancel()
                                }
                            }
                        }

                        val writer = CacheWriter(
                            cacheDataSource,
                            dataSpec,
                            ByteArray(16 * 1024),
                            progressListener,
                        )
                        writerRef = writer
                        activeCacheWriter.set(writer)
                        try {
                            writer.cache()
                            break // Completed successfully
                        } catch (ioe: InterruptedIOException) {
                            if (activePlaybackBusy && batchToken.get() == token) {
                                // Yielded cleanly for active track — wait until active track is quiet and resume
                                yieldRetries++
                            } else {
                                break
                            }
                        } finally {
                            activeCacheWriter.compareAndSet(writer, null)
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.d(TAG, "Background prefetch skipped for ${track.id}: ${t.message}")
                } finally {
                    inFlightKeys.remove(cacheKey)
                }

                // Polite spacing between tracks
                delay(350L)
            }
        }
    }

    fun evictTrack(context: Context, trackId: String?) {
        val key = cacheKeyForTrack(trackId) ?: return
        runCatching {
            val cache = simpleCache ?: getOrCreateCache(context)
            cache.removeResource(key)
        }
    }

    fun inspectStats(context: Context): AudioPrefetchCacheStats {
        return runCatching {
            val appCtx = context.applicationContext
            val cache = simpleCache
            if (cache != null) {
                val keys = cache.keys
                AudioPrefetchCacheStats(
                    usedBytes = cache.cacheSpace.coerceAtLeast(0L),
                    maxBytes = AUDIO_PREFETCH_CACHE_MAX_BYTES,
                    cachedTracksCount = keys.size,
                )
            } else {
                val dir = File(appCtx.cacheDir, CACHE_DIR_NAME)
                val size = computeDirSize(dir)
                val count = dir.walkTopDown().count { it.isFile && it.name.endsWith(".exo") }
                AudioPrefetchCacheStats(
                    usedBytes = size,
                    maxBytes = AUDIO_PREFETCH_CACHE_MAX_BYTES,
                    cachedTracksCount = count,
                )
            }
        }.getOrDefault(AudioPrefetchCacheStats())
    }

    fun clearCache(context: Context): Long {
        batchToken.incrementAndGet()
        runCatching { activeCacheWriter.get()?.cancel() }
        activeBatchJob?.cancel()
        return runCatching {
            val cache = getOrCreateCache(context)
            val before = cache.cacheSpace.coerceAtLeast(0L)
            cache.keys.toList().forEach { key ->
                runCatching { cache.removeResource(key) }
            }
            before
        }.getOrDefault(0L)
    }

    private fun computeDirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile) total += f.length()
        }
        return total
    }
}
