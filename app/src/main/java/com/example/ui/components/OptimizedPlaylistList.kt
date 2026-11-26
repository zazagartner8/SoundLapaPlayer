package com.example.ui.components

import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.size.Precision
import com.example.data.local.TrackEntity
import com.example.ui.cache.PlaylistVisualCache
import com.example.ui.shaders.LocalDataSaverEnabled
import com.example.ui.theme.resolveCoverImageData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

/**
 * Remembers a [LazyListState] across configuration changes, tab switches, and playlist navigation
 * using [rememberSaveable] keyed by [stateKey].
 */
@Composable
fun rememberSaveablePlaylistListState(
    stateKey: String,
    initialFirstVisibleItemIndex: Int = 0,
    initialFirstVisibleItemScrollOffset: Int = 0,
): LazyListState = rememberSaveable(
    stateKey,
    saver = LazyListState.Saver,
) {
    LazyListState(
        firstVisibleItemIndex = initialFirstVisibleItemIndex,
        firstVisibleItemScrollOffset = initialFirstVisibleItemScrollOffset,
    )
}

/**
 * Optimized [LazyColumn] wrapper dedicated to playlists and track collections.
 *
 * - Persists scroll state via [rememberSaveable] (`LazyListState.Saver`) keyed by [scrollStateKey].
 * - Keeps layout/fling configuration standardized and lightweight for 60/120fps scrolling.
 * - Callers provide stable `key` and `contentType` lambdas inside [content] so Compose reuses
 *   slot nodes without redundant recompositions.
 */
@Composable
fun OptimizedPlaylistLazyColumn(
    scrollStateKey: String,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberSaveablePlaylistListState(stateKey = scrollStateKey),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    reverseLayout: Boolean = false,
    verticalArrangement: Arrangement.Vertical = if (!reverseLayout) Arrangement.Top else Arrangement.Bottom,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    flingBehavior: FlingBehavior = ScrollableDefaults.flingBehavior(),
    userScrollEnabled: Boolean = true,
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        modifier = modifier,
        state = state,
        contentPadding = contentPadding,
        reverseLayout = reverseLayout,
        verticalArrangement = verticalArrangement,
        horizontalAlignment = horizontalAlignment,
        flingBehavior = flingBehavior,
        userScrollEnabled = userScrollEnabled,
        content = content,
    )
}

/**
 * Scroll-aware Coil cover prefetcher for long playlists (up to 500 tracks).
 * - Signals [PlaylistVisualCache.setScrollInProgress] so heavy disk JPEG baking pauses during flings.
 * - Prefetches only uncached upcoming covers in small batches without flooding Coil's decoder pool.
 */
@Composable
fun PlaylistTrackCoverPrefetcher(
    listState: LazyListState,
    tracks: List<TrackEntity>,
    headerItemsCount: Int = 1,
    prefetchAheadCount: Int = 6,
    prefetchBehindCount: Int = 2,
    targetSizePx: Int = PlaylistVisualCache.STANDARD_THUMB_SIZE_PX,
) {
    val context = LocalContext.current
    val dataSaver = LocalDataSaverEnabled.current

    DisposableEffect(listState) {
        onDispose {
            PlaylistVisualCache.setScrollInProgress(false)
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                PlaylistVisualCache.setScrollInProgress(scrolling)
            }
    }

    LaunchedEffect(listState, tracks, dataSaver) {
        if (tracks.isEmpty()) return@LaunchedEffect
        val imageLoader = context.imageLoader
        val effectiveSize = if (dataSaver) minOf(targetSizePx, 144) else targetSizePx
        snapshotFlow {
            val info = listState.layoutInfo
            val firstVisible = info.visibleItemsInfo.firstOrNull()?.index ?: 0
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            val firstTrack = (firstVisible - headerItemsCount).coerceAtLeast(0)
            val lastTrack = (lastVisible - headerItemsCount).coerceAtLeast(0)
            // Quantize by 3 items so fast flings don't emit on every single row tick
            (firstTrack / 3) to (lastTrack / 3)
        }
            .distinctUntilChanged()
            .collect { (firstBucket, lastBucket) ->
                val firstTrackIndex = firstBucket * 3
                val lastTrackIndex = (lastBucket * 3) + 2
                val aheadStart = (lastTrackIndex + 1).coerceIn(0, tracks.size)
                val aheadEnd = (aheadStart + prefetchAheadCount).coerceAtMost(tracks.size)
                val behindStart = (firstTrackIndex - prefetchBehindCount).coerceIn(0, tracks.size)
                val behindEnd = firstTrackIndex.coerceIn(0, tracks.size)
                if (aheadStart >= aheadEnd && behindStart >= behindEnd) return@collect
                withContext(Dispatchers.IO) {
                    fun enqueueIndex(idx: Int) {
                        val rawCover = tracks[idx].coverArtPath ?: return
                        val resolved = resolveCoverImageData(rawCover, dataSaver = dataSaver) ?: return
                        val sourceKey = resolved.toString()
                        val memKey = PlaylistVisualCache.canonicalThumbMemoryKey(sourceKey, effectiveSize)
                        if (imageLoader.memoryCache?.get(MemoryCache.Key(memKey)) != null) return
                        val diskThumb = if (effectiveSize <= 160) {
                            PlaylistVisualCache.getCachedThumbFileOrNull(sourceKey)
                        } else {
                            null
                        }
                        val req = ImageRequest.Builder(context)
                            .data(diskThumb ?: resolved)
                            .size(effectiveSize)
                            .precision(Precision.INEXACT)
                            .memoryCacheKey(memKey)
                            .allowHardware(true)
                            .crossfade(false)
                            .build()
                        imageLoader.enqueue(req)
                    }
                    for (i in aheadStart until aheadEnd) enqueueIndex(i)
                    for (i in behindStart until behindEnd) enqueueIndex(i)
                }
            }
    }
}

/**
 * Quietly warms the opened playlist's pre-blurred backdrop + all track thumbnails onto disk
 * (`144x144` JPEGs) and the first 16 covers into RAM cache off the main thread whenever idle.
 */
@Composable
fun PlaylistFullCoverCacheWarmer(
    playlistId: String,
    tracks: List<TrackEntity>,
    backdropUrl: String?,
) {
    val context = LocalContext.current
    val dataSaver = LocalDataSaverEnabled.current

    LaunchedEffect(playlistId, tracks.size, backdropUrl, dataSaver) {
        PlaylistVisualCache.warmPlaylistCovers(
            context = context,
            tracks = tracks,
            backdropUrl = backdropUrl,
            dataSaver = dataSaver,
        )
    }
}
