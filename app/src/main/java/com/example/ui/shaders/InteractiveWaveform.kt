package com.example.ui.shaders

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.example.data.local.TrackEntity
import com.example.data.remote.FullStreamResolver
import com.example.ui.cache.PlaylistVisualCache
import com.example.ui.theme.resolveCoverImageData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight startup render barrier tracking real AsyncImage completion for visible Home covers.
 * Provided via [LocalStartupArtworkTracker] ONLY while the startup loading overlay is visible
 * (null after startup, incurring zero runtime overhead during normal browsing).
 */
class StartupArtworkTracker {
    private val pendingKeys = ConcurrentHashMap.newKeySet<String>()
    private val settledKeys = ConcurrentHashMap.newKeySet<String>()
    private val _snapshot = MutableStateFlow(StartupArtworkProgress())
    val snapshot: StateFlow<StartupArtworkProgress> = _snapshot.asStateFlow()

    data class StartupArtworkProgress(
        val registered: Int = 0,
        val settled: Int = 0,
    ) {
        val allSettled: Boolean get() = registered > 0 && settled >= registered
    }

    fun register(key: String) {
        if (settledKeys.contains(key)) return
        if (pendingKeys.add(key)) {
            emitSnapshot()
        }
    }

    fun markSettled(key: String) {
        val changed = settledKeys.add(key)
        val removed = pendingKeys.remove(key)
        if (changed || removed) {
            emitSnapshot()
        }
    }

    fun unregister(key: String) {
        if (pendingKeys.remove(key)) {
            emitSnapshot()
        }
    }

    private fun emitSnapshot() {
        val settledCount = settledKeys.size
        val total = settledCount + pendingKeys.size
        _snapshot.value = StartupArtworkProgress(
            registered = total,
            settled = settledCount,
        )
    }
}

val LocalStartupArtworkTracker = compositionLocalOf<StartupArtworkTracker?> { null }

private val PlaceholderTrackBg = Color(0xFF1A1624)
private val CoverShape0 = RoundedCornerShape(0.dp)
private val CoverShape11 = RoundedCornerShape(11.dp)
private val CoverShape14 = RoundedCornerShape(14.dp)
private val CoverShape15 = RoundedCornerShape(15.dp)
private val CoverShape18 = RoundedCornerShape(18.dp)
private val CoverShape20 = RoundedCornerShape(20.dp)

private fun cachedCoverShape(cornerRadius: Dp): RoundedCornerShape = when (cornerRadius) {
    0.dp -> CoverShape0
    11.dp -> CoverShape11
    14.dp -> CoverShape14
    15.dp -> CoverShape15
    18.dp -> CoverShape18
    20.dp -> CoverShape20
    else -> RoundedCornerShape(cornerRadius)
}

val LocalDataSaverEnabled = staticCompositionLocalOf { false }

@Composable
fun TrackCoverArtwork(
    track: TrackEntity,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    targetSizePx: Int = 320,
    crossfade: Boolean = false,
) {
    val context = LocalContext.current
    val dataSaver = LocalDataSaverEnabled.current
    val startupTracker = LocalStartupArtworkTracker.current
    val effectiveSizePx = if (dataSaver) minOf(targetSizePx, 360) else targetSizePx
    val rawCoverPath = track.coverArtPath
    var useFallbackUrl by remember(rawCoverPath) { mutableStateOf(false) }
    var bypassDiskThumb by remember(rawCoverPath) { mutableStateOf(false) }
    var imageFailed by remember(rawCoverPath) { mutableStateOf(false) }
    val shape = remember(cornerRadius) { cachedCoverShape(cornerRadius) }

    val resolvedData = remember(rawCoverPath, dataSaver, useFallbackUrl, imageFailed) {
        if (imageFailed) null
        else resolveCoverImageData(rawCoverPath, dataSaver = dataSaver, useFallbackUrl = useFallbackUrl)
    }

    val cachedThumbFile = remember(resolvedData, effectiveSizePx, bypassDiskThumb) {
        if (bypassDiskThumb || resolvedData == null || effectiveSizePx > 160) {
            null
        } else {
            PlaylistVisualCache.getCachedThumbFileOrNull(resolvedData.toString())
        }
    }

    val imageModel = remember(resolvedData, cachedThumbFile, effectiveSizePx, crossfade) {
        val original = resolvedData ?: return@remember null
        val sourceKey = original.toString()
        val requestData: Any = cachedThumbFile ?: original
        val memKey = if (effectiveSizePx <= 240) {
            PlaylistVisualCache.canonicalThumbMemoryKey(sourceKey, effectiveSizePx)
        } else {
            null
        }
        ImageRequest.Builder(context)
            .data(requestData)
            .size(effectiveSizePx)
            .precision(if (effectiveSizePx >= 480) Precision.EXACT else Precision.INEXACT)
            .bitmapConfig(android.graphics.Bitmap.Config.RGB_565)
            .apply {
                if (memKey != null) {
                    memoryCacheKey(memKey)
                }
            }
            .allowHardware(true)
            .crossfade(if (crossfade) 150 else 0)
            .build()
    }

    val trackerKey = remember(track.id, effectiveSizePx, rawCoverPath) {
        "${track.id}|$effectiveSizePx|${rawCoverPath.orEmpty()}"
    }
    if (startupTracker != null) {
        DisposableEffect(startupTracker, trackerKey, imageModel == null, imageFailed) {
            if (imageModel == null || imageFailed) {
                startupTracker.markSettled(trackerKey)
            } else {
                startupTracker.register(trackerKey)
            }
            onDispose {
                startupTracker.unregister(trackerKey)
            }
        }
    }

    if (imageModel != null && !imageFailed) {
        AsyncImage(
            model = imageModel,
            contentDescription = track.title,
            contentScale = ContentScale.Crop,
            filterQuality = when {
                effectiveSizePx <= 160 -> FilterQuality.Low
                effectiveSizePx <= 320 -> FilterQuality.Medium
                else -> FilterQuality.High
            },
            onSuccess = {
                startupTracker?.markSettled(trackerKey)
            },
            onError = {
                if (cachedThumbFile != null && !bypassDiskThumb) {
                    bypassDiskThumb = true
                } else {
                    val remoteStr = resolvedData as? String
                    if (!useFallbackUrl && remoteStr != null && FullStreamResolver.fallbackArtworkUrl(remoteStr) != null) {
                        useFallbackUrl = true
                    } else {
                        imageFailed = true
                        startupTracker?.markSettled(trackerKey)
                    }
                }
            },
            modifier = modifier
                .clip(shape)
                .background(PlaceholderTrackBg),
        )
    } else {
        val bgBrush = remember(track.accentColorHex, track.secondaryColorHex) {
            Brush.linearGradient(
                colors = listOf(Color(track.accentColorHex), Color(track.secondaryColorHex), Color(0xFF181420)),
            )
        }
        val initials = remember(track.title) {
            track.title
                .split(" ")
                .filter { it.isNotBlank() }
                .take(2)
                .joinToString("") { it.first().uppercaseChar().toString() }
                .ifBlank { "SL" }
        }
        Box(
            modifier = modifier
                .clip(shape)
                .background(bgBrush),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                drawCircle(
                    color = Color.White.copy(alpha = 0.22f),
                    radius = size.minDimension * 0.36f,
                    center = Offset(size.width * 0.72f, size.height * 0.28f),
                )
                drawCircle(
                    color = Color.Black.copy(alpha = 0.24f),
                    radius = size.minDimension * 0.28f,
                    center = Offset(size.width * 0.30f, size.height * 0.72f),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.45f),
                    radius = size.minDimension * 0.08f,
                    center = Offset(size.width * 0.5f, size.height * 0.5f),
                )
            }
            Text(
                text = initials,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White.copy(alpha = 0.92f),
            )
        }
    }
}
