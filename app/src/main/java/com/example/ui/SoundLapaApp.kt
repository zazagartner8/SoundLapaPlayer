package com.example.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Precision
import com.example.R
import com.example.SoundLapaApplication
import com.example.ui.cache.PlaylistVisualCache
import com.example.data.local.AppThemeMode
import com.example.data.local.LocalExplicitTrackIds
import com.example.data.local.PlaylistEntity
import com.example.data.local.TrackEntity
import com.example.data.remote.CloudLibraryRepository
import com.example.ui.auth.GoogleAuthManager
import com.example.ui.auth.findActivity
import com.example.ui.components.AddToPlaylistBottomSheet
import com.example.ui.components.ArtistCreditPickerDialog
import com.example.ui.components.BugReportDialog
import com.example.ui.components.EditPlaylistDialog
import com.example.ui.components.EditTrackDialog
import com.example.ui.components.FloatingMiniPlayer
import com.example.ui.components.HapticConfig
import com.example.ui.components.ImportPlaylistModalDialog
import com.example.ui.components.LiquidBottomNavBar
import com.example.ui.components.LiquidNavigationRail
import com.example.ui.components.LocalHapticsConfig
import com.example.ui.components.LocalOnTopBannerReady
import com.example.ui.components.NetworkReconnectedBanner
import com.example.ui.components.OfflineNetworkErrorBanner
import com.example.ui.components.QueueBottomSheet
import com.example.ui.components.StartupBootStage
import com.example.ui.components.StartupLoadingOverlay
import com.example.ui.components.StartupProgressState
import com.example.ui.components.StartupReadinessEvaluator
import com.example.ui.components.SystemUtilityTopBar
import com.example.ui.components.TrackOptionsBottomSheet
import com.example.ui.components.UploadTracksBottomSheet
import com.example.ui.components.rememberSoundLapaHaptics
import com.example.ui.components.splitArtistCredits
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.i18n.stringsForLanguage
import com.example.ui.screens.AboutScreen
import com.example.ui.screens.ArtistProfileScreen
import com.example.ui.screens.BannedAccountScreen
import com.example.ui.screens.ChangelogHistoryScreen
import com.example.ui.screens.CollectionFeedScreen
import com.example.ui.screens.DeveloperScreen
import com.example.ui.screens.EasterEggScreen
import com.example.ui.screens.GoogleAuthScreen
import com.example.ui.screens.HomeCollectionType
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.NowPlayingSheet
import com.example.ui.screens.SearchScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.StreamScreen
import com.example.ui.screens.UserProfileAndFriendsScreen
import com.example.ui.screens.isEasterEggSearchQuery
import com.example.ui.shaders.LocalBatterySaverEnabled
import com.example.ui.shaders.LocalDataSaverEnabled
import com.example.ui.shaders.LocalIsMainUiVisible
import com.example.ui.shaders.LocalStartupArtworkTracker
import com.example.ui.shaders.StartupArtworkTracker
import com.example.ui.theme.LiquidRose
import com.example.ui.theme.LocalIsAmoledTheme
import com.example.ui.theme.LocalReducedMotion
import com.example.ui.theme.SoundLapMotion
import com.example.ui.theme.SoundLapaTheme
import com.example.ui.theme.resolveCoverImageData
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicInteger

@Serializable
object HomeRoute

@Serializable
object SearchRoute

@Serializable
object LibraryRoute

private val SilkyEaseOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

private data class TrackOptionsMenuTarget(
    val track: TrackEntity,
    val playlistId: String? = null,
    val canMoveUp: Boolean = false,
    val canMoveDown: Boolean = false,
)

private fun tabIndexForRoute(route: String?): Int = when {
    route?.contains("SearchRoute") == true -> 1
    route?.contains("LibraryRoute") == true -> 2
    else -> 0
}

@Composable
fun SoundLapaApp(
    pendingAdminTabDeepLink: String? = null,
    onConsumeAdminTabDeepLink: () -> Unit = {},
) {
    val context = LocalContext.current
    val app = context.applicationContext as SoundLapaApplication
    val preferences = remember(app) { app.preferences }
    val preAuthSettings by preferences.settings.collectAsStateWithLifecycle(
        initialValue = preferences.currentSettings(),
    )
    val preAuthStrings = remember(preAuthSettings.appLanguage) {
        stringsForLanguage(preAuthSettings.appLanguage)
    }

    val currentUser by remember { GoogleAuthManager.observeCurrentUser() }
        .collectAsStateWithLifecycle()

    val rootLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(rootLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                GoogleAuthManager.refreshCurrentUser()
            }
        }
        rootLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { rootLifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val user = currentUser
    if (user == null && !preAuthSettings.isGuestMode) {
        val scope = app.appScope
        SoundLapaTheme(
            darkTheme = preAuthSettings.themeMode.isDark,
            amoledTheme = preAuthSettings.themeMode == AppThemeMode.AMOLED,
            accentColor = Color(preAuthSettings.accentColorArgb),
        ) {
            CompositionLocalProvider(
                LocalAppStrings provides preAuthStrings,
                LocalDataSaverEnabled provides preAuthSettings.dataSaverEnabled,
                LocalReducedMotion provides preAuthSettings.batterySaverEnabled,
                LocalBatterySaverEnabled provides preAuthSettings.batterySaverEnabled,
                LocalHapticsConfig provides HapticConfig(
                    enabled = preAuthSettings.hapticsEnabled,
                    intensityPercent = preAuthSettings.hapticIntensity,
                ),
            ) {
                GoogleAuthScreen(
                    currentLanguageCode = preAuthSettings.appLanguage,
                    onSelectLanguage = { langCode ->
                        scope.launch { preferences.setAppLanguage(langCode) }
                    },
                    onAuthSuccess = {
                        GoogleAuthManager.refreshCurrentUser()
                        scope.launch { preferences.setGuestMode(false) }
                    },
                    onContinueAsGuest = {
                        scope.launch { preferences.setGuestMode(true) }
                    },
                )
            }
        }
        return
    }

    val isGuest = user == null && preAuthSettings.isGuestMode
    val uid = user?.uid ?: "guest_local"
    key(uid) {
        val viewModel: SoundLapaViewModel = viewModel(
            key = uid,
            factory = viewModelFactory {
                initializer {
                    val application = checkNotNull(this[APPLICATION_KEY]) {
                        "APPLICATION_KEY missing from CreationExtras"
                    }
                    val cloudRepository = if (isGuest) {
                        null
                    } else {
                        val databaseId = application.getString(R.string.firestore_database_id)
                        val db = FirebaseFirestore.getInstance(databaseId)
                        CloudLibraryRepository(db, Firebase.auth)
                    }
                    SoundLapaViewModel(
                        application = application,
                        cloudRepository = cloudRepository,
                        cloudUserId = if (isGuest) null else uid,
                        cloudDisplayName = user?.displayName,
                        cloudEmail = user?.email,
                        cloudPhotoUrl = user?.photoUrl?.toString(),
                        isGuestMode = isGuest,
                    )
                }
            },
        )
        SoundLapaAuthenticatedShell(
            viewModel = viewModel,
            pendingAdminTabDeepLink = pendingAdminTabDeepLink,
            onConsumeAdminTabDeepLink = onConsumeAdminTabDeepLink,
        )
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SoundLapaAuthenticatedShell(
    viewModel: SoundLapaViewModel,
    pendingAdminTabDeepLink: String? = null,
    onConsumeAdminTabDeepLink: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val homeState by viewModel.homeUiState.collectAsStateWithLifecycle()
    val isPlayerExpanded by viewModel.isPlayerExpanded.collectAsStateWithLifecycle()
    val artistProfile by viewModel.artistProfileState.collectAsStateWithLifecycle()
    val isInitialFeedSettled by viewModel.isInitialFeedSettled.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val app = context.applicationContext as SoundLapaApplication
    val lifecycleOwner = LocalLifecycleOwner.current
    var askedNotificationPermission by remember { mutableStateOf(false) }

    var showSettingsSheet by remember { mutableStateOf(false) }
    var showDeveloperScreen by remember { mutableStateOf(false) }
    var requestedAdminTab by remember { mutableStateOf<String?>(null) }
    var showAboutScreen by remember { mutableStateOf(false) }
    var showSocialScreen by remember { mutableStateOf(false) }
    var socialStandaloneProfileOnly by remember { mutableStateOf(false) }
    var showChangelogHistory by remember { mutableStateOf(false) }
    var showEasterEggScreen by remember { mutableStateOf(false) }
    var openedHomeCollection by remember { mutableStateOf<HomeCollectionType?>(null) }
    var lastOpenedHomeCollection by remember { mutableStateOf(HomeCollectionType.TRENDING) }
    var showImportPlaylistDialog by remember { mutableStateOf(false) }
    var isPlaylistDetailOpen by remember { mutableStateOf(false) }
    var pendingScrollToLyrics by remember { mutableStateOf(false) }
    var showBugReportDialog by remember { mutableStateOf(false) }
    var showUploadSheet by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var optionsMenuTarget by remember { mutableStateOf<TrackOptionsMenuTarget?>(null) }
    var pendingArtistPickerTrack by remember { mutableStateOf<TrackEntity?>(null) }
    var pendingRemovePlaylistTrack by remember { mutableStateOf<Pair<String, TrackEntity>?>(null) }
    var editingTrack by remember { mutableStateOf<TrackEntity?>(null) }
    var editingPlaylist by remember { mutableStateOf<PlaylistEntity?>(null) }
    var playlistPickerTrack by remember { mutableStateOf<TrackEntity?>(null) }
    var pendingDeleteTrack by remember { mutableStateOf<TrackEntity?>(null) }
    var isPlayerDragging by remember { mutableStateOf(false) }

    var isStartupReady by rememberSaveable { mutableStateOf(false) }
    var isPopulatedHomeDrawn by remember { mutableStateOf(false) }
    var isTopBannerReady by remember { mutableStateOf(false) }
    var isStartupRingCompleted by remember { mutableStateOf(false) }
    var startupProgress by remember { mutableStateOf(StartupProgressState()) }
    val startupArtworkTracker = remember { StartupArtworkTracker() }
    val latestUiState by rememberUpdatedState(state)
    val latestHomeState by rememberUpdatedState(homeState)

    LaunchedEffect(state.currentTrack?.id) {
        viewModel.clearMusicVideoForTrackChange(state.currentTrack?.id)
        val currentTrack = state.currentTrack ?: return@LaunchedEffect
        // Defer video availability probe so it never competes with audio start or initial UI frames
        delay(450L)
        viewModel.probeMusicVideoAvailability(currentTrack)
    }

    LaunchedEffect(pendingScrollToLyrics) {
        if (pendingScrollToLyrics) {
            delay(500L)
            pendingScrollToLyrics = false
        }
    }

    LaunchedEffect(isStartupReady) {
        if (isStartupReady) {
            viewModel.markStartupUiUnlocked()
            return@LaunchedEffect
        }

        val startupStartMs = SystemClock.elapsedRealtime()
        fun remainingBudgetMs(stageCapMs: Long = StartupReadinessEvaluator.MAX_STARTUP_WAIT_MS): Long {
            val elapsed = SystemClock.elapsedRealtime() - startupStartMs
            val totalRemaining = (StartupReadinessEvaluator.MAX_STARTUP_WAIT_MS - elapsed).coerceAtLeast(0L)
            return minOf(stageCapMs, totalRemaining)
        }

        // Stage 1 (10% -> 24%): Local Room DB + preferences + user profile hydration in parallel
        startupProgress = StartupProgressState(
            progress = 0.10f,
            stage = StartupBootStage.INITIALIZING,
        )
        coroutineScope {
            val localHydration = async {
                val budget = remainingBudgetMs(2500L)
                if (budget > 0L) {
                    withTimeoutOrNull(budget) {
                        viewModel.isLocalLibraryHydrated.first { it }
                    }
                }
            }
            val profileHydration = async {
                val budget = remainingBudgetMs(1600L)
                if (budget > 0L) {
                    withTimeoutOrNull(budget) {
                        viewModel.isProfileHydrated.first { it }
                    }
                }
            }
            localHydration.await()
            profileHydration.await()
        }

        // Stage 2 (24% -> 46%): Wait for full visible Home sections (Quick Picks + Recommendations + Trending)
        startupProgress = StartupProgressState(
            progress = 0.24f,
            stage = StartupBootStage.HYDRATING_FEED,
        )
        val feedBudget = remainingBudgetMs(6500L)
        if (feedBudget > 0L) {
            withTimeoutOrNull(feedBudget) {
                viewModel.isInitialFeedSettled.first { it }
            }
        }
        startupProgress = StartupProgressState(
            progress = 0.36f,
            stage = StartupBootStage.HYDRATING_FEED,
        )
        val sectionsBudget = remainingBudgetMs(5500L)
        if (sectionsBudget > 0L) {
            withTimeoutOrNull(sectionsBudget) {
                viewModel.homeUiState.first { home ->
                    StartupReadinessEvaluator.isHomeSectionsReady(
                        quickPicksCount = home.quickPickRows.size,
                        recommendedCount = home.recommendedTracks.size,
                        trendingCount = home.trendingCarousel.size,
                        filteredCount = home.filteredTracks.size,
                        isOnline = latestUiState.isOnline,
                        isInitialFeedSettled = viewModel.isInitialFeedSettled.value,
                        isRefreshingTrending = home.isRefreshingTrending,
                        isRefreshingRecommendations = home.isRefreshingRecommendations,
                        selectedFilter = home.selectedFilter,
                        isSearchActive = home.isSearchActive,
                    )
                }
            }
        }

        // Stage 3 (46% -> 76%): Pre-warm ALL visible Home & mini-player artwork using exact Coil keys/sizes
        val snapshot = latestUiState
        val homeSnapshot = latestHomeState
        val dataSaver = snapshot.settings.dataSaverEnabled
        val isOnline = snapshot.isOnline

        data class CoverWarmTarget(
            val requestData: Any,
            val sizePx: Int,
            val memoryKey: String?,
            val isOpaqueCover: Boolean = true,
        )

        val warmTargets = LinkedHashMap<String, CoverWarmTarget>()
        fun addWarmTarget(rawPath: String?, targetSizePx: Int, isOpaqueCover: Boolean = true) {
            val effectiveSize = if (dataSaver) minOf(targetSizePx, 360) else targetSizePx
            val resolved = resolveCoverImageData(
                rawPath = rawPath,
                dataSaver = dataSaver,
                useFallbackUrl = false,
            ) ?: return
            val sourceKey = resolved.toString()
            if (!isOnline && (sourceKey.startsWith("http://", true) || sourceKey.startsWith("https://", true))) {
                return
            }
            val memKey = if (effectiveSize <= 240) {
                PlaylistVisualCache.canonicalThumbMemoryKey(sourceKey, effectiveSize)
            } else {
                null
            }
            val dedupKey = "${sourceKey}|$effectiveSize"
            if (!warmTargets.containsKey(dedupKey)) {
                warmTargets[dedupKey] = CoverWarmTarget(
                    requestData = resolved,
                    sizePx = effectiveSize,
                    memoryKey = memKey,
                    isOpaqueCover = isOpaqueCover,
                )
            }
        }

        homeSnapshot.quickPickRows.flatten().take(6).forEach { addWarmTarget(it.coverArtPath, 256) }
        homeSnapshot.recommendedTracks.take(6).forEach { addWarmTarget(it.coverArtPath, 360) }
        homeSnapshot.trendingCarousel.take(6).forEach { addWarmTarget(it.coverArtPath, 360) }
        homeSnapshot.filteredTracks.take(5).forEach { addWarmTarget(it.coverArtPath, 224) }
        snapshot.currentTrack?.let { addWarmTarget(it.coverArtPath, 220) }
        snapshot.cloudSync.photoUrl?.takeIf { it.isNotBlank() }?.let { addWarmTarget(it, 128, isOpaqueCover = false) }

        val targetsList = warmTargets.values.toList()
        startupProgress = StartupProgressState(
            progress = 0.46f,
            stage = StartupBootStage.WARMING_COVERS,
            loadedCovers = 0,
            totalCovers = targetsList.size,
        )

        val prewarmBudget = remainingBudgetMs(4500L)
        if (targetsList.isNotEmpty() && prewarmBudget > 0L) {
            val imageLoader = context.imageLoader
            val counter = AtomicInteger(0)
            withTimeoutOrNull(prewarmBudget) {
                coroutineScope {
                    targetsList.map { target ->
                        async {
                            runCatching {
                                imageLoader.execute(
                                    ImageRequest.Builder(context)
                                        .data(target.requestData)
                                        .size(target.sizePx)
                                        .precision(
                                            if (target.sizePx >= 480) Precision.EXACT else Precision.INEXACT,
                                        )
                                        .apply {
                                            if (target.memoryKey != null) {
                                                memoryCacheKey(target.memoryKey)
                                            }
                                            if (target.isOpaqueCover) {
                                                bitmapConfig(android.graphics.Bitmap.Config.RGB_565)
                                            }
                                        }
                                        .allowHardware(true)
                                        .build(),
                                )
                            }
                            val done = counter.incrementAndGet()
                            val fraction = 0.46f + 0.30f * (done.toFloat() / targetsList.size.toFloat())
                            startupProgress = StartupProgressState(
                                progress = fraction.coerceIn(0.46f, 0.76f),
                                stage = StartupBootStage.WARMING_COVERS,
                                loadedCovers = done,
                                totalCovers = targetsList.size,
                            )
                        }
                    }.awaitAll()
                }
            }
        }

        // Stage 4 (76% -> 96%): Strict visual render barrier within remaining 10s budget:
        // Wait for TopBannerVideo first frame AND real populated Home draw pass AND all mounted visible AsyncImages.
        startupProgress = StartupProgressState(
            progress = 0.78f,
            stage = StartupBootStage.WARMING_COVERS,
            loadedCovers = targetsList.size,
            totalCovers = targetsList.size,
        )

        val renderGateBudget = remainingBudgetMs()
        if (renderGateBudget > 0L) {
            withTimeoutOrNull(renderGateBudget) {
                coroutineScope {
                    val waitHomeDrawn = async {
                        snapshotFlow { isPopulatedHomeDrawn }.first { it }
                    }
                    val waitBannerFirstFrame = async {
                        snapshotFlow { isTopBannerReady || latestUiState.settings.batterySaverEnabled }.first { it }
                    }
                    waitHomeDrawn.await()
                    waitBannerFirstFrame.await()
                }
            }
        }

        startupProgress = StartupProgressState(
            progress = 0.84f,
            stage = StartupBootStage.WARMING_COVERS,
            loadedCovers = startupArtworkTracker.snapshot.value.settled,
            totalCovers = maxOf(targetsList.size, startupArtworkTracker.snapshot.value.registered),
        )

        // Allow 2 real frames after populated Home draw so EVERY visible TrackCoverArtwork
        // across Quick Picks, Recommendations, Trending, and For You has registered itself.
        withFrameNanos { }
        withFrameNanos { }

        val coversRenderBudget = remainingBudgetMs()
        if (coversRenderBudget > 0L) {
            withTimeoutOrNull(coversRenderBudget) {
                startupArtworkTracker.snapshot.first { artProgress ->
                    if (artProgress.registered > 0) {
                        val ratio = artProgress.settled.toFloat() / artProgress.registered.toFloat()
                        val blended = (0.84f + 0.13f * ratio).coerceIn(0.84f, 0.97f)
                        startupProgress = StartupProgressState(
                            progress = blended,
                            stage = StartupBootStage.WARMING_COVERS,
                            loadedCovers = artProgress.settled,
                            totalCovers = artProgress.registered,
                        )
                    }
                    if (targetsList.isEmpty() && artProgress.registered == 0) {
                        true
                    } else {
                        artProgress.allSettled
                    }
                }
            }
        }

        // Stage 5 (97% -> 100%): Guarantee two fully drawn display frames with settled covers & banner
        withFrameNanos { }
        withFrameNanos { }

        startupProgress = StartupProgressState(
            progress = 1f,
            stage = StartupBootStage.READY,
            loadedCovers = maxOf(targetsList.size, startupArtworkTracker.snapshot.value.settled),
            totalCovers = maxOf(targetsList.size, startupArtworkTracker.snapshot.value.registered),
        )
        withTimeoutOrNull(450L) {
            snapshotFlow { isStartupRingCompleted }.first { it }
        }
        isStartupReady = true
        viewModel.markStartupUiUnlocked()
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { }

    fun ensureNotificationPermissionOnce() {
        if (askedNotificationPermission) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                askedNotificationPermission = true
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(state.cloudSync.canOpenAdminPanel, isStartupReady) {
        if (isStartupReady && state.cloudSync.canOpenAdminPanel) {
            ensureNotificationPermissionOnce()
        }
    }

    LaunchedEffect(pendingAdminTabDeepLink, state.cloudSync.canOpenAdminPanel) {
        if (!pendingAdminTabDeepLink.isNullOrBlank()) {
            if (state.cloudSync.canOpenAdminPanel) {
                requestedAdminTab = pendingAdminTabDeepLink
                showDeveloperScreen = true
                if (state.developerMode.isUnlocked) {
                    viewModel.refreshDeveloperDashboard()
                    viewModel.refreshAvatarModerationRequests()
                }
                onConsumeAdminTabDeepLink()
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    viewModel.onAppLifecycleChanged(isForeground = true)
                }
                Lifecycle.Event.ON_RESUME -> {
                    viewModel.syncPlaybackOnForeground()
                    viewModel.refreshConnectivity()
                    viewModel.syncAutoUploadFolderIfEnabled()
                }
                Lifecycle.Event.ON_STOP -> {
                    viewModel.onAppLifecycleChanged(isForeground = false)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val selectedTab = when {
        currentRoute?.contains("SearchRoute") == true -> SoundLapaTab.SEARCH
        currentRoute?.contains("LibraryRoute") == true -> SoundLapaTab.LIBRARY
        else -> SoundLapaTab.HOME
    }

    val appStrings = remember(state.settings.appLanguage) {
        stringsForLanguage(state.settings.appLanguage)
    }

    SoundLapaTheme(
        darkTheme = state.settings.themeMode.isDark,
        amoledTheme = state.settings.themeMode == AppThemeMode.AMOLED,
        accentColor = Color(state.settings.accentColorArgb),
    ) {
        CompositionLocalProvider(
            LocalAppStrings provides appStrings,
            LocalExplicitTrackIds provides state.explicitTrackIds,
            LocalDataSaverEnabled provides state.settings.dataSaverEnabled,
            LocalBatterySaverEnabled provides state.settings.batterySaverEnabled,
            LocalReducedMotion provides state.settings.batterySaverEnabled,
            LocalStartupArtworkTracker provides if (!isStartupReady) startupArtworkTracker else null,
            LocalOnTopBannerReady provides if (!isStartupReady) { { isTopBannerReady = true } } else null,
            LocalHapticsConfig provides HapticConfig(
                enabled = state.settings.hapticsEnabled,
                intensityPercent = state.settings.hapticIntensity,
            ),
        ) {
            val activeBan = state.cloudSync.banRecord
            if (activeBan != null && !state.cloudSync.isVerifiedDeveloper) {
                val activityContext = remember(context) { context.findActivity() ?: context }
                val credentialManager = remember(activityContext) { CredentialManager.create(activityContext) }
                BannedAccountScreen(
                    banRecord = activeBan,
                    accountEmail = state.cloudSync.email,
                    onSignOut = {
                        app.appScope.launch {
                            app.preferences.setGuestMode(false)
                            app.preferences.setAvatarModerationBlocked(false)
                            app.preferences.setCustomProfile(null, null, null)
                        }
                        if (!state.cloudSync.isGuest) {
                            GoogleAuthManager.signOut(
                                credentialManager = credentialManager,
                                scope = app.appScope,
                            )
                        }
                    },
                )
                return@CompositionLocalProvider
            }

            val haptics = rememberSoundLapaHaptics()

            fun handleOpenTrackArtist(track: TrackEntity) {
                val artists = splitArtistCredits(track.artist)
                if (artists.size > 1) {
                    pendingArtistPickerTrack = track
                } else {
                    viewModel.setPlayerExpanded(false)
                    viewModel.openArtistProfile(artists.firstOrNull() ?: track.artist, track)
                }
            }

            fun shareTrackExternal(track: TrackEntity) {
                val shareText = buildString {
                    append("${track.artist} — ${track.title}")
                    val link = track.sourceUri?.takeIf { it.startsWith("http") }
                    if (link != null) {
                        append("\n")
                        append(link)
                    }
                }
                runCatching {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "${track.artist} — ${track.title}")
                        putExtra(Intent.EXTRA_TEXT, shareText)
                    }
                    context.startActivity(
                        Intent.createChooser(intent, appStrings.shareTrackChooserTitle),
                    )
                }
            }

            fun navigateToTab(tab: SoundLapaTab, playHaptic: Boolean = true) {
                if (playHaptic) {
                    haptics.tick()
                }
                if (artistProfile.isVisible) {
                    viewModel.closeArtistProfile()
                }
                if (openedHomeCollection != null) {
                    openedHomeCollection = null
                }
                if (showSocialScreen) {
                    viewModel.clearInspectedPublicProfile()
                    showSocialScreen = false
                }
                if (showChangelogHistory) {
                    showChangelogHistory = false
                }
                val route: Any = when (tab) {
                    SoundLapaTab.HOME -> HomeRoute
                    SoundLapaTab.SEARCH -> SearchRoute
                    SoundLapaTab.LIBRARY -> LibraryRoute
                }
                navController.navigate(route) {
                    popUpTo(HomeRoute) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            }

            fun openDownloadedTracksOffline() {
                viewModel.setPlayerExpanded(false)
                openedHomeCollection = null
                showDeveloperScreen = false
                showSettingsSheet = false
                showAboutScreen = false
                showSocialScreen = false
                showChangelogHistory = false
                viewModel.requestOpenDownloadedTracksSection()
                navigateToTab(SoundLapaTab.LIBRARY)
            }

            val playerTransition = remember { MutableTransitionState(false) }
            playerTransition.targetState = isPlayerExpanded && state.currentTrack != null
            val settingsTransition = remember { MutableTransitionState(false) }
            settingsTransition.targetState = showSettingsSheet
            val developerTransition = remember { MutableTransitionState(false) }
            developerTransition.targetState = showDeveloperScreen
            val aboutTransition = remember { MutableTransitionState(false) }
            aboutTransition.targetState = showAboutScreen
            val socialTransition = remember { MutableTransitionState(false) }
            socialTransition.targetState = showSocialScreen
            val changelogTransition = remember { MutableTransitionState(false) }
            changelogTransition.targetState = showChangelogHistory

            val easterEggTransition = remember { MutableTransitionState(false) }
            easterEggTransition.targetState = showEasterEggScreen

            val changelogCovered = false
            val socialCovered =
                (changelogTransition.currentState && changelogTransition.targetState && changelogTransition.isIdle)
            val aboutCovered = socialCovered ||
                (socialTransition.currentState && socialTransition.targetState && socialTransition.isIdle)
            val developerCovered = aboutCovered ||
                (aboutTransition.currentState && aboutTransition.targetState && aboutTransition.isIdle)
            val settingsCovered = developerCovered ||
                (developerTransition.currentState && developerTransition.targetState && developerTransition.isIdle)
            val playerCovered = settingsCovered ||
                (settingsTransition.currentState && settingsTransition.targetState && settingsTransition.isIdle)
            val overlayCovered =
                (settingsTransition.currentState && settingsTransition.targetState && settingsTransition.isIdle) ||
                    (developerTransition.currentState && developerTransition.targetState && developerTransition.isIdle) ||
                    (aboutTransition.currentState && aboutTransition.targetState && aboutTransition.isIdle) ||
                    (socialTransition.currentState && socialTransition.targetState && socialTransition.isIdle) ||
                    (changelogTransition.currentState && changelogTransition.targetState && changelogTransition.isIdle) ||
                    (easterEggTransition.currentState && easterEggTransition.targetState && easterEggTransition.isIdle)

            val currentNavigateToTab by rememberUpdatedState<(SoundLapaTab) -> Unit> { tab ->
                navigateToTab(tab, playHaptic = false)
            }
            val stableOnSelectTab = remember { { tab: SoundLapaTab -> currentNavigateToTab(tab) } }

            val coverAccentTarget = state.currentTrack?.let { Color(it.accentColorHex) } ?: MaterialTheme.colorScheme.primary
            val isDarkShell = MaterialTheme.colorScheme.background.luminance() < 0.5f
            val isAmoledShell = LocalIsAmoledTheme.current

            val density = LocalDensity.current
            var isSharedPlayerMorphing by remember { mutableStateOf(false) }
            var bottomNavHeightPx by remember { mutableIntStateOf(0) }
            var railWidthPx by remember { mutableIntStateOf(0) }
            var useRailLayout by remember { mutableStateOf(false) }
            val isPlayerMorphing = isSharedPlayerMorphing ||
                playerTransition.currentState != playerTransition.targetState
            val isMainScreenCovered = overlayCovered ||
                (!isPlayerDragging && !isPlayerMorphing && playerTransition.currentState && playerTransition.targetState && playerTransition.isIdle)

            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
                contentColor = MaterialTheme.colorScheme.onBackground,
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    ShellCoverAccentBackdrop(
                        targetColor = coverAccentTarget,
                        isDark = isDarkShell,
                        visible = !isPlaylistDetailOpen && !isMainScreenCovered && !isAmoledShell,
                    )
                CompositionLocalProvider(LocalIsMainUiVisible provides !isMainScreenCovered) {
                BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        if (!isMainScreenCovered) {
                            drawContent()
                        }
                    },
            ) {
                val useRail = maxWidth >= 700.dp
                LaunchedEffect(useRail) {
                    useRailLayout = useRail
                    if (useRail) {
                        bottomNavHeightPx = 0
                    } else {
                        railWidthPx = 0
                    }
                }
                val bottomOverlaySpace = if (useRail) 108.dp else 178.dp

                Row(modifier = Modifier.fillMaxSize()) {
                    if (useRail) {
                        LiquidNavigationRail(
                            selectedTab = selectedTab,
                            onSelectTab = stableOnSelectTab,
                            modifier = Modifier
                                .fillMaxHeight()
                                .windowInsetsPadding(WindowInsets.statusBars)
                                .onSizeChanged { railWidthPx = it.width },
                        )
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            val showTopBar = !artistProfile.isVisible &&
                                openedHomeCollection == null &&
                                !isPlaylistDetailOpen &&
                                !showSocialScreen &&
                                !showChangelogHistory
                            AnimatedVisibility(
                                visible = showTopBar,
                                enter = fadeIn(animationSpec = tween(200)) + expandVertically(animationSpec = tween(220)),
                                exit = fadeOut(animationSpec = tween(180)) + shrinkVertically(animationSpec = tween(220)),
                            ) {
                                SystemUtilityTopBar(
                                    onBugReportClick = {
                                        haptics.tick()
                                        viewModel.clearBugReportStatus()
                                        showBugReportDialog = true
                                    },
                                    onAboutClick = {
                                        haptics.tick()
                                        showAboutScreen = true
                                    },
                                    onSettingsClick = {
                                        haptics.tick()
                                        viewModel.refreshCacheSize()
                                        showSettingsSheet = true
                                    },
                                    onFriendsClick = {
                                        haptics.tick()
                                        socialStandaloneProfileOnly = false
                                        viewModel.clearInspectedPublicProfile()
                                        viewModel.loadFriends()
                                        showSocialScreen = true
                                    },
                                )
                            }
                            if (!showTopBar && !isPlaylistDetailOpen) {
                                Spacer(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .windowInsetsPadding(WindowInsets.statusBars),
                                )
                            }

                            AnimatedVisibility(visible = !state.isOnline) {
                                OfflineNetworkErrorBanner(
                                    offlineTracksCount = state.offlineTracksCount,
                                    onGoToDownloadedTracks = ::openDownloadedTracksOffline,
                                )
                            }

                            NavHost(
                                navController = navController,
                                startDestination = HomeRoute,
                                modifier = Modifier.weight(1f),
                                enterTransition = {
                                    val from = tabIndexForRoute(initialState.destination.route)
                                    val to = tabIndexForRoute(targetState.destination.route)
                                    val dir = if (to >= from) 1 else -1
                                    slideInHorizontally(
                                        animationSpec = tween(290, easing = SilkyEaseOut),
                                    ) { fullWidth -> dir * fullWidth } +
                                        fadeIn(animationSpec = tween(210, easing = FastOutSlowInEasing))
                                },
                                exitTransition = {
                                    val from = tabIndexForRoute(initialState.destination.route)
                                    val to = tabIndexForRoute(targetState.destination.route)
                                    val dir = if (to >= from) 1 else -1
                                    slideOutHorizontally(
                                        animationSpec = tween(290, easing = SilkyEaseOut),
                                    ) { fullWidth -> -dir * (fullWidth / 3) } +
                                        fadeOut(animationSpec = tween(170, easing = FastOutSlowInEasing))
                                },
                                popEnterTransition = {
                                    val from = tabIndexForRoute(initialState.destination.route)
                                    val to = tabIndexForRoute(targetState.destination.route)
                                    val dir = if (to >= from) 1 else -1
                                    slideInHorizontally(
                                        animationSpec = tween(290, easing = SilkyEaseOut),
                                    ) { fullWidth -> dir * fullWidth } +
                                        fadeIn(animationSpec = tween(210, easing = FastOutSlowInEasing))
                                },
                                popExitTransition = {
                                    val from = tabIndexForRoute(initialState.destination.route)
                                    val to = tabIndexForRoute(targetState.destination.route)
                                    val dir = if (to >= from) 1 else -1
                                    slideOutHorizontally(
                                        animationSpec = tween(290, easing = SilkyEaseOut),
                                    ) { fullWidth -> -dir * (fullWidth / 3) } +
                                        fadeOut(animationSpec = tween(170, easing = FastOutSlowInEasing))
                                },
                            ) {
                                composable<HomeRoute> {
                                    val quickPicksQueue = remember(homeState.quickPickRows) {
                                        homeState.quickPickRows.flatten()
                                    }
                                    StreamScreen(
                                        state = homeState,
                                        availableFilters = viewModel.availableFilters,
                                        onSelectFilter = viewModel::selectFilter,
                                        onSearchQueryChange = viewModel::updateSearchQuery,
                                        onCloseSearch = viewModel::toggleSearch,
                                        onRefreshHome = viewModel::refreshHomeFeed,
                                        onPlayTrack = { track ->
                                            ensureNotificationPermissionOnce()
                                            viewModel.playOrToggleTrack(
                                                track = track,
                                                contextTitle = appStrings.v34.playbackContextHome,
                                            )
                                        },
                                        onPlayQuickPickTrack = { track ->
                                            ensureNotificationPermissionOnce()
                                            viewModel.playOrToggleTrack(
                                                track = track,
                                                customQueue = quickPicksQueue,
                                                contextTitle = appStrings.quickPicks,
                                            )
                                        },
                                        onPlayTrendingTrack = { track ->
                                            ensureNotificationPermissionOnce()
                                            viewModel.playOrToggleTrack(
                                                track = track,
                                                customQueue = homeState.trendingCarousel,
                                                contextTitle = appStrings.trending,
                                            )
                                        },
                                        onPlayRecommendedTrack = { track ->
                                            ensureNotificationPermissionOnce()
                                            viewModel.playOrToggleTrack(
                                                track = track,
                                                customQueue = homeState.recommendedTracks,
                                                contextTitle = appStrings.recommendedForYou,
                                            )
                                        },
                                        onOpenTrendingAll = {
                                            lastOpenedHomeCollection = HomeCollectionType.TRENDING
                                            openedHomeCollection = HomeCollectionType.TRENDING
                                        },
                                        onOpenRecommendedAll = {
                                            lastOpenedHomeCollection = HomeCollectionType.RECOMMENDED
                                            openedHomeCollection = HomeCollectionType.RECOMMENDED
                                        },
                                        onToggleLike = viewModel::toggleLike,
                                        onOpenTrackOptions = { optionsMenuTarget = TrackOptionsMenuTarget(it) },
                                        bottomContentPadding = bottomOverlaySpace,
                                        isInitialFeedSettled = isInitialFeedSettled,
                                        onPopulatedContentLaidOut = {
                                            isPopulatedHomeDrawn = true
                                        },
                                    )
                                }

                                composable<SearchRoute> {
                                    SearchScreen(
                                        state = state,
                                        onQueryChange = { viewModel.updateSearchQuery(it) },
                                        onSubmitSearch = { submitted ->
                                            if (isEasterEggSearchQuery(submitted)) {
                                                showEasterEggScreen = true
                                            } else {
                                                viewModel.submitSearchQuery(submitted)
                                            }
                                        },
                                        onClearQuery = { viewModel.updateSearchQuery("") },
                                        onRemoveHistoryItem = viewModel::removeSearchHistoryItem,
                                        onClearHistory = viewModel::clearSearchHistory,
                                        onPlayTrack = { track, results ->
                                            ensureNotificationPermissionOnce()
                                            viewModel.saveCurrentSearchToHistory()
                                            viewModel.playOrToggleTrack(
                                                track = track,
                                                customQueue = results,
                                                contextTitle = appStrings.v34.playbackContextSearch,
                                            )
                                        },
                                        onToggleLike = viewModel::toggleLike,
                                        onOpenTrackOptions = { optionsMenuTarget = TrackOptionsMenuTarget(it) },
                                        onOpenArtistProfile = { profile ->
                                            viewModel.saveCurrentSearchToHistory()
                                            viewModel.openArtistProfile(
                                                artistName = profile.name,
                                                seedTrack = profile.seedTrack,
                                                spotifyId = profile.spotifyId,
                                                soundCloudUrl = profile.soundCloudUrl,
                                            )
                                        },
                                        bottomContentPadding = bottomOverlaySpace,
                                    )
                                }

                                composable<LibraryRoute> {
                                    val requestedLibrarySection by viewModel.requestedLibrarySection.collectAsStateWithLifecycle()
                                    val statsBackupState by viewModel.statsBackupState.collectAsStateWithLifecycle()
                                    LibraryScreen(
                                        state = state,
                                        requestedSection = requestedLibrarySection,
                                        onConsumeRequestedSection = viewModel::consumeRequestedLibrarySection,
                                        onCreatePlaylist = { name, desc, coverUri ->
                                            viewModel.createPlaylist(name = name, description = desc, coverUri = coverUri)
                                        },
                                        onEditPlaylist = { playlist ->
                                            editingPlaylist = playlist
                                        },
                                        onDeletePlaylist = viewModel::deletePlaylist,
                                        onTogglePinPlaylist = viewModel::togglePlaylistPinned,
                                        onChangePlaylistSortMode = viewModel::updatePlaylistSortMode,
                                        onPlayPlaylist = { pl ->
                                            ensureNotificationPermissionOnce()
                                            viewModel.playPlaylist(pl)
                                        },
                                        onPlayPlaylistShuffle = { pl ->
                                            ensureNotificationPermissionOnce()
                                            viewModel.playPlaylist(pl, shuffled = true)
                                        },
                                        onPlayTrack = { track, queue, contextTitle ->
                                            ensureNotificationPermissionOnce()
                                            viewModel.playOrToggleTrack(
                                                track = track,
                                                customQueue = queue,
                                                contextTitle = contextTitle,
                                            )
                                        },
                                        onToggleLike = viewModel::toggleLike,
                                        onOpenTrackOptions = { optionsMenuTarget = TrackOptionsMenuTarget(it) },
                                        onOpenPlaylistTrackOptions = { track, playlistId, canMoveUp, canMoveDown ->
                                            optionsMenuTarget = TrackOptionsMenuTarget(
                                                track = track,
                                                playlistId = playlistId,
                                                canMoveUp = canMoveUp,
                                                canMoveDown = canMoveDown,
                                            )
                                        },
                                        onOpenUploadSheet = { showUploadSheet = true },
                                        onOpenImportPlaylistDialog = {
                                            viewModel.clearImportStatus()
                                            showImportPlaylistDialog = true
                                        },
                                        onOpenSubscribedArtist = { sub ->
                                            viewModel.openArtistProfile(
                                                artistName = sub.artistName,
                                                spotifyId = sub.spotifyArtistId,
                                                soundCloudUrl = sub.soundCloudUrl,
                                            )
                                        },
                                        onToggleUnsubscribeArtist = { sub ->
                                            viewModel.toggleArtistSubscription(
                                                artistName = sub.artistName,
                                                avatarUrl = sub.avatarUrl,
                                                soundCloudUrl = sub.soundCloudUrl,
                                                spotifyArtistId = sub.spotifyArtistId,
                                            )
                                        },
                                        onPlaylistDetailOpenChanged = { isPlaylistDetailOpen = it },
                                        statsBackupState = statsBackupState,
                                        onRestoreStatsFromUri = viewModel::restoreListeningStatsFromUri,
                                        onClearStatsRestoreStatus = viewModel::clearStatsRestoreStatus,
                                        bottomContentPadding = bottomOverlaySpace,
                                    )
                                }
                            }
                        }

                        androidx.compose.animation.AnimatedVisibility(
                            visible = artistProfile.isVisible,
                            enter = slideInHorizontally(
                                initialOffsetX = { it },
                                animationSpec = SoundLapMotion.spatialGentle(),
                            ) + fadeIn(animationSpec = SoundLapMotion.effectsFast()),
                            exit = slideOutHorizontally(
                                targetOffsetX = { it },
                                animationSpec = SoundLapMotion.spatialFast(),
                            ) + fadeOut(animationSpec = SoundLapMotion.effectsFast()),
                        ) {
                            val isSubscribed = remember(state.subscribedArtists, artistProfile.artistName) {
                                state.subscribedArtists.any {
                                    it.artistName.equals(artistProfile.artistName, ignoreCase = true)
                                }
                            }
                            ArtistProfileScreen(
                                state = artistProfile,
                                currentTrackId = state.playback.currentTrackId,
                                isPlaying = state.playback.isPlaying,
                                bottomContentPadding = bottomOverlaySpace,
                                isSubscribed = isSubscribed,
                                onToggleSubscribe = {
                                    viewModel.toggleArtistSubscription(
                                        artistName = artistProfile.artistName,
                                        avatarUrl = artistProfile.avatarUrl,
                                    )
                                },
                                onClose = viewModel::closeArtistProfile,
                                onPlayAll = {
                                    ensureNotificationPermissionOnce()
                                    viewModel.playArtistTracks(shuffled = false)
                                },
                                onShufflePlay = {
                                    ensureNotificationPermissionOnce()
                                    viewModel.playArtistTracks(shuffled = true)
                                },
                                onPlayTrack = { track, queue ->
                                    ensureNotificationPermissionOnce()
                                    viewModel.playOrToggleTrack(
                                        track = track,
                                        customQueue = queue,
                                        contextTitle = artistProfile.selectedAlbum?.title ?: artistProfile.artistName,
                                    )
                                },
                                onToggleLike = viewModel::toggleLike,
                                onOpenTrackOptions = { optionsMenuTarget = TrackOptionsMenuTarget(it) },
                                onOpenAlbum = viewModel::openArtistAlbum,
                                onCloseAlbum = viewModel::closeArtistAlbum,
                                onPlayAlbum = { albumTracks, startTrack ->
                                    ensureNotificationPermissionOnce()
                                    viewModel.playAlbumTracks(
                                        tracks = albumTracks,
                                        startTrack = startTrack,
                                        albumTitle = artistProfile.selectedAlbum?.title,
                                    )
                                },
                            )
                        }

                        androidx.compose.animation.AnimatedVisibility(
                            visible = openedHomeCollection != null && !artistProfile.isVisible,
                            enter = slideInHorizontally(
                                initialOffsetX = { it },
                                animationSpec = SoundLapMotion.spatialGentle(),
                            ) + fadeIn(animationSpec = SoundLapMotion.effectsFast()),
                            exit = slideOutHorizontally(
                                targetOffsetX = { it },
                                animationSpec = SoundLapMotion.spatialFast(),
                            ) + fadeOut(animationSpec = SoundLapMotion.effectsFast()),
                        ) {
                            val activeType = openedHomeCollection ?: lastOpenedHomeCollection
                            val collectionTracks = when (activeType) {
                                HomeCollectionType.TRENDING ->
                                    homeState.trendingAllTracks.ifEmpty { homeState.trendingCarousel }
                                HomeCollectionType.RECOMMENDED ->
                                    homeState.recommendedAllTracks.ifEmpty { homeState.recommendedTracks }
                            }
                            val collectionTitle = when (activeType) {
                                HomeCollectionType.TRENDING -> appStrings.trending
                                HomeCollectionType.RECOMMENDED -> appStrings.recommendedForYou
                            }
                            CollectionFeedScreen(
                                collectionType = activeType,
                                tracks = collectionTracks,
                                currentTrackId = state.playback.currentTrackId,
                                isPlaying = state.playback.isPlaying,
                                bottomContentPadding = bottomOverlaySpace,
                                onBack = { openedHomeCollection = null },
                                onPlayAll = {
                                    val first = collectionTracks.firstOrNull() ?: return@CollectionFeedScreen
                                    ensureNotificationPermissionOnce()
                                    viewModel.playOrToggleTrack(
                                        track = first,
                                        customQueue = collectionTracks,
                                        contextTitle = collectionTitle,
                                    )
                                },
                                onShufflePlay = {
                                    if (collectionTracks.isEmpty()) return@CollectionFeedScreen
                                    val shuffled = collectionTracks.shuffled()
                                    ensureNotificationPermissionOnce()
                                    viewModel.playOrToggleTrack(
                                        track = shuffled.first(),
                                        customQueue = shuffled,
                                        contextTitle = collectionTitle,
                                    )
                                },
                                onPlayTrack = { track ->
                                    ensureNotificationPermissionOnce()
                                    viewModel.playOrToggleTrack(
                                        track = track,
                                        customQueue = collectionTracks,
                                        contextTitle = collectionTitle,
                                    )
                                },
                                onToggleLike = viewModel::toggleLike,
                                onOpenTrackOptions = { optionsMenuTarget = TrackOptionsMenuTarget(it) },
                            )
                        }

                        if (!useRail) {
                            LiquidBottomNavBar(
                                selectedTab = selectedTab,
                                onSelectTab = stableOnSelectTab,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .onSizeChanged { bottomNavHeightPx = it.height },
                            )
                        }
                    }
                }
            }
                }

            // Isolated SharedTransitionLayout ONLY for FloatingMiniPlayer <-> NowPlayingSheet
            // so NavHost & all LazyColumns stay outside LookaheadScope (eliminates 2x layout passes).
            SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
                val sharedActive = this@SharedTransitionLayout.isTransitionActive
                LaunchedEffect(sharedActive) {
                    isSharedPlayerMorphing = sharedActive
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    val miniStartPad = with(density) { railWidthPx.toDp() }
                    val miniBottomPad = if (useRailLayout) {
                        14.dp
                    } else {
                        with(density) { bottomNavHeightPx.toDp() } + 4.dp
                    }
                    AnimatedVisibility(
                        visible = !playerTransition.targetState && !isMainScreenCovered && state.currentTrack != null,
                        enter = slideInVertically(
                            initialOffsetY = { it / 2 },
                            animationSpec = SoundLapMotion.spatialDefault(),
                        ) + fadeIn(animationSpec = SoundLapMotion.effectsFast()),
                        exit = slideOutVertically(
                            targetOffsetY = { it / 2 },
                            animationSpec = SoundLapMotion.spatialFast(),
                        ) + fadeOut(animationSpec = SoundLapMotion.effectsFast()),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(start = miniStartPad, bottom = miniBottomPad),
                    ) {
                        FloatingMiniPlayer(
                            track = state.currentTrack,
                            isPlaying = state.playback.isPlaying,
                            positionFlow = viewModel.playbackPositionMs,
                            durationMs = state.playback.durationMs.takeIf { it > 0L }
                                ?: state.currentTrack?.durationMs ?: 0L,
                            onPrevious = {
                                haptics.tap()
                                viewModel.playbackController.skipPrevious()
                            },
                            onTogglePlayPause = {
                                haptics.tap()
                                ensureNotificationPermissionOnce()
                                val current = state.currentTrack
                                if (current != null &&
                                    (state.playback.currentTrackId == null ||
                                        !viewModel.playbackController.isTrackActiveInController(current.id))
                                ) {
                                    viewModel.playOrToggleTrack(current)
                                } else {
                                    viewModel.playbackController.togglePlayPause(current)
                                }
                            },
                            onNext = {
                                haptics.tap()
                                viewModel.playbackController.skipNext()
                            },
                            onExpand = {
                                haptics.tick()
                                viewModel.setPlayerExpanded(true)
                            },
                            sharedTransitionScope = this@SharedTransitionLayout,
                            animatedVisibilityScope = this@AnimatedVisibility,
                        )
                    }

            // Full-Screen Now Playing Sheet with continuous shared transition morph
            AnimatedVisibility(
                visibleState = playerTransition,
                enter = fadeIn(animationSpec = tween(220)),
                exit = fadeOut(animationSpec = tween(190)),
            ) {
                CompositionLocalProvider(LocalIsMainUiVisible provides !playerCovered) {
                val lyricsState by viewModel.lyricsState.collectAsStateWithLifecycle()
                val musicVideoState by viewModel.musicVideoState.collectAsStateWithLifecycle()
                val queueTracks by viewModel.playbackController.queueTracks.collectAsStateWithLifecycle()
                state.currentTrack?.let { track ->
                    val isInPlaylist = remember(state.playlists, track.id) {
                        state.playlists.any { pl ->
                            pl.tracks.any { it.id == track.id }
                        }
                    }
                    val activeQueue = remember(queueTracks, state.tracks) {
                        queueTracks.ifEmpty { state.tracks }
                    }
                    val nextTrack = remember(activeQueue, track.id) {
                        val idx = activeQueue.indexOfFirst { it.id == track.id }
                        if (idx >= 0 && idx + 1 < activeQueue.size) activeQueue[idx + 1] else null
                    }
                    NowPlayingSheet(
                        track = track,
                        playback = state.playback,
                        positionFlow = viewModel.playbackPositionMs,
                        isInPlaylist = isInPlaylist,
                        nextTrack = nextTrack,
                        queueCount = activeQueue.size,
                        lyricsState = lyricsState,
                        musicVideoState = musicVideoState,
                        initialScrollToLyrics = pendingScrollToLyrics,
                        onLoadLyrics = { viewModel.loadLyricsForTrack(track) },
                        onProbeMusicVideo = { viewModel.probeMusicVideoAvailability(track) },
                        onSeekToMs = { ms -> viewModel.playbackController.seekTo(ms) },
                        onToggleMusicVideoMode = { enable -> viewModel.toggleMusicVideoMode(track, enable) },
                        onToggleClipAudio = viewModel::toggleClipAudio,
                        onCollapse = {
                            isPlayerDragging = false
                            pendingScrollToLyrics = false
                            viewModel.toggleClipAudio(false)
                            viewModel.setPlayerExpanded(false)
                        },
                        onDragStateChange = { isPlayerDragging = it },
                        onTogglePlayPause = {
                            ensureNotificationPermissionOnce()
                            if (state.playback.currentTrackId == null ||
                                !viewModel.playbackController.isTrackActiveInController(track.id)
                            ) {
                                viewModel.playOrToggleTrack(track)
                            } else {
                                viewModel.playbackController.togglePlayPause(track)
                            }
                        },
                        onPrevious = viewModel.playbackController::skipPrevious,
                        onNext = viewModel.playbackController::skipNext,
                        onSeekFraction = { fraction ->
                            viewModel.playbackController.seekToFraction(fraction, track)
                        },
                        onToggleShuffle = viewModel.playbackController::toggleShuffle,
                        onCycleRepeat = viewModel.playbackController::cycleRepeatMode,
                        onToggleLike = { viewModel.toggleLike(track) },
                        onOpenTrackOptions = { optionsMenuTarget = TrackOptionsMenuTarget(track) },
                        onAddToPlaylist = { playlistPickerTrack = track },
                        onOpenQueue = { showQueueSheet = true },
                        onShareTrack = { shareTrackExternal(track) },
                        onOpenArtistProfile = { handleOpenTrackArtist(track) },
                        sharedTransitionScope = this@SharedTransitionLayout,
                        animatedVisibilityScope = this@AnimatedVisibility,
                        modifier = Modifier.drawWithContent {
                            if (!playerCovered) drawContent()
                        },
                    )
                }
                }
            }
                }
            }

            // Full-Screen Settings Page with Material Expressive spring slide
            AnimatedVisibility(
                visibleState = settingsTransition,
                enter = slideInHorizontally(
                    initialOffsetX = { it },
                    animationSpec = SoundLapMotion.spatialGentle(),
                ) + fadeIn(animationSpec = SoundLapMotion.effectsFast()),
                exit = slideOutHorizontally(
                    targetOffsetX = { it },
                    animationSpec = SoundLapMotion.spatialFast(),
                ) + fadeOut(animationSpec = SoundLapMotion.effectsFast()),
            ) {
                val statsBackupState by viewModel.statsBackupState.collectAsStateWithLifecycle()
                val appPrefs = app.preferences
                val activityContext = remember(context) { context.findActivity() ?: context }
                val credentialManager = remember(activityContext) { CredentialManager.create(activityContext) }
                var isSigningInGoogleFromGuest by remember { mutableStateOf(false) }
                var guestGoogleSignInError by remember { mutableStateOf<String?>(null) }
                SettingsScreen(
                    state = state,
                    modifier = Modifier.drawWithContent {
                        if (!settingsCovered) drawContent()
                    },
                    onClose = {
                        viewModel.clearProfileStatusMessage()
                        viewModel.clearCacheMessage()
                        viewModel.clearImportStatus()
                        guestGoogleSignInError = null
                        isSigningInGoogleFromGuest = false
                        showSettingsSheet = false
                    },
                    onSelectLanguage = viewModel::setAppLanguage,
                    onSelectAccentColor = viewModel::setAccentColorArgb,
                    onToggleDarkTheme = viewModel::setDarkLiquidGlass,
                    onSelectThemeMode = viewModel::setThemeMode,
                    onToggleSmoothTransition = viewModel::setSmoothTransitionEnabled,
                    onChangeSmoothTransitionDuration = viewModel::setSmoothTransitionDurationSec,
                    onToggleHaptics = viewModel::setHapticsEnabled,
                    onChangeHapticIntensity = viewModel::setHapticIntensity,
                    onToggleAutoUpload = viewModel::setAutoUploadEnabled,
                    onToggleDataSaver = viewModel::setDataSaverEnabled,
                    onToggleBatterySaver = viewModel::setBatterySaverEnabled,
                    onChangeAudioFocusMode = viewModel::setAudioFocusMode,
                    onClearCache = viewModel::clearAppCache,
                    onImportFromInput = viewModel::importExternalPlaylistFromInput,
                    onImportFromFile = viewModel::importExternalPlaylistFromFile,
                    onSetAutoUploadFolder = viewModel::setAutoUploadFolder,
                    onClearAutoUploadFolder = viewModel::clearAutoUploadFolder,
                    onSyncCloudNow = viewModel::syncCloudLibraryNow,
                    onSignOutGoogle = {
                        showDeveloperScreen = false
                        showSettingsSheet = false
                        showSocialScreen = false
                        socialStandaloneProfileOnly = false
                        app.appScope.launch {
                            appPrefs.setGuestMode(false)
                            appPrefs.setAvatarModerationBlocked(false)
                            appPrefs.setCustomProfile(null, null, null)
                        }
                        if (!state.cloudSync.isGuest) {
                            GoogleAuthManager.signOut(
                                credentialManager = credentialManager,
                                scope = app.appScope,
                            )
                        }
                    },
                    onSignInGoogleFromGuest = {
                        if (!isSigningInGoogleFromGuest) {
                            isSigningInGoogleFromGuest = true
                            guestGoogleSignInError = null
                            GoogleAuthManager.onGoogleSignInClicked(
                                context = activityContext,
                                credentialManager = credentialManager,
                                onAuthSuccess = {
                                    app.appScope.launch {
                                        appPrefs.setGuestMode(false)
                                    }
                                    GoogleAuthManager.refreshCurrentUser()
                                    isSigningInGoogleFromGuest = false
                                    guestGoogleSignInError = null
                                    showDeveloperScreen = false
                                    showSettingsSheet = false
                                    showSocialScreen = false
                                    socialStandaloneProfileOnly = false
                                },
                                onAuthError = { msg ->
                                    isSigningInGoogleFromGuest = false
                                    guestGoogleSignInError = msg
                                },
                                scope = app.appScope,
                                onAuthCancelled = {
                                    isSigningInGoogleFromGuest = false
                                },
                            )
                        }
                    },
                    isSigningInGoogleFromGuest = isSigningInGoogleFromGuest,
                    guestGoogleSignInError = guestGoogleSignInError,
                    onUpdateProfile = viewModel::updateAccountProfile,
                    onCancelOwnAvatarRequest = viewModel::cancelOwnAvatarModerationRequest,
                    onClearProfileStatus = viewModel::clearProfileStatusMessage,
                    onOpenFriendsScreen = {
                        socialStandaloneProfileOnly = false
                        viewModel.clearInspectedPublicProfile()
                        viewModel.loadFriends()
                        showSocialScreen = true
                    },
                    onOpenDeveloperScreen = {
                        if (state.developerMode.isUnlocked) {
                            viewModel.refreshDeveloperDashboard()
                            viewModel.refreshLocalCacheStats()
                        }
                        showDeveloperScreen = true
                    },
                    statsBackupState = statsBackupState,
                    onRestoreStatsFromUri = viewModel::restoreListeningStatsFromUri,
                    onClearStatsRestoreStatus = viewModel::clearStatsRestoreStatus,
                )
            }

            // Dedicated Full-Screen Developer & Admins Page (Biometrics + Users + Moderators + Reports + Storage)
            AnimatedVisibility(
                visibleState = developerTransition,
                enter = slideInHorizontally(
                    initialOffsetX = { it },
                    animationSpec = SoundLapMotion.spatialGentle(),
                ) + fadeIn(animationSpec = SoundLapMotion.effectsFast()),
                exit = slideOutHorizontally(
                    targetOffsetX = { it },
                    animationSpec = SoundLapMotion.spatialFast(),
                ) + fadeOut(animationSpec = SoundLapMotion.effectsFast()),
            ) {
                DeveloperScreen(
                    state = state,
                    initialTab = requestedAdminTab,
                    onConsumeInitialTab = {
                        requestedAdminTab = null
                        onConsumeAdminTabDeepLink()
                    },
                    onClose = { showDeveloperScreen = false },
                    onUnlockDeveloper = viewModel::unlockDeveloperAreaWithBiometrics,
                    onUnlockModerators = viewModel::unlockModeratorAreaWithBiometrics,
                    onLock = viewModel::lockDeveloperSection,
                    onRefreshDashboard = viewModel::refreshDeveloperDashboard,
                    onRefreshUsers = viewModel::refreshDeveloperUsers,
                    onRefreshAvatarRequests = viewModel::refreshAvatarModerationRequests,
                    onApproveAvatarRequest = viewModel::approveAvatarModerationRequest,
                    onRejectAvatarRequest = viewModel::rejectAvatarModerationRequest,
                    onSelectUser = viewModel::inspectDeveloperUser,
                    onCloseUserDetails = viewModel::closeDeveloperUserDetails,
                    onPlayUserTrack = { overview ->
                        ensureNotificationPermissionOnce()
                        viewModel.playDeveloperUserCurrentTrack(overview)
                    },
                    onBanUser = viewModel::banDeveloperUser,
                    onUnbanUser = viewModel::unbanDeveloperUser,
                    onDeleteUserFromServer = viewModel::deleteDeveloperUserFromServer,
                    onClearUserActionMessage = viewModel::clearDeveloperUserActionMessage,
                    onUpdateReportStatus = viewModel::updateDeveloperBugReportStatus,
                    onDeleteReport = viewModel::deleteDeveloperBugReport,
                    onRefreshLocalCacheStats = viewModel::refreshLocalCacheStats,
                    onClearAudioPrefetchCache = viewModel::clearAudioPrefetchCacheOnly,
                    onClearImageCoverCache = viewModel::clearImageCoverCacheOnly,
                    onClearAllLocalCaches = viewModel::clearAllLocalCachesFromDev,
                )
            }

            // Full-Screen About App Page with Material Expressive spring slide
            AnimatedVisibility(
                visibleState = aboutTransition,
                enter = slideInHorizontally(
                    initialOffsetX = { it },
                    animationSpec = SoundLapMotion.spatialGentle(),
                ) + fadeIn(animationSpec = SoundLapMotion.effectsFast()),
                exit = slideOutHorizontally(
                    targetOffsetX = { it },
                    animationSpec = SoundLapMotion.spatialFast(),
                ) + fadeOut(animationSpec = SoundLapMotion.effectsFast()),
            ) {
                AboutScreen(
                    onClose = { showAboutScreen = false },
                    onOpenChangelogHistory = { showChangelogHistory = true },
                    onOpenCreatorProfile = {
                        socialStandaloneProfileOnly = true
                        viewModel.openCreatorProfile()
                        showSocialScreen = true
                    },
                    modifier = Modifier.drawWithContent {
                        if (!aboutCovered) drawContent()
                    },
                )
            }

            // Social / Friends & Public Profiles Screen
            AnimatedVisibility(
                visibleState = socialTransition,
                enter = slideInHorizontally(
                    initialOffsetX = { it },
                    animationSpec = SoundLapMotion.spatialGentle(),
                ) + fadeIn(animationSpec = SoundLapMotion.effectsFast()),
                exit = slideOutHorizontally(
                    targetOffsetX = { it },
                    animationSpec = SoundLapMotion.spatialFast(),
                ) + fadeOut(animationSpec = SoundLapMotion.effectsFast()),
            ) {
                val socialState by viewModel.socialState.collectAsStateWithLifecycle()
                val statsBackupState by viewModel.statsBackupState.collectAsStateWithLifecycle()
                UserProfileAndFriendsScreen(
                    isSignedIn = !state.cloudSync.isGuest,
                    currentUid = state.cloudSync.userId,
                    accountUid = state.cloudSync.accountUid,
                    currentProfile = socialState.currentPublicProfile,
                    inspectedProfile = socialState.inspectedProfile,
                    friends = socialState.friends,
                    searchResults = socialState.searchResults,
                    isSearching = socialState.isSearching,
                    isClaimingUsername = socialState.isClaimingUsername,
                    statusMessage = socialState.statusMessage,
                    listeningEvents = state.settings.listeningEvents,
                    fallbackHistory = state.settings.listeningHistory,
                    allTracks = state.tracks,
                    accent = MaterialTheme.colorScheme.primary,
                    isStandaloneProfileInspection = socialStandaloneProfileOnly,
                    onBack = {
                        viewModel.clearInspectedPublicProfile()
                        socialStandaloneProfileOnly = false
                        showSocialScreen = false
                    },
                    onClearInspectedProfile = viewModel::clearInspectedPublicProfile,
                    onClaimUsername = viewModel::claimUsername,
                    onSearchUsers = viewModel::searchSocialUsers,
                    onInspectProfile = viewModel::inspectPublicProfile,
                    onAddFriend = viewModel::addFriend,
                    onRemoveFriend = viewModel::removeFriend,
                    onPlayTrack = { track ->
                        ensureNotificationPermissionOnce()
                        viewModel.playOrToggleTrack(
                            track = track,
                            contextTitle = appStrings.stats.sectionTitle,
                        )
                    },
                    onSignInRequest = {
                        val activityCtx = context.findActivity() ?: context
                        val cm = CredentialManager.create(activityCtx)
                        GoogleAuthManager.onGoogleSignInClicked(
                            context = activityCtx,
                            credentialManager = cm,
                            onAuthSuccess = {
                                app.appScope.launch {
                                    app.preferences.setGuestMode(false)
                                }
                                GoogleAuthManager.refreshCurrentUser()
                                socialStandaloneProfileOnly = false
                            },
                            onAuthError = { msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                showSocialScreen = false
                                showSettingsSheet = true
                            },
                            scope = app.appScope,
                        )
                    },
                    statsBackupState = statsBackupState,
                    onRestoreStatsFromUri = viewModel::restoreListeningStatsFromUri,
                    onClearStatsRestoreStatus = viewModel::clearStatsRestoreStatus,
                    modifier = Modifier.drawWithContent {
                        if (!socialCovered) drawContent()
                    },
                )
            }

            // Full Version History / Changelog Screen
            AnimatedVisibility(
                visibleState = changelogTransition,
                enter = slideInHorizontally(
                    initialOffsetX = { it },
                    animationSpec = SoundLapMotion.spatialGentle(),
                ) + fadeIn(animationSpec = SoundLapMotion.effectsFast()),
                exit = slideOutHorizontally(
                    targetOffsetX = { it },
                    animationSpec = SoundLapMotion.spatialFast(),
                ) + fadeOut(animationSpec = SoundLapMotion.effectsFast()),
            ) {
                ChangelogHistoryScreen(
                    accent = MaterialTheme.colorScheme.primary,
                    onBack = { showChangelogHistory = false },
                    modifier = Modifier.drawWithContent {
                        if (!changelogCovered) drawContent()
                    },
                )
            }

            AnimatedVisibility(
                visible = !isStartupReady,
                enter = fadeIn(animationSpec = tween(100)),
                exit = fadeOut(animationSpec = SoundLapMotion.effectsDefault()) +
                    scaleOut(targetScale = 1.04f, animationSpec = SoundLapMotion.spatialFast()),
            ) {
                StartupLoadingOverlay(
                    state = startupProgress,
                    onReachedFullProgress = { isStartupRingCompleted = true },
                )
            }

            AnimatedVisibility(
                visibleState = easterEggTransition,
                enter = slideInHorizontally(
                    initialOffsetX = { it },
                    animationSpec = SoundLapMotion.spatialGentle(),
                ) + fadeIn(animationSpec = SoundLapMotion.effectsFast()),
                exit = slideOutHorizontally(
                    targetOffsetX = { it },
                    animationSpec = SoundLapMotion.spatialFast(),
                ) + fadeOut(animationSpec = SoundLapMotion.effectsFast()),
            ) {
                EasterEggScreen(
                    accent = MaterialTheme.colorScheme.primary,
                    onBack = { showEasterEggScreen = false },
                )
            }

            ReconnectedBannerOverlay(
                viewModel = viewModel,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(top = 6.dp),
            )
                }
            }

        // Bottom Sheets & Dialogs
        optionsMenuTarget?.let { target ->
            val track = target.track
            TrackOptionsBottomSheet(
                track = track,
                onDismiss = { optionsMenuTarget = null },
                onEditClick = { editingTrack = track },
                onAddToPlaylistClick = { playlistPickerTrack = track },
                onDeleteClick = if (track.isUserUpload) {
                    { pendingDeleteTrack = track }
                } else null,
                onOpenArtistProfile = {
                    handleOpenTrackArtist(track)
                },
                onPlayNextClick = {
                    viewModel.playNextInQueue(track)
                    Toast.makeText(
                        context,
                        appStrings.playerV33.queuedNextNotice(track.title),
                        Toast.LENGTH_SHORT,
                    ).show()
                },
                onAddToQueueClick = {
                    viewModel.addToQueue(track)
                    Toast.makeText(
                        context,
                        appStrings.playerV33.addedToQueueNotice(track.title),
                        Toast.LENGTH_SHORT,
                    ).show()
                },
                onOpenAlbumClick = if (!track.albumTitle.isNullOrBlank()) {
                    { handleOpenTrackArtist(track) }
                } else null,
                onLyricsClick = {
                    ensureNotificationPermissionOnce()
                    if (state.currentTrack?.id != track.id) {
                        viewModel.playOrToggleTrack(track)
                    }
                    viewModel.loadLyricsForTrack(track)
                    pendingScrollToLyrics = true
                    viewModel.setPlayerExpanded(true)
                },
                onWatchClipClick = {
                    ensureNotificationPermissionOnce()
                    if (state.currentTrack?.id != track.id) {
                        viewModel.playOrToggleTrack(track)
                    }
                    viewModel.toggleMusicVideoMode(track, true)
                    viewModel.setPlayerExpanded(true)
                },
                onShareClick = { shareTrackExternal(track) },
                onMoveUpInPlaylistClick = if (target.playlistId != null && target.canMoveUp) {
                    { viewModel.movePlaylistTrack(target.playlistId, track.id, moveUp = true) }
                } else null,
                onMoveDownInPlaylistClick = if (target.playlistId != null && target.canMoveDown) {
                    { viewModel.movePlaylistTrack(target.playlistId, track.id, moveUp = false) }
                } else null,
                onRemoveFromPlaylistClick = if (target.playlistId != null) {
                    { pendingRemovePlaylistTrack = target.playlistId to track }
                } else null,
            )
        }

        pendingRemovePlaylistTrack?.let { (playlistId, trackToRemove) ->
            AlertDialog(
                onDismissRequest = { pendingRemovePlaylistTrack = null },
                containerColor = MaterialTheme.colorScheme.surface,
                titleContentColor = MaterialTheme.colorScheme.onSurface,
                textContentColor = MaterialTheme.colorScheme.onSurface,
                title = { Text(appStrings.confirmDeleteTitle) },
                text = { Text(appStrings.confirmRemoveFromPlaylistMessage(trackToRemove.title)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            haptics.confirm()
                            viewModel.removeTrackFromPlaylist(playlistId, trackToRemove.id)
                            pendingRemovePlaylistTrack = null
                        },
                    ) {
                        Text(appStrings.deleteConfirmAction, color = LiquidRose)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingRemovePlaylistTrack = null }) {
                        Text(appStrings.cancel)
                    }
                },
            )
        }

        pendingDeleteTrack?.let { trackToDelete ->
            AlertDialog(
                onDismissRequest = { pendingDeleteTrack = null },
                containerColor = MaterialTheme.colorScheme.surface,
                titleContentColor = MaterialTheme.colorScheme.onSurface,
                textContentColor = MaterialTheme.colorScheme.onSurface,
                title = { Text(appStrings.confirmDeleteTitle) },
                text = { Text(appStrings.confirmDeleteTrackMessage(trackToDelete.title)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            haptics.confirm()
                            viewModel.deleteTrack(trackToDelete)
                            pendingDeleteTrack = null
                        },
                    ) {
                        Text(appStrings.deleteConfirmAction, color = LiquidRose)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDeleteTrack = null }) {
                        Text(appStrings.cancel)
                    }
                },
            )
        }

        editingTrack?.let { track ->
            EditTrackDialog(
                track = track,
                onDismiss = { editingTrack = null },
                onSave = { newTitle, newArtist, newAlbumTitle, newGenre, newCoverUri, clearCover ->
                    viewModel.updateTrackDetails(
                        track = track,
                        newTitle = newTitle,
                        newArtist = newArtist,
                        newAlbumTitle = newAlbumTitle,
                        newGenre = newGenre,
                        newCoverUri = newCoverUri,
                        clearCover = clearCover,
                    )
                    Toast.makeText(
                        context,
                        appStrings.playerV33.trackUpdatedNotice,
                        Toast.LENGTH_SHORT,
                    ).show()
                    editingTrack = null
                },
            )
        }

        editingPlaylist?.let { playlist ->
            val fallbackTracks = remember(state.playlists, playlist.id) {
                state.playlists.find { it.playlist.id == playlist.id }?.tracks.orEmpty()
            }
            EditPlaylistDialog(
                playlist = playlist,
                fallbackTracks = fallbackTracks,
                onDismiss = { editingPlaylist = null },
                onSave = { newName, newDescription, newCoverUri, clearCover ->
                    viewModel.updatePlaylistDetails(
                        playlist = playlist,
                        newName = newName,
                        newDescription = newDescription,
                        newCoverUri = newCoverUri,
                        clearCover = clearCover,
                    )
                    Toast.makeText(
                        context,
                        appStrings.playerV33.playlistUpdatedNotice,
                        Toast.LENGTH_SHORT,
                    ).show()
                    editingPlaylist = null
                },
            )
        }

        playlistPickerTrack?.let { track ->
            AddToPlaylistBottomSheet(
                track = track,
                playlists = state.playlists,
                onDismiss = { playlistPickerTrack = null },
                onSelectPlaylist = { playlistId ->
                    viewModel.addTrackToPlaylist(playlistId, track)
                },
                onRemoveFromPlaylist = { playlistId ->
                    viewModel.removeTrackFromPlaylist(playlistId, track.id)
                },
                onCreateNewPlaylist = { name, desc, coverUri ->
                    viewModel.createPlaylist(
                        name = name,
                        description = desc,
                        coverUri = coverUri,
                        initialTrack = track,
                    )
                },
            )
        }

        if (showImportPlaylistDialog) {
            ImportPlaylistModalDialog(
                isImporting = state.isImportingPlaylist,
                statusMessage = state.importStatusMessage,
                onImportFromInput = viewModel::importExternalPlaylistFromInput,
                onImportFromFile = viewModel::importExternalPlaylistFromFile,
                onDismiss = {
                    viewModel.clearImportStatus()
                    showImportPlaylistDialog = false
                },
            )
        }

        if (showQueueSheet) {
            val queueTracks by viewModel.playbackController.queueTracks.collectAsStateWithLifecycle()
            val activeQueue = queueTracks.ifEmpty { state.tracks }
            QueueBottomSheet(
                queueTracks = activeQueue,
                currentTrackId = state.currentTrack?.id,
                onSelectTrack = { chosen ->
                    ensureNotificationPermissionOnce()
                    viewModel.playOrToggleTrack(
                        track = chosen,
                        customQueue = activeQueue,
                        contextTitle = state.playback.playbackContextTitle ?: appStrings.queueSheetTitle,
                    )
                },
                onRemoveFromQueue = viewModel::removeFromQueue,
                onMoveQueueItem = viewModel::moveQueueItem,
                onClearUpcomingQueue = viewModel::clearUpcomingQueue,
                onDismiss = { showQueueSheet = false },
            )
        }

        if (showUploadSheet) {
            UploadTracksBottomSheet(
                state = state,
                palettes = viewModel.uploadPalettes,
                onDismiss = {
                    viewModel.clearUploadMessage()
                    showUploadSheet = false
                },
                onStageAudioFiles = viewModel::importMultipleAudioFiles,
                onUpdateDraft = viewModel::updateStagedDraft,
                onPublishDraft = {
                    ensureNotificationPermissionOnce()
                    viewModel.publishStagedTrack()
                },
                onCancelDraft = viewModel::cancelStagedDraft,
                onSetAutoUploadFolder = viewModel::setAutoUploadFolder,
                onSyncNow = { viewModel.syncAutoUploadFolderNow() },
            )
        }

        if (state.showOfflineDialog && !state.isOnline) {
            val blockedTitle = state.offlineDialogTrackTitle
            val message = when {
                blockedTitle != null && state.offlineTracksCount > 0 ->
                    appStrings.offlineTrackRequiresNetworkMessage(blockedTitle)
                state.offlineTracksCount > 0 ->
                    appStrings.offlineErrorWithDownloadsMessage(state.offlineTracksCount)
                else ->
                    appStrings.offlineErrorNoDownloadsMessage
            }
            AlertDialog(
                onDismissRequest = viewModel::dismissOfflineDialog,
                containerColor = MaterialTheme.colorScheme.surface,
                titleContentColor = MaterialTheme.colorScheme.onSurface,
                textContentColor = MaterialTheme.colorScheme.onSurface,
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.WifiOff,
                        contentDescription = appStrings.offlineErrorTitle,
                        tint = MaterialTheme.colorScheme.error,
                    )
                },
                title = { Text(appStrings.offlineErrorTitle) },
                text = { Text(message) },
                confirmButton = {
                    if (state.offlineTracksCount > 0) {
                        Button(
                            onClick = {
                                haptics.confirm()
                                openDownloadedTracksOffline()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        ) {
                            Text(appStrings.offlineGoToDownloadedAction)
                        }
                    } else {
                        TextButton(onClick = viewModel::dismissOfflineDialog) {
                            Text(appStrings.close)
                        }
                    }
                },
                dismissButton = {
                    if (state.offlineTracksCount > 0) {
                        TextButton(onClick = viewModel::dismissOfflineDialog) {
                            Text(appStrings.close)
                        }
                    }
                },
            )
        }

        if (showBugReportDialog) {
            BugReportDialog(
                bugReportState = state.bugReport,
                onSubmit = viewModel::submitBugReport,
                onDismiss = {
                    viewModel.clearBugReportStatus()
                    showBugReportDialog = false
                },
            )
        }

        pendingArtistPickerTrack?.let { targetTrack ->
            val artists = remember(targetTrack.artist) {
                splitArtistCredits(targetTrack.artist)
            }
            ArtistCreditPickerDialog(
                artists = artists,
                accent = MaterialTheme.colorScheme.primary,
                onSelectArtist = { selectedArtist ->
                    pendingArtistPickerTrack = null
                    viewModel.setPlayerExpanded(false)
                    viewModel.openArtistProfile(selectedArtist, targetTrack)
                },
                onDismiss = { pendingArtistPickerTrack = null },
            )
        }
        }
    }
}

/**
 * Isolated leaf composable for the ambient radial cover tint behind the main shell.
 * Reading [animateColorAsState] inside [Modifier.drawBehind] keeps every animation frame strictly
 * in the draw phase — zero root-shell recompositions when switching tracks.
 */
@Composable
private fun ShellCoverAccentBackdrop(
    targetColor: Color,
    isDark: Boolean,
    visible: Boolean,
) {
    if (!visible) return
    val animatedColorState = androidx.compose.animation.animateColorAsState(
        targetValue = targetColor,
        animationSpec = tween(durationMillis = 650),
        label = "mainShellCoverTint",
    )
    val alpha = if (isDark) 0.14f else 0.08f
    Spacer(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(
                    brush = androidx.compose.ui.graphics.Brush.radialGradient(
                        colors = listOf(
                            animatedColorState.value.copy(alpha = alpha),
                            Color.Transparent,
                        ),
                        center = androidx.compose.ui.geometry.Offset(540f, 1750f),
                        radius = 1150f,
                    ),
                )
            },
    )
}

/**
 * Isolated leaf overlay for the network-reconnected banner so connectivity state transitions
 * never trigger recomposition of the entire app shell.
 */
@Composable
private fun ReconnectedBannerOverlay(
    viewModel: SoundLapaViewModel,
    modifier: Modifier = Modifier,
) {
    val showReconnectedBanner by viewModel.showReconnectedBanner.collectAsStateWithLifecycle()
    AnimatedVisibility(
        visible = showReconnectedBanner,
        enter = slideInVertically(
            initialOffsetY = { -it },
            animationSpec = SoundLapMotion.spatialBouncy(),
        ) + fadeIn(animationSpec = SoundLapMotion.effectsFast()),
        exit = slideOutVertically(
            targetOffsetY = { -it },
            animationSpec = SoundLapMotion.spatialFast(),
        ) + fadeOut(animationSpec = SoundLapMotion.effectsFast()),
        modifier = modifier,
    ) {
        NetworkReconnectedBanner(
            onDismiss = viewModel::dismissReconnectedBanner,
        )
    }
}

