package com.example.ui.components

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.net.Uri
import android.view.TextureView
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import com.example.R
import com.example.ui.shaders.LocalBatterySaverEnabled
import com.example.ui.shaders.LocalIsMainUiVisible

/**
 * Optional startup callback fired once [TopBannerVideo] has rendered its first visible frame
 * (or immediately when battery saver disables video decoding and shows the static scrim).
 */
val LocalOnTopBannerReady = compositionLocalOf<(() -> Unit)?> { null }

/**
 * When true during cold startup, [TopBannerVideo] renders only its lightweight gradient scrim
 * and skips creating ExoPlayer / MediaCodec / TextureView until Home is visible and interactive.
 */
val LocalDeferHeavyBannerVideo = compositionLocalOf { false }

/**
 * Lightweight 15 FPS muted looped video banner rendered seamlessly behind the top utility bar.
 * Disables audio track decoding, uses a compact LoadControl for the compressed local raw asset,
 * reuses its center-crop Matrix, and pauses automatically when occluded or backgrounded.
 */
@OptIn(UnstableApi::class)
@Composable
fun TopBannerVideo(
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val batterySaver = LocalBatterySaverEnabled.current
    val deferHeavyVideo = LocalDeferHeavyBannerVideo.current
    val onBannerReady = LocalOnTopBannerReady.current
    val latestOnBannerReady by rememberUpdatedState(onBannerReady)
    val bg = MaterialTheme.colorScheme.background
    val isDark = bg.luminance() < 0.5f

    var videoMountAllowed by remember { mutableStateOf(!deferHeavyVideo) }
    LaunchedEffect(deferHeavyVideo, batterySaver) {
        if (batterySaver) {
            latestOnBannerReady?.invoke()
            videoMountAllowed = false
        } else if (!deferHeavyVideo && !videoMountAllowed) {
            kotlinx.coroutines.delay(180L)
            videoMountAllowed = true
        }
    }

    val scrimBrush = remember(isDark, accent, bg) {
        val topTint = if (isDark) Color(0x2609080D) else Color(0x1C18151D)
        val midTint = if (isDark) Color(0x0A09080D) else Color(0x0818151D)
        Brush.verticalGradient(
            0.0f to topTint,
            0.42f to midTint,
            0.70f to bg.copy(alpha = 0.42f),
            0.88f to bg.copy(alpha = 0.84f),
            1.0f to bg,
        )
    }

    Box(modifier = modifier) {
        if (!batterySaver && videoMountAllowed) {
            TopBannerVideoPlayerLayer(
                modifier = Modifier.fillMaxSize(),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(scrimBrush),
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun TopBannerVideoPlayerLayer(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val batterySaver = LocalBatterySaverEnabled.current
    val isUiVisible = LocalIsMainUiVisible.current
    val onBannerReady = LocalOnTopBannerReady.current
    val latestBatterySaver by rememberUpdatedState(batterySaver)
    val latestIsUiVisible by rememberUpdatedState(isUiVisible)
    val latestOnBannerReady by rememberUpdatedState(onBannerReady)

    val videoWidthState = remember { mutableIntStateOf(0) }
    val videoHeightState = remember { mutableIntStateOf(0) }
    val transformMatrix = remember { Matrix() }
    var attachedTextureView by remember { mutableStateOf<TextureView?>(null) }
    var hasReportedReady by remember { mutableStateOf(false) }
    var errorRetryCount by remember { mutableIntStateOf(0) }

    fun reportBannerReadyOnce() {
        if (!hasReportedReady) {
            hasReportedReady = true
            latestOnBannerReady?.invoke()
        }
    }

    val exoPlayer = remember(context) {
        val compactLoadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 1_200,
                /* maxBufferMs = */ 2_500,
                /* bufferForPlaybackMs = */ 250,
                /* bufferForPlaybackAfterRebufferMs = */ 500,
            )
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()

        ExoPlayer.Builder(context)
            .setLoadControl(compactLoadControl)
            .build()
            .apply {
                trackSelectionParameters = trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build()
                val videoUri = Uri.parse("android.resource://${context.packageName}/${R.raw.banner_soundlap}")
                setMediaItem(MediaItem.fromUri(videoUri))
                repeatMode = Player.REPEAT_MODE_ALL
                volume = 0f
                playWhenReady = !batterySaver && isUiVisible
                prepare()
            }
    }

    var lastMatrixKey by remember { mutableStateOf<Long>(-1L) }

    fun applyCenterCropMatrix(view: TextureView, videoW: Int, videoH: Int) {
        val viewWInt = view.width
        val viewHInt = view.height
        if (viewWInt <= 0 || viewHInt <= 0 || videoW <= 0 || videoH <= 0) return
        val key = (viewWInt.toLong() shl 48) xor
            (viewHInt.toLong() shl 32) xor
            (videoW.toLong() shl 16) xor
            videoH.toLong()
        if (lastMatrixKey == key) return
        lastMatrixKey = key

        val viewW = viewWInt.toFloat()
        val viewH = viewHInt.toFloat()
        val scaleX = viewW / videoW.toFloat()
        val scaleY = viewH / videoH.toFloat()
        val maxScale = maxOf(scaleX, scaleY)
        val dx = (viewW - videoW * maxScale) / 2f
        val dy = (viewH - videoH * maxScale) / 2f
        transformMatrix.reset()
        transformMatrix.setScale(
            (videoW * maxScale) / viewW,
            (videoH * maxScale) / viewH,
            0f,
            0f,
        )
        transformMatrix.postTranslate(dx, dy)
        view.setTransform(transformMatrix)
    }

    fun ensurePlayingBanner() {
        if (latestBatterySaver || !latestIsUiVisible) return
        if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (exoPlayer.playerError != null ||
            exoPlayer.playbackState == Player.STATE_IDLE ||
            exoPlayer.playbackState == Player.STATE_ENDED
        ) {
            val videoUri = Uri.parse("android.resource://${context.packageName}/${R.raw.banner_soundlap}")
            exoPlayer.setMediaItem(MediaItem.fromUri(videoUri))
            exoPlayer.prepare()
        }
        exoPlayer.volume = 0f
        exoPlayer.playWhenReady = true
        if (!exoPlayer.isPlaying) {
            exoPlayer.play()
        }
    }

    LaunchedEffect(batterySaver, isUiVisible) {
        if (batterySaver || !isUiVisible) {
            exoPlayer.playWhenReady = false
            exoPlayer.pause()
        } else {
            ensurePlayingBanner()
        }
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            attachedTextureView = null
            exoPlayer.release()
        }
    }

    DisposableEffect(lifecycleOwner, exoPlayer) {
        val playerListener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidthState.intValue = videoSize.width
                    videoHeightState.intValue = videoSize.height
                    attachedTextureView?.let { tv ->
                        applyCenterCropMatrix(tv, videoSize.width, videoSize.height)
                    }
                }
            }

            override fun onRenderedFirstFrame() {
                reportBannerReadyOnce()
            }

            override fun onPlayerError(error: PlaybackException) {
                errorRetryCount += 1
                if (errorRetryCount >= 2) {
                    reportBannerReadyOnce()
                }
                if (!latestBatterySaver && latestIsUiVisible && errorRetryCount < 3) {
                    val videoUri = Uri.parse("android.resource://${context.packageName}/${R.raw.banner_soundlap}")
                    exoPlayer.setMediaItem(MediaItem.fromUri(videoUri))
                    exoPlayer.prepare()
                    exoPlayer.playWhenReady = true
                    exoPlayer.play()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && !latestBatterySaver && latestIsUiVisible) {
                    exoPlayer.seekTo(0L)
                    exoPlayer.playWhenReady = true
                    exoPlayer.play()
                }
            }
        }
        exoPlayer.addListener(playerListener)

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START,
                Lifecycle.Event.ON_RESUME -> ensurePlayingBanner()
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP -> {
                    exoPlayer.playWhenReady = false
                    exoPlayer.pause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            exoPlayer.removeListener(playerListener)
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    AndroidView(
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = false
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(
                        surface: SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) {
                        if (attachedTextureView !== this@apply) {
                            exoPlayer.setVideoTextureView(this@apply)
                            attachedTextureView = this@apply
                        }
                        val vw = if (videoWidthState.intValue > 0) videoWidthState.intValue else exoPlayer.videoSize.width
                        val vh = if (videoHeightState.intValue > 0) videoHeightState.intValue else exoPlayer.videoSize.height
                        if (vw > 0 && vh > 0) {
                            applyCenterCropMatrix(this@apply, vw, vh)
                        }
                        ensurePlayingBanner()
                    }

                    override fun onSurfaceTextureSizeChanged(
                        surface: SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) {
                        val vw = if (videoWidthState.intValue > 0) videoWidthState.intValue else exoPlayer.videoSize.width
                        val vh = if (videoHeightState.intValue > 0) videoHeightState.intValue else exoPlayer.videoSize.height
                        if (vw > 0 && vh > 0) {
                            applyCenterCropMatrix(this@apply, vw, vh)
                        }
                    }

                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                        if (attachedTextureView === this@apply) {
                            exoPlayer.clearVideoTextureView(this@apply)
                            attachedTextureView = null
                        }
                        return true
                    }

                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                        reportBannerReadyOnce()
                    }
                }
                addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                    val tv = v as TextureView
                    val vw = if (videoWidthState.intValue > 0) videoWidthState.intValue else exoPlayer.videoSize.width
                    val vh = if (videoHeightState.intValue > 0) videoHeightState.intValue else exoPlayer.videoSize.height
                    if (vw > 0 && vh > 0) {
                        applyCenterCropMatrix(tv, vw, vh)
                    }
                }
                exoPlayer.setVideoTextureView(this)
                attachedTextureView = this
            }
        },
        update = { view ->
            if (view.isAvailable && attachedTextureView !== view) {
                exoPlayer.setVideoTextureView(view)
                attachedTextureView = view
                lastMatrixKey = -1L
                val vw = if (videoWidthState.intValue > 0) videoWidthState.intValue else exoPlayer.videoSize.width
                val vh = if (videoHeightState.intValue > 0) videoHeightState.intValue else exoPlayer.videoSize.height
                if (vw > 0 && vh > 0) {
                    applyCenterCropMatrix(view, vw, vh)
                }
                ensurePlayingBanner()
            }
        },
        onRelease = { view ->
            if (attachedTextureView === view) {
                exoPlayer.clearVideoTextureView(view)
                attachedTextureView = null
            }
        },
        modifier = modifier,
    )
}
