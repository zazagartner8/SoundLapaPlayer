package com.example.player

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.MainActivity
import com.example.R
import com.example.SoundLapaApplication
import com.example.data.local.AudioFocusMode
import com.example.data.local.SoundLapaDao
import com.example.data.local.SoundLapaDatabase
import com.example.data.local.SoundLapaPreferences
import com.example.data.remote.FullStreamResolver
import com.example.data.remote.ResolvedAudioStream
import com.example.data.remote.isNetworkCurrentlyAvailable
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

enum class AudioFocusUiStatus {
    IDLE,
    ACTIVE,
    TRANSIENT_LOSS,
    DUCKING,
}

class SoundLapaPlaybackService : MediaSessionService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaSession: MediaSession? = null
    private var deckA: ExoPlayer? = null
    private var deckB: ExoPlayer? = null
    private var activePlayer: ExoPlayer? = null
    private var standbyPlayer: ExoPlayer? = null
    private var sharedAudioAttributes: AudioAttributes? = null
    private var sharedDao: SoundLapaDao? = null
    private var sharedPrefs: SoundLapaPreferences? = null

    private var crossfadeJob: Job? = null
    private var supervisorJob: Job? = null
    private var serviceRecoveryJob: Job? = null
    private var crossfadeGeneration: Long = 0L
    private var isTransitioningSwap = false
    private var autoCrossfadeTriggeredTrackId: String? = null
    private var lastPrefetchedTrackId: String? = null
    private val serviceRetryCounts = ConcurrentHashMap<String, Int>()

    private var currentFocusMode: AudioFocusMode = AudioFocusMode.PAUSE
    private var smoothTransitionEnabled: Boolean = true
    private var smoothTransitionDurationSec: Int = 3
    private var audioManager: AudioManager? = null
    private var appAudioFocusRequest: AudioFocusRequest? = null
    private var appAudioFocusModeBuilt: AudioFocusMode? = null
    private var isDuckedByFocus: Boolean = false
    private var pausedByFocusLoss: Boolean = false
    @Volatile
    private var clipAudioMuteOverride: Boolean = false

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lastWakeLockRenewMs: Long = 0L
    private val activeNetworkResolutions = AtomicInteger(0)
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var pendingNetworkResume: Boolean = false
    private var pendingNetworkResumeTrackId: String? = null
    private var pendingNetworkResumePositionMs: Long = 0L
    private var pendingNetworkResumeIndex: Int = C.INDEX_UNSET
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingNotificationForceForeground = false
    private val coalescedNotificationRefresh = Runnable {
        val forceFg = pendingNotificationForceForeground
        pendingNotificationForceForeground = false
        performNotificationRefreshNow(forceFg)
    }

    private fun desiredPrimaryVolume(): Float = when {
        clipAudioMuteOverride -> 0f
        isDuckedByFocus && currentFocusMode == AudioFocusMode.DUCK -> 0.25f
        else -> 1f
    }

    private fun applyClipAudioMuteOverrideSync(muted: Boolean) {
        clipAudioMuteOverride = muted
        if (muted && crossfadeJob?.isActive == true) {
            cancelCrossfade(restorePrimaryVolume = false)
        }
        activePlayer?.volume = desiredPrimaryVolume()
    }

    private val appAudioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (currentFocusMode) {
            AudioFocusMode.MIX -> {
                isDuckedByFocus = false
                pausedByFocusLoss = false
                if (crossfadeJob?.isActive != true) {
                    activePlayer?.volume = desiredPrimaryVolume()
                }
                activePlayer?.let { updateAudioFocusTelemetry(it, it.playbackSuppressionReason) }
            }
            AudioFocusMode.DUCK -> {
                when (focusChange) {
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        isDuckedByFocus = false
                        pausedByFocusLoss = false
                        if (crossfadeJob?.isActive != true) {
                            activePlayer?.volume = desiredPrimaryVolume()
                        }
                        activePlayer?.let { updateAudioFocusTelemetry(it, it.playbackSuppressionReason) }
                    }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                    -> {
                        isDuckedByFocus = true
                        activePlayer?.volume = if (clipAudioMuteOverride) 0f else 0.25f
                        _audioFocusStatus.value = AudioFocusUiStatus.DUCKING
                    }
                    AudioManager.AUDIOFOCUS_LOSS -> {
                        isDuckedByFocus = false
                        pausedByFocusLoss = false
                        activePlayer?.pause()
                        _audioFocusStatus.value = AudioFocusUiStatus.IDLE
                        refreshWakeLocks()
                    }
                }
            }
            AudioFocusMode.PAUSE -> {
                when (focusChange) {
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        isDuckedByFocus = false
                        val shouldResume = pausedByFocusLoss
                        pausedByFocusLoss = false
                        val player = activePlayer
                        if (player != null) {
                            if (crossfadeJob?.isActive != true) {
                                player.volume = desiredPrimaryVolume()
                            }
                            if (shouldResume) {
                                player.playWhenReady = true
                                player.play()
                            }
                            updateAudioFocusTelemetry(player, player.playbackSuppressionReason)
                        } else {
                            _audioFocusStatus.value = AudioFocusUiStatus.IDLE
                        }
                        refreshWakeLocks()
                    }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                    -> {
                        isDuckedByFocus = false
                        val player = activePlayer
                        if (player != null && (player.isPlaying || player.playWhenReady)) {
                            pausedByFocusLoss = true
                            cancelCrossfade(restorePrimaryVolume = true)
                            player.pause()
                        }
                        _audioFocusStatus.value = AudioFocusUiStatus.TRANSIENT_LOSS
                        refreshWakeLocks()
                    }
                    AudioManager.AUDIOFOCUS_LOSS -> {
                        isDuckedByFocus = false
                        pausedByFocusLoss = false
                        cancelCrossfade(restorePrimaryVolume = true)
                        activePlayer?.pause()
                        _audioFocusStatus.value = AudioFocusUiStatus.IDLE
                        refreshWakeLocks()
                    }
                }
            }
        }
    }

    private val activePlayerListener = object : Player.Listener {
        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            activePlayer?.let { updateAudioFocusTelemetry(it, playbackSuppressionReason) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = activePlayer ?: return
            if (playbackState == Player.STATE_READY) {
                player.currentMediaItem?.mediaId?.let { serviceRetryCounts.remove(it) }
                if (player.playWhenReady) {
                    clearPendingNetworkResume()
                }
            }
            if (playbackState == Player.STATE_BUFFERING) {
                AudioPrefetchCache.setActivePlaybackBusy(true)
            }
            if ((playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) && !isTransitioningSwap) {
                cancelCrossfade(restorePrimaryVolume = true)
                AudioPrefetchCache.setActivePlaybackBusy(false)
            }
            updateAudioFocusTelemetry(player, player.playbackSuppressionReason)
            refreshWakeLocks()
            ensureSupervisorState(player)
            refreshNotificationAlive()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val player = activePlayer ?: return
            if (isPlaying) {
                clearPendingNetworkResume()
                if (currentFocusMode != AudioFocusMode.MIX) {
                    ensureAppAudioFocusRequested()
                }
            }
            if (!isPlaying && !player.playWhenReady && !pendingNetworkResume) {
                AudioPrefetchCache.setActivePlaybackBusy(false)
            }
            updateAudioFocusTelemetry(player, player.playbackSuppressionReason)
            refreshWakeLocks()
            ensureSupervisorState(player)
            refreshNotificationAlive()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val player = activePlayer ?: return
            if (playWhenReady && currentFocusMode != AudioFocusMode.MIX) {
                ensureAppAudioFocusRequested()
            }
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
                pausedByFocusLoss = false
                clearPendingNetworkResume()
            }
            if (!isTransitioningSwap && !playWhenReady && crossfadeJob?.isActive == true) {
                cancelCrossfade(restorePrimaryVolume = true)
            }
            if (!playWhenReady && !pendingNetworkResume) {
                serviceRecoveryJob?.cancel()
                AudioPrefetchCache.setActivePlaybackBusy(false)
            }
            updateAudioFocusTelemetry(player, player.playbackSuppressionReason)
            refreshWakeLocks()
            ensureSupervisorState(player)
            refreshNotificationAlive()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val player = activePlayer ?: return
            val id = mediaItem?.mediaId
            if (!isTransitioningSwap && crossfadeJob?.isActive != true) {
                silenceStandbyDecksSync(exceptDeck = player)
                player.volume = desiredPrimaryVolume()
            }
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED ||
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
            ) {
                autoCrossfadeTriggeredTrackId = null
            }
            id?.let { serviceRetryCounts.remove(it) }
            // Reset prefetch gate so active track finishes loading at 100% speed before background prefetch starts
            lastPrefetchedTrackId = null
            if (player.playWhenReady && player.playbackState != Player.STATE_READY) {
                AudioPrefetchCache.setActivePlaybackBusy(true)
            }
            // Ensure automatic background transitions keep audio focus & wake locks active
            if (player.playWhenReady && currentFocusMode != AudioFocusMode.MIX) {
                ensureAppAudioFocusRequested()
            }
            refreshWakeLocks()
            ensureSupervisorState(player)
            refreshNotificationAlive()
        }

        override fun onPlayerError(error: PlaybackException) {
            val player = activePlayer ?: return
            val currentMedia = player.currentMediaItem ?: return
            val mediaId = currentMedia.mediaId
            val rawUri = currentMedia.localConfiguration?.uri?.toString()
            val sourceUriExtra = currentMedia.mediaMetadata.extras?.getString("source_uri")
            val shouldKeepPlaying = player.playWhenReady

            FullStreamResolver.invalidateCachedStream(rawUri)
            FullStreamResolver.invalidateCachedStream(sourceUriExtra)
            AudioPrefetchCache.evictTrack(this@SoundLapaPlaybackService, mediaId)
            AudioPrefetchCache.setActivePlaybackBusy(true)

            if (!isNetworkCurrentlyAvailable(this@SoundLapaPlaybackService)) {
                AudioPrefetchCache.setActivePlaybackBusy(false)
                if (shouldKeepPlaying && player.mediaItemCount > 0) {
                    armPendingNetworkResume(
                        trackId = mediaId,
                        index = player.currentMediaItemIndex.coerceIn(0, player.mediaItemCount - 1),
                        positionMs = player.currentPosition.coerceAtLeast(0L),
                    )
                    refreshWakeLocks(forceRenew = true)
                    ensureSupervisorState(player)
                    refreshNotificationAlive(forceForeground = true)
                } else {
                    refreshWakeLocks()
                }
                return
            }

            val attempts = serviceRetryCounts[mediaId] ?: 0
            if (attempts < 5 && player.mediaItemCount > 0) {
                val nextAttempt = attempts + 1
                serviceRetryCounts[mediaId] = nextAttempt
                val resumePos = player.currentPosition.coerceAtLeast(0L)
                val idx = player.currentMediaItemIndex.coerceIn(0, player.mediaItemCount - 1)
                cancelCrossfade(restorePrimaryVolume = true)
                serviceRecoveryJob?.cancel()
                serviceRecoveryJob = serviceScope.launch {
                    refreshWakeLocks(forceRenew = true)
                    refreshNotificationAlive(forceForeground = true)
                    delay((350L * nextAttempt).coerceAtMost(2_000L))
                    if (!isNetworkCurrentlyAvailable(this@SoundLapaPlaybackService)) {
                        armPendingNetworkResume(mediaId, idx, resumePos)
                        refreshWakeLocks(forceRenew = true)
                        refreshNotificationAlive(forceForeground = true)
                        return@launch
                    }
                    val target = activePlayer ?: return@launch
                    if (target.mediaItemCount > 0 && target.currentMediaItem?.mediaId == mediaId) {
                        if (currentFocusMode != AudioFocusMode.MIX) {
                            ensureAppAudioFocusRequested()
                        }
                        target.seekTo(idx, resumePos)
                        target.playWhenReady = true
                        target.prepare()
                        target.play()
                    }
                    refreshWakeLocks()
                    refreshNotificationAlive(forceForeground = true)
                }
            } else if (shouldKeepPlaying && player.hasNextMediaItem()) {
                // Never stall paused in background if one track's source is permanently broken — advance cleanly
                serviceRetryCounts.remove(mediaId)
                cancelCrossfade(restorePrimaryVolume = true)
                serviceRecoveryJob?.cancel()
                serviceRecoveryJob = serviceScope.launch {
                    refreshWakeLocks(forceRenew = true)
                    delay(250L)
                    val target = activePlayer ?: return@launch
                    if (target.hasNextMediaItem()) {
                        if (currentFocusMode != AudioFocusMode.MIX) {
                            ensureAppAudioFocusRequested()
                        }
                        target.seekToNextMediaItem()
                        target.playWhenReady = true
                        target.prepare()
                        target.play()
                    }
                    refreshWakeLocks()
                    refreshNotificationAlive(forceForeground = true)
                }
            } else {
                AudioPrefetchCache.setActivePlaybackBusy(false)
                refreshWakeLocks()
            }
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        initWakeLocks()
        registerNetworkRecoveryCallback()

        val prefs = ((application as? SoundLapaApplication)?.preferences ?: SoundLapaPreferences(this))
            .also { sharedPrefs = it }
        val initialSettings = runCatching { prefs.currentSettings() }.getOrNull()
        currentFocusMode = initialSettings?.audioFocusMode ?: AudioFocusMode.PAUSE
        smoothTransitionEnabled = initialSettings?.smoothTransitionEnabled ?: true
        smoothTransitionDurationSec = (initialSettings?.smoothTransitionDurationSec ?: 3).coerceIn(1, 10)

        serviceScope.launch {
            prefs.settings.collect { settings ->
                currentFocusMode = settings.audioFocusMode
                smoothTransitionEnabled = settings.smoothTransitionEnabled
                smoothTransitionDurationSec = settings.smoothTransitionDurationSec.coerceIn(1, 10)
                if (!smoothTransitionEnabled && crossfadeJob?.isActive == true) {
                    cancelCrossfade(restorePrimaryVolume = true)
                }
            }
        }

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        sharedAudioAttributes = audioAttributes

        serviceScope.launch(Dispatchers.IO) {
            FullStreamResolver.configureHttpCache(cacheDir)
            FullStreamResolver.warmUpAsync()
        }
        val dao = SoundLapaDatabase.getInstance(this).soundLapaDao()
        sharedDao = dao

        val playerA = buildDeckPlayer(handleAudioFocus = false)
        playerA.addListener(activePlayerListener)

        deckA = playerA
        deckB = null
        activePlayer = playerA
        standbyPlayer = null

        ensurePlaybackNotificationChannel()
        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(PLAYBACK_NOTIFICATION_CHANNEL_ID)
            .setChannelName(R.string.notification_channel_playback)
            .build()
            .apply {
                setSmallIcon(R.drawable.ic_notification_music)
            }
        setMediaNotificationProvider(notificationProvider)

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivityPendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        mediaSession = MediaSession.Builder(this, playerA)
            .setSessionActivity(sessionActivityPendingIntent)
            .setCallback(object : MediaSession.Callback {
                override fun onPlayerCommandRequest(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    playerCommand: Int,
                ): Int {
                    if (playerCommand == Player.COMMAND_SET_MEDIA_ITEM ||
                        playerCommand == Player.COMMAND_CHANGE_MEDIA_ITEMS ||
                        playerCommand == Player.COMMAND_SEEK_TO_MEDIA_ITEM ||
                        playerCommand == Player.COMMAND_SEEK_TO_NEXT ||
                        playerCommand == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ||
                        playerCommand == Player.COMMAND_SEEK_TO_PREVIOUS ||
                        playerCommand == Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
                    ) {
                        prepareCleanSingleDeckStartSync()
                    }
                    return super.onPlayerCommandRequest(session, controller, playerCommand)
                }

                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: List<MediaItem>,
                ): ListenableFuture<List<MediaItem>> {
                    val updated = mediaItems.map { item ->
                        if (item.localConfiguration != null) {
                            item
                        } else {
                            val uri = item.requestMetadata.mediaUri
                            if (uri != null) item.buildUpon().setUri(uri).build() else item
                        }
                    }
                    return Futures.immediateFuture(updated)
                }
            })
            .build()
    }

    private fun initWakeLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SoundLap::PlaybackWakeLock")?.apply {
                setReferenceCounted(false)
            }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val wifiMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(wifiMode, "SoundLap::PlaybackWifiLock")?.apply {
                setReferenceCounted(false)
            }
        }
    }

    private fun ensurePlaybackNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(PLAYBACK_NOTIFICATION_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    PLAYBACK_NOTIFICATION_CHANNEL_ID,
                    getString(R.string.notification_channel_playback),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    enableLights(false)
                    enableVibration(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun registerNetworkRecoveryCallback() {
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            connectivityManager = cm
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (pendingNetworkResume) {
                        mainHandler.post { triggerPendingNetworkResume() }
                    }
                }

                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    if (pendingNetworkResume &&
                        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    ) {
                        mainHandler.post { triggerPendingNetworkResume() }
                    }
                }
            }
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, callback)
            networkCallback = callback
        }
    }

    private fun unregisterNetworkRecoveryCallback() {
        val cm = connectivityManager
        val cb = networkCallback
        networkCallback = null
        connectivityManager = null
        if (cm != null && cb != null) {
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
    }

    private fun armPendingNetworkResume(trackId: String?, index: Int, positionMs: Long) {
        pendingNetworkResume = true
        pendingNetworkResumeTrackId = trackId
        pendingNetworkResumeIndex = index
        pendingNetworkResumePositionMs = positionMs.coerceAtLeast(0L)
    }

    private fun clearPendingNetworkResume() {
        pendingNetworkResume = false
        pendingNetworkResumeTrackId = null
        pendingNetworkResumeIndex = C.INDEX_UNSET
        pendingNetworkResumePositionMs = 0L
    }

    private fun triggerPendingNetworkResume() {
        if (!pendingNetworkResume) return
        val player = activePlayer ?: return
        if (player.mediaItemCount <= 0) {
            clearPendingNetworkResume()
            return
        }
        val expectedId = pendingNetworkResumeTrackId
        val savedIdx = pendingNetworkResumeIndex
        val savedPos = pendingNetworkResumePositionMs
        clearPendingNetworkResume()

        val currentMedia = player.currentMediaItem
        val currentId = currentMedia?.mediaId
        if (expectedId != null && currentId != null && currentId != expectedId) return

        // Network changes / Wi-Fi <-> cellular transitions invalidate IP-bound signed stream URLs
        FullStreamResolver.invalidateCachedStream(currentMedia?.localConfiguration?.uri?.toString())
        FullStreamResolver.invalidateCachedStream(currentMedia?.mediaMetadata?.extras?.getString("source_uri"))
        serviceRetryCounts.remove(currentId ?: "")

        serviceRecoveryJob?.cancel()
        serviceRecoveryJob = serviceScope.launch {
            refreshWakeLocks(forceRenew = true)
            refreshNotificationAlive(forceForeground = true)
            delay(450L)
            if (!isNetworkCurrentlyAvailable(this@SoundLapaPlaybackService)) {
                armPendingNetworkResume(currentId, savedIdx, savedPos)
                return@launch
            }
            val target = activePlayer ?: return@launch
            if (target.mediaItemCount <= 0) return@launch
            val safeIdx = if (savedIdx in 0 until target.mediaItemCount) {
                savedIdx
            } else {
                target.currentMediaItemIndex.coerceIn(0, target.mediaItemCount - 1)
            }
            if (currentFocusMode != AudioFocusMode.MIX) {
                ensureAppAudioFocusRequested()
            }
            target.seekTo(safeIdx, savedPos)
            target.playWhenReady = true
            target.prepare()
            target.play()
            refreshWakeLocks(forceRenew = true)
            ensureSupervisorState(target)
            refreshNotificationAlive(forceForeground = true)
        }
    }

    @OptIn(UnstableApi::class)
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val player = session.player
        val hasQueue = player.mediaItemCount > 0
        val shouldKeepForeground = startInForegroundRequired ||
            (hasQueue && (player.playWhenReady ||
                player.isPlaying ||
                player.playbackState == Player.STATE_BUFFERING ||
                isTransitioningSwap ||
                crossfadeJob?.isActive == true ||
                serviceRecoveryJob?.isActive == true ||
                pendingNetworkResume ||
                activeNetworkResolutions.get() > 0))
        try {
            super.onUpdateNotification(session, shouldKeepForeground)
        } catch (_: Exception) {
            // On Android 12+ if OS blocks foreground promotion transiently, still post/keep notification
            runCatching { super.onUpdateNotification(session, false) }
        }
    }

    @OptIn(UnstableApi::class)
    private fun refreshNotificationAlive(forceForeground: Boolean = false) {
        if (forceForeground) {
            pendingNotificationForceForeground = true
        }
        mainHandler.removeCallbacks(coalescedNotificationRefresh)
        mainHandler.post(coalescedNotificationRefresh)
    }

    @OptIn(UnstableApi::class)
    private fun performNotificationRefreshNow(forceForeground: Boolean) {
        val session = mediaSession ?: return
        val player = session.player
        if (player.mediaItemCount <= 0) return
        val keepFg = forceForeground ||
            player.playWhenReady ||
            player.isPlaying ||
            player.playbackState == Player.STATE_BUFFERING ||
            isTransitioningSwap ||
            crossfadeJob?.isActive == true ||
            serviceRecoveryJob?.isActive == true ||
            pendingNetworkResume
        onUpdateNotification(session, keepFg)
    }

    @SuppressLint("WakelockTimeout")
    private fun refreshWakeLocks(forceRenew: Boolean = false) {
        val player = activePlayer
        val needActiveLocks = (player != null &&
            (player.isPlaying ||
                player.playWhenReady ||
                player.playbackState == Player.STATE_BUFFERING)) ||
            isTransitioningSwap ||
            crossfadeJob?.isActive == true ||
            serviceRecoveryJob?.isActive == true ||
            pendingNetworkResume ||
            activeNetworkResolutions.get() > 0

        if (needActiveLocks) {
            val now = SystemClock.elapsedRealtime()
            runCatching {
                val wl = wakeLock
                if (wl != null && (!wl.isHeld || forceRenew || (now - lastWakeLockRenewMs) > 3 * 60_000L)) {
                    wl.acquire(15 * 60 * 1000L)
                    lastWakeLockRenewMs = now
                }
            }
            runCatching {
                val wfl = wifiLock
                if (wfl != null && !wfl.isHeld) {
                    wfl.acquire()
                }
            }
        } else {
            runCatching {
                val wl = wakeLock
                if (wl != null && wl.isHeld) {
                    wl.release()
                }
            }
            runCatching {
                val wfl = wifiLock
                if (wfl != null && wfl.isHeld) {
                    wfl.release()
                }
            }
        }
    }

    private fun ensureSupervisorState(player: Player) {
        val shouldRun = player.playWhenReady ||
            player.isPlaying ||
            crossfadeJob?.isActive == true ||
            serviceRecoveryJob?.isActive == true ||
            pendingNetworkResume
        if (!shouldRun) {
            supervisorJob?.cancel()
            supervisorJob = null
            AudioPrefetchCache.setActivePlaybackBusy(false)
            return
        }
        if (supervisorJob?.isActive == true) return
        supervisorJob = serviceScope.launch {
            var stalledSinceMs = 0L
            var lastObservedBufferedPos = -1L
            var lastObservedTrackId: String? = null
            var healthyReadySinceMs = 0L
            var idleRecoverAttempts = 0
            while (isActive) {
                val current = activePlayer
                if (current == null ||
                    (!current.playWhenReady &&
                        !current.isPlaying &&
                        crossfadeJob?.isActive != true &&
                        serviceRecoveryJob?.isActive != true &&
                        !pendingNetworkResume)
                ) {
                    break
                }
                refreshWakeLocks()
                if (pendingNetworkResume && isNetworkCurrentlyAvailable(this@SoundLapaPlaybackService)) {
                    triggerPendingNetworkResume()
                    delay(500L)
                    continue
                }

                val trackId = current.currentMediaItem?.mediaId
                val state = current.playbackState
                val now = SystemClock.elapsedRealtime()
                val duration = current.duration
                val pos = current.currentPosition.coerceAtLeast(0L)
                val bufferedPos = current.bufferedPosition.coerceAtLeast(pos)
                val bufferedAheadMs = (bufferedPos - pos).coerceAtLeast(0L)

                // 0. Cooperative silent prefetch gate:
                // Only allow silent background prefetching when active track is playing smoothly
                // with a healthy buffer ahead (or buffered to end), so active audio is never starved.
                val nearBufferedEnd = duration > 0L && bufferedPos >= (duration - 2_000L).coerceAtLeast(0L)
                val isActiveHealthy = current.isPlaying &&
                    state == Player.STATE_READY &&
                    activeNetworkResolutions.get() == 0 &&
                    (bufferedAheadMs >= 8_000L || nearBufferedEnd)

                if (isActiveHealthy) {
                    if (healthyReadySinceMs == 0L || trackId != lastObservedTrackId) {
                        healthyReadySinceMs = now
                    }
                    AudioPrefetchCache.setActivePlaybackBusy(false)
                    if (now - healthyReadySinceMs >= 1_200L && trackId != null) {
                        prefetchUpcomingForActiveDeck(current)
                    }
                } else {
                    healthyReadySinceMs = 0L
                    val needsFullPriority = current.playWhenReady &&
                        (state == Player.STATE_BUFFERING ||
                            activeNetworkResolutions.get() > 0 ||
                            bufferedAheadMs < 6_000L)
                    AudioPrefetchCache.setActivePlaybackBusy(needsFullPriority)
                }

                // 1a. Background unexpected IDLE recovery (prevents silent pause on background auto-next)
                if (current.playWhenReady &&
                    state == Player.STATE_IDLE &&
                    current.mediaItemCount > 0 &&
                    serviceRecoveryJob?.isActive != true &&
                    crossfadeJob?.isActive != true
                ) {
                    if (idleRecoverAttempts < 3) {
                        idleRecoverAttempts++
                        runCatching {
                            if (currentFocusMode != AudioFocusMode.MIX) {
                                ensureAppAudioFocusRequested()
                            }
                            current.prepare()
                            current.play()
                            refreshNotificationAlive(forceForeground = true)
                        }
                    }
                } else if (state == Player.STATE_READY) {
                    idleRecoverAttempts = 0
                }

                // 1b. Background buffering stall detector & auto-recovery
                if (current.playWhenReady && state == Player.STATE_BUFFERING && !current.isPlaying) {
                    val buf = current.bufferedPosition
                    if (trackId != lastObservedTrackId || buf > lastObservedBufferedPos + 1500L) {
                        lastObservedTrackId = trackId
                        lastObservedBufferedPos = buf
                        stalledSinceMs = now
                    } else if (stalledSinceMs > 0L && now - stalledSinceMs > 10_000L) {
                        stalledSinceMs = now
                        recoverStalledStreamInBackground(current)
                    }
                } else {
                    stalledSinceMs = 0L
                    lastObservedBufferedPos = current.bufferedPosition
                    lastObservedTrackId = trackId
                }

                // 2. Service-hosted end-of-track auto-crossfade (only when next track is already warm
                // so background transitions NEVER stall waiting on a cold standby deck)
                if (current.isPlaying &&
                    state == Player.STATE_READY &&
                    duration > 0L &&
                    trackId != null
                ) {
                    val remaining = (duration - pos).coerceAtLeast(0L)
                    if (smoothTransitionEnabled &&
                        !clipAudioMuteOverride &&
                        crossfadeJob?.isActive != true &&
                        autoCrossfadeTriggeredTrackId != trackId &&
                        current.hasNextMediaItem() &&
                        current.repeatMode != Player.REPEAT_MODE_ONE &&
                        duration > 20_000L &&
                        pos >= 4_000L
                    ) {
                        val configuredFadeMs = (smoothTransitionDurationSec * 1000L).coerceIn(1000L, 10_000L)
                        val effectiveFadeMs = min(configuredFadeMs, (duration / 2L).coerceAtLeast(800L))
                        if (remaining in 450L..(effectiveFadeMs + 2_200L)) {
                            val nextIdx = current.nextMediaItemIndex
                            val count = current.mediaItemCount
                            if (nextIdx in 0 until count) {
                                val nextItem = current.getMediaItemAt(nextIdx)
                                if (nextItem.mediaId != trackId && isMediaItemWarmForCrossfade(nextItem)) {
                                    val items = List(count) { idx -> current.getMediaItemAt(idx) }
                                    autoCrossfadeTriggeredTrackId = trackId
                                    startDualDeckCrossfade(
                                        mediaItems = items,
                                        targetIndex = nextIdx,
                                        startPositionMs = 0L,
                                        fadeDurationMs = effectiveFadeMs,
                                        repeatMode = current.repeatMode,
                                        shuffleEnabled = current.shuffleModeEnabled,
                                        maxLeadWaitMs = 2_400L,
                                        fallbackApplyOnActive = {
                                            activePlayer?.let { active ->
                                                active.volume = desiredPrimaryVolume()
                                                if (active.playbackState == Player.STATE_ENDED && active.hasNextMediaItem()) {
                                                    active.seekToNextMediaItem()
                                                    active.playWhenReady = true
                                                    active.prepare()
                                                    active.play()
                                                }
                                            }
                                        },
                                        onDeckActivated = { _, _ -> },
                                    )
                                }
                            }
                        }
                    }
                }
                delay(350L)
            }
            supervisorJob = null
            AudioPrefetchCache.setActivePlaybackBusy(false)
            refreshWakeLocks()
        }
    }

    private fun isMediaItemWarmForCrossfade(item: MediaItem): Boolean {
        val rawUri = (item.localConfiguration?.uri ?: item.requestMetadata.mediaUri)?.toString().orEmpty()
        if (rawUri.isBlank()) return false
        if (rawUri.startsWith("file://") || rawUri.startsWith("content://") || rawUri.startsWith("android.resource://")) {
            return true
        }
        val streamWarm = FullStreamResolver.peekCachedOrDirectStreamSync(rawUri) != null
        val diskWarm = AudioPrefetchCache.hasWarmCachedAudio(applicationContext, item.mediaId)
        return streamWarm || diskWarm
    }

    private fun recoverStalledStreamInBackground(player: ExoPlayer) {
        val media = player.currentMediaItem ?: return
        val mediaId = media.mediaId
        if (!isNetworkCurrentlyAvailable(this)) {
            if (player.playWhenReady && player.mediaItemCount > 0) {
                armPendingNetworkResume(
                    trackId = mediaId,
                    index = player.currentMediaItemIndex.coerceIn(0, player.mediaItemCount - 1),
                    positionMs = player.currentPosition.coerceAtLeast(0L),
                )
                refreshWakeLocks(forceRenew = true)
                refreshNotificationAlive(forceForeground = true)
            }
            return
        }
        val attempts = serviceRetryCounts[mediaId] ?: 0
        if (attempts >= 5) {
            if (player.playWhenReady && player.hasNextMediaItem()) {
                serviceRetryCounts.remove(mediaId)
                serviceScope.launch {
                    if (player === activePlayer && player.hasNextMediaItem()) {
                        player.seekToNextMediaItem()
                        player.playWhenReady = true
                        player.prepare()
                        player.play()
                        refreshNotificationAlive(forceForeground = true)
                    }
                }
            }
            return
        }
        serviceRetryCounts[mediaId] = attempts + 1

        val rawUri = media.localConfiguration?.uri?.toString()
        val sourceUri = media.mediaMetadata.extras?.getString("source_uri")
        FullStreamResolver.invalidateCachedStream(rawUri)
        FullStreamResolver.invalidateCachedStream(sourceUri)
        AudioPrefetchCache.evictTrack(this, mediaId)

        val resumePos = player.currentPosition.coerceAtLeast(0L)
        val idx = player.currentMediaItemIndex.coerceIn(0, (player.mediaItemCount - 1).coerceAtLeast(0))
        serviceScope.launch {
            refreshWakeLocks(forceRenew = true)
            if (player === activePlayer && player.mediaItemCount > 0) {
                player.seekTo(idx, resumePos)
                player.playWhenReady = true
                player.prepare()
                player.play()
                refreshNotificationAlive(forceForeground = true)
            }
        }
    }

    private fun prefetchUpcomingForActiveDeck(player: Player) {
        val dao = sharedDao ?: return
        val count = player.mediaItemCount
        if (count <= 1) return

        val curIdx = player.currentMediaItemIndex
        val nextIdx = player.nextMediaItemIndex
        val baseNextIdx = if (nextIdx != C.INDEX_UNSET) nextIdx else (curIdx + 1).takeIf { it in 0 until count } ?: return
        val primaryId = player.getMediaItemAt(baseNextIdx).mediaId
        if (primaryId.isNotBlank() && primaryId == lastPrefetchedTrackId) return
        lastPrefetchedTrackId = primaryId

        val repeatAll = player.repeatMode == Player.REPEAT_MODE_ALL
        val upcomingTracks = buildList {
            for (offset in 0 until 3) {
                val rawIdx = baseNextIdx + offset
                val resolvedIdx = when {
                    rawIdx < count -> rawIdx
                    repeatAll -> rawIdx % count
                    else -> -1
                }
                if (resolvedIdx !in 0 until count || resolvedIdx == curIdx) continue
                val item = player.getMediaItemAt(resolvedIdx)
                val rawUri = (item.localConfiguration?.uri ?: item.requestMetadata.mediaUri)?.toString().orEmpty()
                if (rawUri.isBlank() || rawUri.startsWith("content://") || rawUri.startsWith("file://")) continue
                val id = item.mediaId.ifBlank { "media_$resolvedIdx" }
                val title = item.mediaMetadata.title?.toString().orEmpty()
                val artist = item.mediaMetadata.artist?.toString().orEmpty()
                val sourceUri = item.mediaMetadata.extras?.getString("source_uri") ?: rawUri
                val durationMs = item.mediaMetadata.extras?.getLong("duration_ms", 0L) ?: 0L
                add(
                    com.example.data.local.TrackEntity(
                        id = id,
                        title = title,
                        artist = artist,
                        genre = "",
                        durationMs = durationMs,
                        sourceUri = sourceUri,
                        waveformJson = "",
                        cachedFilePath = null,
                        coverArtPath = null,
                        accentColorHex = 0xFF8B5CF6L,
                        secondaryColorHex = 0xFF5CE1E6L,
                        isUserUpload = false,
                        isCachedOffline = false,
                        fileSizeBytes = 0L,
                    ),
                )
            }
        }
        if (upcomingTracks.isNotEmpty()) {
            AudioPrefetchCache.prefetchUpcomingTracks(applicationContext, upcomingTracks, dao)
        }
    }

    @OptIn(UnstableApi::class)
    private fun buildDeckPlayer(handleAudioFocus: Boolean): ExoPlayer {
        val dao = sharedDao ?: SoundLapaDatabase.getInstance(this).soundLapaDao().also { sharedDao = it }
        val attrs = sharedAudioAttributes ?: AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build().also { sharedAudioAttributes = it }

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 30_000,
                /* maxBufferMs = */ 90_000,
                /* bufferForPlaybackMs = */ 200,
                /* bufferForPlaybackAfterRebufferMs = */ 750,
            )
            .setBackBuffer(/* backBufferDurationMs = */ 20_000, /* retainBackBufferFromKeyframe = */ false)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
        val mediaSourceFactory = SoundLapaMediaSourceFactory(
            context = this,
            dao = dao,
            resolveScope = serviceScope,
            extractorsFactory = extractorsFactory,
            onResolutionStateChanged = { delta ->
                if (delta > 0) {
                    activeNetworkResolutions.incrementAndGet()
                    AudioPrefetchCache.setActivePlaybackBusy(true)
                } else {
                    activeNetworkResolutions.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
                }
                serviceScope.launch(Dispatchers.Main.immediate) { refreshWakeLocks() }
            },
        ).apply {
            setLoadErrorHandlingPolicy(
                object : DefaultLoadErrorHandlingPolicy(6) {
                    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                        val cause = loadErrorInfo.exception
                        if (cause is HttpDataSource.InvalidResponseCodeException &&
                            (cause.responseCode == 403 || cause.responseCode == 410 || cause.responseCode == 404)
                        ) {
                            // Fail fast on expired signed CDN URLs so service error recovery re-resolves cleanly
                            return C.TIME_UNSET
                        }
                        return super.getRetryDelayMsFor(loadErrorInfo).coerceAtMost(4_000L)
                    }
                },
            )
        }

        return ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(attrs, handleAudioFocus)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
    }

    private fun ensureStandbyPlayer(): ExoPlayer {
        standbyPlayer?.let { return it }
        val existingOther = when {
            activePlayer === deckA && deckB != null -> deckB
            activePlayer === deckB && deckA != null -> deckA
            else -> null
        }
        if (existingOther != null) {
            standbyPlayer = existingOther
            return existingOther
        }
        val created = buildDeckPlayer(handleAudioFocus = false)
        if (deckA == null) deckA = created else deckB = created
        standbyPlayer = created
        return created
    }

    /**
     * Synchronously stops, mutes, and clears every deck other than [exceptDeck] so two tracks
     * can never overlap or echo at playback start. Skips already-idle, empty decks to avoid
     * blocking the main thread on ExoPlayer's internal looper during normal track switches.
     */
    private fun silenceStandbyDecksSync(exceptDeck: ExoPlayer? = activePlayer) {
        listOfNotNull(deckA, deckB).forEach { deck ->
            if (deck !== exceptDeck) {
                val needsReset = deck.playbackState != Player.STATE_IDLE ||
                    deck.mediaItemCount > 0 ||
                    deck.playWhenReady ||
                    deck.volume > 0.001f
                if (!needsReset) return@forEach
                runCatching {
                    deck.removeListener(activePlayerListener)
                    deck.volume = 0f
                    deck.playWhenReady = false
                    deck.pause()
                    deck.stop()
                    deck.clearMediaItems()
                }
            }
        }
    }

    private fun prepareCleanSingleDeckStartSync() {
        crossfadeGeneration++
        isTransitioningSwap = false
        autoCrossfadeTriggeredTrackId = null
        crossfadeJob?.cancel()
        crossfadeJob = null
        silenceStandbyDecksSync(exceptDeck = activePlayer)
        activePlayer?.let { active ->
            active.volume = desiredPrimaryVolume()
        }
        refreshWakeLocks()
    }

    @OptIn(UnstableApi::class)
    private fun startDualDeckCrossfade(
        mediaItems: List<MediaItem>,
        targetIndex: Int,
        startPositionMs: Long,
        fadeDurationMs: Long,
        repeatMode: Int,
        shuffleEnabled: Boolean,
        maxLeadWaitMs: Long,
        fallbackApplyOnActive: () -> Unit,
        onDeckActivated: (activatedMediaId: String?, isReady: Boolean) -> Unit,
    ) {
        val outgoing = activePlayer
        val incoming = standbyPlayer ?: ensureStandbyPlayer()
        val attrs = sharedAudioAttributes
        val expectedIncomingId = mediaItems.getOrNull(targetIndex)?.mediaId
        val outgoingId = outgoing?.currentMediaItem?.mediaId
        if (outgoing == null ||
            attrs == null ||
            targetIndex !in mediaItems.indices ||
            outgoing === incoming ||
            (outgoingId != null && outgoingId == expectedIncomingId)
        ) {
            fallbackApplyOnActive()
            return
        }

        val myGeneration = ++crossfadeGeneration
        crossfadeJob?.cancel()
        isTransitioningSwap = false
        silenceStandbyDecksSync(exceptDeck = outgoing)

        val safeFadeMs = fadeDurationMs.coerceIn(500L, 10_000L)
        val startOutVol = outgoing.volume.coerceIn(0.05f, 1f)
        val safeStart = startPositionMs.coerceAtLeast(0L)

        crossfadeJob = serviceScope.launch {
            var swapped = false
            refreshWakeLocks()
            try {
                // 1. Prepare incoming track silently on standby deck while outgoing finishes cleanly
                incoming.volume = 0f
                incoming.playWhenReady = false
                incoming.repeatMode = repeatMode
                incoming.shuffleModeEnabled = shuffleEnabled
                incoming.setMediaItems(mediaItems, targetIndex, safeStart)
                incoming.prepare()

                val prepareStartWallMs = SystemClock.elapsedRealtime()
                val maxPrepareWaitMs = 9_000L
                while (isActive &&
                    myGeneration == crossfadeGeneration &&
                    incoming.playerError == null &&
                    incoming.playbackState != Player.STATE_READY &&
                    incoming.playbackState != Player.STATE_ENDED &&
                    (SystemClock.elapsedRealtime() - prepareStartWallMs) < maxPrepareWaitMs
                ) {
                    // Abort immediately if outgoing already auto-advanced into another track
                    if (outgoingId != null && outgoing.currentMediaItem?.mediaId != outgoingId) {
                        silenceStandbyDecksSync(exceptDeck = outgoing)
                        outgoing.volume = desiredPrimaryVolume()
                        return@launch
                    }
                    val outDuration = outgoing.duration
                    if (outDuration > 0L && outgoing.currentPosition >= outDuration - 260L) {
                        break
                    }
                    if (!outgoing.isPlaying && outgoing.playbackState == Player.STATE_ENDED) {
                        break
                    }
                    delay(16L)
                }

                if (!isActive || myGeneration != crossfadeGeneration) return@launch

                // If outgoing already transitioned naturally to the next track during prepare,
                // DO NOT start incoming — that would cause instant track doubling!
                if (outgoingId != null && outgoing.currentMediaItem?.mediaId != outgoingId) {
                    silenceStandbyDecksSync(exceptDeck = outgoing)
                    outgoing.volume = desiredPrimaryVolume()
                    return@launch
                }

                if (incoming.playbackState != Player.STATE_READY) {
                    silenceStandbyDecksSync(exceptDeck = outgoing)
                    outgoing.volume = desiredPrimaryVolume()
                    fallbackApplyOnActive()
                    return@launch
                }

                // 2. If triggered slightly early for pre-buffering, wait until remaining enters fade window
                if (maxLeadWaitMs > 0L) {
                    val leadStartWallMs = SystemClock.elapsedRealtime()
                    while (isActive &&
                        myGeneration == crossfadeGeneration &&
                        outgoing.isPlaying &&
                        outgoing.playbackState == Player.STATE_READY &&
                        (SystemClock.elapsedRealtime() - leadStartWallMs) < maxLeadWaitMs
                    ) {
                        if (outgoingId != null && outgoing.currentMediaItem?.mediaId != outgoingId) {
                            silenceStandbyDecksSync(exceptDeck = outgoing)
                            outgoing.volume = desiredPrimaryVolume()
                            return@launch
                        }
                        val dur = outgoing.duration
                        if (dur <= 0L) break
                        val rem = dur - outgoing.currentPosition
                        if (rem <= safeFadeMs + 100L) break
                        delay(16L)
                    }
                }

                if (!isActive ||
                    myGeneration != crossfadeGeneration ||
                    clipAudioMuteOverride ||
                    (outgoingId != null && outgoing.currentMediaItem?.mediaId != outgoingId) ||
                    (!outgoing.isPlaying && !outgoing.playWhenReady)
                ) {
                    silenceStandbyDecksSync(exceptDeck = outgoing)
                    outgoing.volume = desiredPrimaryVolume()
                    if (outgoingId == null || outgoing.currentMediaItem?.mediaId == outgoingId) {
                        fallbackApplyOnActive()
                    }
                    return@launch
                }

                // 3. Isolate outgoing deck so it can NEVER auto-advance into the incoming track
                // and produce a doubled/echoed start while fading out.
                runCatching {
                    outgoing.repeatMode = Player.REPEAT_MODE_OFF
                    val curOutIdx = outgoing.currentMediaItemIndex
                    val curOutCount = outgoing.mediaItemCount
                    if (curOutIdx in 0 until curOutCount && curOutIdx + 1 < curOutCount) {
                        outgoing.removeMediaItems(curOutIdx + 1, curOutCount)
                    }
                }

                // Switch active deck cleanly & attach listener BEFORE starting incoming playback
                isTransitioningSwap = true
                if (currentFocusMode != AudioFocusMode.MIX) {
                    ensureAppAudioFocusRequested()
                }
                outgoing.removeListener(activePlayerListener)
                incoming.addListener(activePlayerListener)
                incoming.volume = 0f
                incoming.seekTo(targetIndex, safeStart)
                incoming.playWhenReady = true
                incoming.play()

                val primeStartWallMs = SystemClock.elapsedRealtime()
                while (isActive &&
                    myGeneration == crossfadeGeneration &&
                    !incoming.isPlaying &&
                    (SystemClock.elapsedRealtime() - primeStartWallMs) < 180L
                ) {
                    delay(16L)
                }
                if (!isActive || myGeneration != crossfadeGeneration || clipAudioMuteOverride) {
                    incoming.removeListener(activePlayerListener)
                    outgoing.addListener(activePlayerListener)
                    isTransitioningSwap = false
                    return@launch
                }

                activePlayer = incoming
                standbyPlayer = outgoing
                mediaSession?.player = incoming
                swapped = true
                isTransitioningSwap = false
                lastPrefetchedTrackId = null
                refreshNotificationAlive(forceForeground = true)
                ensureSupervisorState(incoming)

                onActiveDeckSwapped?.invoke(incoming.currentMediaItem?.mediaId ?: expectedIncomingId)
                onDeckActivated(expectedIncomingId, true)

                val outgoingTotalDur = outgoing.duration
                val effectiveFadeMs = CrossfadeMath.computeEffectiveFadeMs(
                    requestedFadeMs = safeFadeMs,
                    outgoingDurationMs = outgoingTotalDur,
                    outgoingPositionMs = outgoing.currentPosition,
                )

                // 5. Monotonic wall-clock equal-power cubic smoothstep crossfade
                val fadeStartWallMs = SystemClock.elapsedRealtime()
                var outgoingSilenced = false
                while (isActive && myGeneration == crossfadeGeneration) {
                    if (incoming.playerError != null || incoming.playbackState == Player.STATE_IDLE) {
                        break
                    }
                    val fadeElapsedMs = (SystemClock.elapsedRealtime() - fadeStartWallMs).coerceAtLeast(0L)
                    val outDur = outgoing.duration
                    val outPos = outgoing.currentPosition.coerceAtLeast(0L)
                    val outSwitched = outgoingId != null && outgoing.currentMediaItem?.mediaId != outgoingId
                    val outNearEnd = outDur > 0L && outPos >= (outDur - 90L).coerceAtLeast(0L)
                    val outDone = outgoingSilenced ||
                        outSwitched ||
                        outNearEnd ||
                        outgoing.playbackState == Player.STATE_ENDED ||
                        outgoing.playbackState == Player.STATE_IDLE

                    if (outDone && !outgoingSilenced) {
                        outgoingSilenced = true
                        runCatching {
                            outgoing.volume = 0f
                            outgoing.playWhenReady = false
                            outgoing.pause()
                        }
                    }

                    val gains = CrossfadeMath.computeGains(
                        elapsedMs = fadeElapsedMs,
                        fadeDurationMs = effectiveFadeMs,
                        startOutgoingVolume = startOutVol,
                        targetIncomingVolume = desiredPrimaryVolume(),
                        outgoingEnded = outDone,
                    )

                    outgoing.volume = if (clipAudioMuteOverride || outDone) 0f else gains.outgoingGain
                    incoming.volume = if (clipAudioMuteOverride) 0f else gains.incomingGain

                    if (gains.progress >= 1f) break
                    delay(16L)
                }

                if (myGeneration == crossfadeGeneration) {
                    incoming.volume = desiredPrimaryVolume()
                    silenceStandbyDecksSync(exceptDeck = activePlayer)
                }
            } finally {
                isTransitioningSwap = false
                if (myGeneration == crossfadeGeneration) {
                    activePlayer?.volume = desiredPrimaryVolume()
                    val nonActive = if (swapped) outgoing else incoming
                    if (nonActive !== activePlayer) {
                        silenceStandbyDecksSync(exceptDeck = activePlayer)
                    }
                } else if (!swapped && incoming !== activePlayer) {
                    runCatching {
                        incoming.volume = 0f
                        incoming.playWhenReady = false
                        incoming.pause()
                        incoming.stop()
                        incoming.clearMediaItems()
                    }
                }
                refreshWakeLocks()
            }
        }
    }

    private fun cancelCrossfade(restorePrimaryVolume: Boolean) {
        crossfadeGeneration++
        isTransitioningSwap = false
        crossfadeJob?.cancel()
        crossfadeJob = null
        silenceStandbyDecksSync(exceptDeck = activePlayer)
        if (restorePrimaryVolume) {
            activePlayer?.volume = desiredPrimaryVolume()
        }
        refreshWakeLocks()
    }

    private fun ensureAppAudioFocusRequested() {
        val am = audioManager ?: return
        val mode = currentFocusMode
        if (mode == AudioFocusMode.MIX) {
            abandonAppAudioFocus()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (appAudioFocusRequest != null && appAudioFocusModeBuilt != mode) {
                appAudioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                appAudioFocusRequest = null
            }
            if (appAudioFocusRequest == null) {
                val attrs = PlatformAudioAttributes.Builder()
                    .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                    .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                appAudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(appAudioFocusListener, Handler(Looper.getMainLooper()))
                    .setWillPauseWhenDucked(mode == AudioFocusMode.PAUSE)
                    .setAcceptsDelayedFocusGain(true)
                    .build()
                appAudioFocusModeBuilt = mode
            }
            appAudioFocusRequest?.let { am.requestAudioFocus(it) }
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                appAudioFocusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN,
            )
        }
    }

    private fun abandonAppAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appAudioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(appAudioFocusListener)
        }
        appAudioFocusRequest = null
        appAudioFocusModeBuilt = null
        isDuckedByFocus = false
        pausedByFocusLoss = false
    }

    private fun applyAudioFocusMode(mode: AudioFocusMode) {
        currentFocusMode = mode
        val attrs = sharedAudioAttributes ?: return
        activePlayer?.setAudioAttributes(attrs, /* handleAudioFocus = */ false)
        when (mode) {
            AudioFocusMode.PAUSE -> {
                isDuckedByFocus = false
                if (crossfadeJob?.isActive != true) {
                    activePlayer?.volume = desiredPrimaryVolume()
                }
                if (activePlayer?.isPlaying == true || activePlayer?.playWhenReady == true) {
                    ensureAppAudioFocusRequested()
                }
            }
            AudioFocusMode.DUCK -> {
                pausedByFocusLoss = false
                if (activePlayer?.isPlaying == true || activePlayer?.playWhenReady == true) {
                    ensureAppAudioFocusRequested()
                }
            }
            AudioFocusMode.MIX -> {
                abandonAppAudioFocus()
                if (crossfadeJob?.isActive != true) {
                    activePlayer?.volume = desiredPrimaryVolume()
                }
            }
        }
        activePlayer?.let { updateAudioFocusTelemetry(it, it.playbackSuppressionReason) }
    }

    private fun updateAudioFocusTelemetry(player: Player, suppressionReason: Int) {
        _audioFocusStatus.value = when {
            isDuckedByFocus && currentFocusMode == AudioFocusMode.DUCK -> AudioFocusUiStatus.DUCKING
            pausedByFocusLoss && currentFocusMode == AudioFocusMode.PAUSE -> AudioFocusUiStatus.TRANSIENT_LOSS
            suppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS ->
                AudioFocusUiStatus.TRANSIENT_LOSS
            player.isPlaying ->
                AudioFocusUiStatus.ACTIVE
            else ->
                AudioFocusUiStatus.IDLE
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        // Keep the player notification alive in the shade even while paused; only tear down on
        // explicit stop (STATE_IDLE / empty queue) or when the user swipes the paused notification.
        val hasActiveMedia = player != null &&
            player.mediaItemCount > 0 &&
            player.playbackState != Player.STATE_IDLE
        if (!hasActiveMedia) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        clearPendingNetworkResume()
        unregisterNetworkRecoveryCallback()
        abandonAppAudioFocus()
        cancelCrossfade(restorePrimaryVolume = true)
        supervisorJob?.cancel()
        supervisorJob = null
        serviceRecoveryJob?.cancel()
        serviceRecoveryJob = null
        mainHandler.removeCallbacks(coalescedNotificationRefresh)
        activeNetworkResolutions.set(0)
        refreshWakeLocks()
        serviceScope.cancel()
        deckA?.removeListener(activePlayerListener)
        deckB?.removeListener(activePlayerListener)
        mediaSession?.release()
        mediaSession = null
        deckA?.release()
        deckB?.release()
        deckA = null
        deckB = null
        activePlayer = null
        standbyPlayer = null
        _audioFocusStatus.value = AudioFocusUiStatus.IDLE
        super.onDestroy()
    }

    companion object {
        private const val PLAYBACK_NOTIFICATION_CHANNEL_ID = "soundlap_playback_channel"

        @Volatile
        private var activeInstance: SoundLapaPlaybackService? = null

        @Volatile
        var onActiveDeckSwapped: ((String?) -> Unit)? = null

        private val _audioFocusStatus = MutableStateFlow(AudioFocusUiStatus.IDLE)
        val audioFocusStatus: StateFlow<AudioFocusUiStatus> = _audioFocusStatus.asStateFlow()

        fun isServiceRunning(): Boolean = activeInstance != null

        fun prepareCleanSingleDeckStart() {
            activeInstance?.prepareCleanSingleDeckStartSync()
        }

        fun performDualDeckCrossfade(
            mediaItems: List<MediaItem>,
            targetIndex: Int,
            startPositionMs: Long,
            fadeDurationMs: Long,
            repeatMode: Int,
            shuffleEnabled: Boolean,
            maxLeadWaitMs: Long = 0L,
            fallbackApplyOnActive: () -> Unit,
            onDeckActivated: (activatedMediaId: String?, isReady: Boolean) -> Unit,
        ) {
            val service = activeInstance
            if (service != null) {
                service.startDualDeckCrossfade(
                    mediaItems = mediaItems,
                    targetIndex = targetIndex,
                    startPositionMs = startPositionMs,
                    fadeDurationMs = fadeDurationMs,
                    repeatMode = repeatMode,
                    shuffleEnabled = shuffleEnabled,
                    maxLeadWaitMs = maxLeadWaitMs,
                    fallbackApplyOnActive = fallbackApplyOnActive,
                    onDeckActivated = onDeckActivated,
                )
            } else {
                fallbackApplyOnActive()
            }
        }

        fun stopActiveCrossfade(restorePrimaryVolume: Boolean = true) {
            activeInstance?.cancelCrossfade(restorePrimaryVolume)
        }

        fun setAudioFocusMode(mode: AudioFocusMode) {
            activeInstance?.applyAudioFocusMode(mode)
        }

        fun setClipAudioMuteOverride(muted: Boolean) {
            activeInstance?.applyClipAudioMuteOverrideSync(muted)
        }
    }
}

@UnstableApi
private class SoundLapaMediaSourceFactory(
    private val context: Context,
    private val dao: SoundLapaDao,
    private val resolveScope: CoroutineScope,
    private val extractorsFactory: DefaultExtractorsFactory,
    private val onResolutionStateChanged: (Int) -> Unit,
) : MediaSource.Factory {

    private var drmProvider: DrmSessionManagerProvider? = null
    private var loadErrorPolicy: LoadErrorHandlingPolicy? = null

    private val sharedHttpFactory = DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setUserAgent(FullStreamResolver.DEFAULT_BROWSER_USER_AGENT)
        .setConnectTimeoutMs(10_000)
        .setReadTimeoutMs(20_000)

    private val sharedDataSourceFactory = DefaultDataSource.Factory(context, sharedHttpFactory)

    override fun setDrmSessionManagerProvider(drmSessionManagerProvider: DrmSessionManagerProvider): MediaSource.Factory {
        drmProvider = drmSessionManagerProvider
        return this
    }

    override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: LoadErrorHandlingPolicy): MediaSource.Factory {
        this.loadErrorPolicy = loadErrorHandlingPolicy
        return this
    }

    override fun getSupportedTypes(): IntArray = intArrayOf(
        C.CONTENT_TYPE_HLS,
        C.CONTENT_TYPE_OTHER,
    )

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val uri = mediaItem.localConfiguration?.uri ?: mediaItem.requestMetadata.mediaUri
        val scheme = uri?.scheme?.lowercase().orEmpty()
        if (scheme == "content" || scheme == "android.resource") {
            return ProgressiveMediaSource.Factory(sharedDataSourceFactory, extractorsFactory).apply {
                drmProvider?.let { setDrmSessionManagerProvider(it) }
                loadErrorPolicy?.let { setLoadErrorHandlingPolicy(it) }
            }.createMediaSource(mediaItem)
        }

        val resolvedItem = if (mediaItem.localConfiguration == null && uri != null) {
            mediaItem.buildUpon().setUri(uri).build()
        } else {
            mediaItem
        }

        return ResolvingCompositeMediaSource(
            initialMediaItem = resolvedItem,
            context = context,
            dao = dao,
            resolveScope = resolveScope,
            extractorsFactory = extractorsFactory,
            sharedDataSourceFactory = sharedDataSourceFactory,
            drmProvider = drmProvider,
            loadErrorPolicy = loadErrorPolicy,
            onResolutionStateChanged = onResolutionStateChanged,
        )
    }
}

@UnstableApi
private class ResolvingCompositeMediaSource(
    private val initialMediaItem: MediaItem,
    private val context: Context,
    private val dao: SoundLapaDao,
    private val resolveScope: CoroutineScope,
    private val extractorsFactory: DefaultExtractorsFactory,
    private val sharedDataSourceFactory: DefaultDataSource.Factory,
    private val drmProvider: DrmSessionManagerProvider?,
    private val loadErrorPolicy: LoadErrorHandlingPolicy?,
    private val onResolutionStateChanged: (Int) -> Unit,
) : CompositeMediaSource<Int>() {

    @Volatile
    private var released = false
    @Volatile
    private var resolutionError: IOException? = null
    private var childMediaSource: MediaSource? = null
    private var resolveJob: Job? = null

    override fun getMediaItem(): MediaItem = initialMediaItem

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        released = false
        resolutionError = null
        childMediaSource = null

        val playbackLooper = Looper.myLooper() ?: Looper.getMainLooper()
        val playbackHandler = Handler(playbackLooper)

        val rawUri = (initialMediaItem.localConfiguration?.uri ?: initialMediaItem.requestMetadata.mediaUri)
            ?.toString()
            .orEmpty()
        val title = initialMediaItem.mediaMetadata.title?.toString()
        val artist = initialMediaItem.mediaMetadata.artist?.toString()
        val trackId = initialMediaItem.mediaId.takeIf { it.isNotBlank() }
        val originalSourceUri = initialMediaItem.mediaMetadata.extras?.getString("source_uri")
        val expectedDurationMs = initialMediaItem.mediaMetadata.extras?.getLong("duration_ms", 0L) ?: 0L

        resolveJob?.cancel()
        val fastCached = FullStreamResolver.peekCachedOrDirectStreamSync(rawUri)
        if (fastCached != null) {
            val childSource = buildChildMediaSource(fastCached)
            childMediaSource = childSource
            prepareChildSource(0, childSource)
            return
        }

        resolveJob = resolveScope.launch(Dispatchers.IO) {
            onResolutionStateChanged(+1)
            val resolved = try {
                runCatching {
                    FullStreamResolver.resolveAudioStreamForUri(
                        rawUri = rawUri,
                        fallbackTitle = title,
                        fallbackArtist = artist,
                        trackId = trackId,
                        originalSourceUri = originalSourceUri,
                        dao = dao,
                        expectedDurationMs = expectedDurationMs,
                    )
                }.getOrNull()
            } finally {
                onResolutionStateChanged(-1)
            }

            if (!isActive || released || !playbackLooper.thread.isAlive) {
                return@launch
            }

            playbackHandler.post {
                if (released) return@post
                if (resolved == null) {
                    resolutionError = IOException("Unable to resolve playable audio stream for $rawUri")
                    return@post
                }
                val childSource = buildChildMediaSource(resolved)
                childMediaSource = childSource
                prepareChildSource(0, childSource)
            }
        }
    }

    @Throws(IOException::class)
    override fun maybeThrowSourceInfoRefreshError() {
        resolutionError?.let { throw it }
        super.maybeThrowSourceInfoRefreshError()
    }

    override fun onChildSourceInfoRefreshed(
        childSourceId: Int,
        mediaSource: MediaSource,
        newTimeline: Timeline,
    ) {
        refreshSourceInfo(PreservingMediaItemTimeline(newTimeline, initialMediaItem))
    }

    override fun createPeriod(
        id: MediaSource.MediaPeriodId,
        allocator: Allocator,
        startPositionUs: Long,
    ): MediaPeriod {
        val child = childMediaSource ?: throw IOException("Child MediaSource is not initialized")
        return child.createPeriod(id, allocator, startPositionUs)
    }

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        childMediaSource?.releasePeriod(mediaPeriod)
    }

    override fun releaseSourceInternal() {
        released = true
        resolveJob?.cancel()
        resolveJob = null
        childMediaSource = null
        resolutionError = null
        super.releaseSourceInternal()
    }

    private fun buildChildMediaSource(resolved: ResolvedAudioStream): MediaSource {
        val rawDataSourceFactory = if (resolved.headers.isNotEmpty()) {
            val httpFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(10_000)
                .setReadTimeoutMs(20_000)
                .setDefaultRequestProperties(resolved.headers)
            DefaultDataSource.Factory(context, httpFactory)
        } else {
            sharedDataSourceFactory
        }

        val isRemoteHttp = resolved.directUrl.startsWith("http://", ignoreCase = true) ||
            resolved.directUrl.startsWith("https://", ignoreCase = true)
        val isHls = resolved.isHls || resolved.directUrl.contains(".m3u8", ignoreCase = true)
        val stableCacheKey = if (!isHls && isRemoteHttp) {
            AudioPrefetchCache.cacheKeyForTrack(initialMediaItem.mediaId)
        } else {
            null
        }

        val childItemBuilder = initialMediaItem.buildUpon()
            .setUri(Uri.parse(resolved.directUrl))
        if (stableCacheKey != null) {
            childItemBuilder.setCustomCacheKey(stableCacheKey)
        }
        val childItem = childItemBuilder.build()

        val effectiveDataSourceFactory = if (stableCacheKey != null) {
            AudioPrefetchCache.wrapDataSourceFactory(context, rawDataSourceFactory)
        } else {
            rawDataSourceFactory
        }

        return if (isHls) {
            HlsMediaSource.Factory(rawDataSourceFactory).apply {
                drmProvider?.let { setDrmSessionManagerProvider(it) }
                loadErrorPolicy?.let { setLoadErrorHandlingPolicy(it) }
            }.createMediaSource(childItem)
        } else {
            ProgressiveMediaSource.Factory(effectiveDataSourceFactory, extractorsFactory).apply {
                drmProvider?.let { setDrmSessionManagerProvider(it) }
                loadErrorPolicy?.let { setLoadErrorHandlingPolicy(it) }
            }.createMediaSource(childItem)
        }
    }
}

@UnstableApi
private class PreservingMediaItemTimeline(
    timeline: Timeline,
    private val mediaItem: MediaItem,
) : ForwardingTimeline(timeline) {
    override fun getWindow(
        windowIndex: Int,
        window: Window,
        defaultPositionProjectionUs: Long,
    ): Window {
        super.getWindow(windowIndex, window, defaultPositionProjectionUs)
        window.mediaItem = mediaItem
        return window
    }
}
