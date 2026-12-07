package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.ExplicitContentDetector
import com.example.data.local.LocalExplicitTrackIds
import com.example.data.local.TrackEntity
import com.example.ui.BugReportUiState
import com.example.ui.SoundLapaTab
import com.example.ui.formatDuration
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.shaders.TrackCoverArtwork
import com.example.ui.theme.LiquidMint
import com.example.ui.theme.LocalIsAmoledTheme
import com.example.ui.theme.SoundLapMotion
import com.example.ui.theme.expressivePressScale
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun SystemUtilityTopBar(
    onBugReportClick: () -> Unit,
    onAboutClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onFriendsClick: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val strings = LocalAppStrings.current
    val accent = MaterialTheme.colorScheme.primary

    val topBannerShape = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(topBannerShape),
    ) {
        TopBannerVideo(
            accent = accent,
            modifier = Modifier.matchParentSize(),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            CompactTopBarIconButton(
                icon = Icons.Rounded.Group,
                contentDescription = strings.social.friendsTitle,
                onClick = onFriendsClick,
                testTag = "top_friends_button",
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                CompactTopBarIconButton(
                    icon = Icons.Rounded.Flag,
                    contentDescription = strings.bugReportButtonCd,
                    onClick = onBugReportClick,
                    testTag = "top_bug_report_button",
                )
                CompactTopBarIconButton(
                    icon = Icons.Rounded.Info,
                    contentDescription = stringResource(R.string.cd_about_app),
                    onClick = onAboutClick,
                    testTag = "top_about_button",
                )
                CompactTopBarIconButton(
                    icon = Icons.Rounded.Settings,
                    contentDescription = stringResource(R.string.cd_settings),
                    onClick = onSettingsClick,
                    testTag = "top_settings_button",
                )
            }
        }
    }
}

@Composable
private fun CompactTopBarIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    testTag: String,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .size(48.dp)
            .testTag(testTag),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.74f))
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(21.dp),
            )
        }
    }
}

@Composable
fun NetworkReconnectedBanner(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalAppStrings.current
    val accent = MaterialTheme.colorScheme.primary

    Surface(
        onClick = onDismiss,
        modifier = modifier
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .border(
                width = 1.dp,
                color = accent.copy(alpha = 0.55f),
                shape = CircleShape,
            )
            .testTag("network_reconnected_banner"),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 8.dp,
        shadowElevation = 10.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Wifi,
                    contentDescription = strings.networkReconnectedMessage,
                    tint = accent,
                    modifier = Modifier.size(17.dp),
                )
            }
            Text(
                text = strings.networkReconnectedMessage,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun OfflineNetworkErrorBanner(
    offlineTracksCount: Int,
    onGoToDownloadedTracks: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalAppStrings.current
    val haptics = rememberSoundLapaHaptics()
    val errorTint = MaterialTheme.colorScheme.error

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .border(
                width = 1.dp,
                color = errorTint.copy(alpha = 0.45f),
                shape = RoundedCornerShape(18.dp),
            )
            .testTag("offline_error_banner"),
        shape = RoundedCornerShape(18.dp),
        color = errorTint.copy(alpha = 0.14f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.WifiOff,
                    contentDescription = strings.offlineErrorTitle,
                    tint = errorTint,
                    modifier = Modifier.size(22.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = strings.offlineErrorTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = if (offlineTracksCount > 0) {
                            strings.offlineErrorWithDownloadsMessage(offlineTracksCount)
                        } else {
                            strings.offlineErrorNoDownloadsMessage
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (offlineTracksCount > 0) {
                Button(
                    onClick = {
                        haptics.tap()
                        onGoToDownloadedTracks()
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("offline_banner_go_downloaded_button"),
                ) {
                    Text(
                        text = strings.offlineGoToDownloadedAction,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private val QuickPickShape = RoundedCornerShape(15.dp)
private val TrackRowShape = RoundedCornerShape(18.dp)
private val TrackThumbOverlayShape = RoundedCornerShape(14.dp)
private val MiniPlayerShape = RoundedCornerShape(22.dp)

@Composable
fun QuickPickGridCard(
    track: TrackEntity,
    isCurrentPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val trackAccent = Color(track.accentColorHex)
    val containerColor = if (isCurrentPlaying) {
        trackAccent.copy(alpha = 0.18f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp)
            .expressivePressScale(pressedScale = 0.965f)
            .testTag("quick_pick_${track.id}"),
        onClick = onClick,
        shape = QuickPickShape,
        color = containerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = if (isCurrentPlaying) 8.dp else 4.dp,
        shadowElevation = if (isCurrentPlaying) 6.dp else 2.dp,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TrackCoverArtwork(
                track = track,
                modifier = Modifier.size(64.dp),
                cornerRadius = 15.dp,
                targetSizePx = 256,
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = track.title,
                style = MaterialTheme.typography.labelLarge,
                color = if (isCurrentPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
            )
        }
    }
}

@Composable
fun TrackRowItem(
    track: TrackEntity,
    isCurrentTrack: Boolean,
    isPlaying: Boolean,
    onPlayClick: () -> Unit,
    onLikeClick: () -> Unit,
    onMoreClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onRemoveFromPlaylistClick: (() -> Unit)? = null,
    precomputedSubtitle: String? = null,
    precomputedAccentColor: Color? = null,
    precomputedIsExplicit: Boolean? = null,
) {
    val strings = LocalAppStrings.current
    val subtitle = precomputedSubtitle ?: remember(track.artist, track.durationMs) {
        "${track.artist} • ${com.example.ui.cache.PlaylistVisualCache.formatDurationCached(track.durationMs)}"
    }
    val trackAccent = precomputedAccentColor ?: Color(track.accentColorHex)
    val rowBackground = if (isCurrentTrack) {
        trackAccent.copy(alpha = 0.16f)
    } else {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.34f)
    }
    val thumbSize = if (compact) 48.dp else 62.dp
    val thumbRadius = if (compact) 11.dp else 15.dp
    val verticalPad = if (compact) 5.dp else 8.dp

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(rowBackground, TrackRowShape)
            .clickable(onClick = onPlayClick)
            .padding(horizontal = 8.dp, vertical = verticalPad)
            .testTag("track_row_${track.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp),
    ) {
        Box(
            modifier = Modifier.size(thumbSize),
            contentAlignment = Alignment.Center,
        ) {
            TrackCoverArtwork(
                track = track,
                modifier = Modifier.matchParentSize(),
                cornerRadius = thumbRadius,
                targetSizePx = if (compact) 144 else 224,
            )
            if (isCurrentTrack) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(Color.Black.copy(alpha = 0.45f), TrackThumbOverlayShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(if (compact) 20.dp else 24.dp),
                    )
                }
            }
        }

        val isExplicit = if (precomputedIsExplicit != null) {
            precomputedIsExplicit
        } else {
            val explicitIds = LocalExplicitTrackIds.current
            remember(track.id, explicitIds) {
                ExplicitContentDetector.isExplicit(track, explicitIds)
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (isExplicit) {
                    ExplicitTrackBadge()
                }
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isCurrentTrack) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        TrackRowLikeButton(
            trackId = track.id,
            isLiked = track.isLiked,
            contentDescription = strings.cdLikeTrack,
            onClick = onLikeClick,
        )

        Box(
            modifier = Modifier
                .size(48.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = false, radius = 22.dp),
                    onClick = onMoreClick,
                )
                .testTag("track_more_${track.id}"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = strings.cdMoreOptions,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * Zero-allocation like button during scroll: avoids creating an [Animatable] or hardware
 * [graphicsLayer] unless the user actually taps Like on this visible row.
 */
@Composable
private fun TrackRowLikeButton(
    trackId: String,
    isLiked: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
) {
    var shouldAnimatePop by remember(trackId) { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .size(48.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = false, radius = 22.dp),
                onClick = {
                    if (!isLiked) {
                        shouldAnimatePop = true
                    }
                    onClick()
                },
            )
            .testTag("track_like_$trackId"),
        contentAlignment = Alignment.Center,
    ) {
        if (shouldAnimatePop) {
            val scaleAnim = remember(trackId) { Animatable(0.82f) }
            LaunchedEffect(trackId) {
                scaleAnim.animateTo(1.16f, SoundLapMotion.spatialBouncy())
                scaleAnim.animateTo(1f, SoundLapMotion.spatialFast())
                shouldAnimatePop = false
            }
            Icon(
                imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = contentDescription,
                tint = if (isLiked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer {
                        val s = scaleAnim.value
                        scaleX = s
                        scaleY = s
                    },
            )
        } else {
            Icon(
                imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = contentDescription,
                tint = if (isLiked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun FloatingMiniPlayer(
    track: TrackEntity?,
    isPlaying: Boolean,
    positionFlow: StateFlow<Long>,
    durationMs: Long,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
) {
    if (track == null) return

    val content: @Composable () -> Unit = {
        val accent = Color(track.accentColorHex)
        val explicitIds = LocalExplicitTrackIds.current
        val isExplicit = remember(track.id, track.title, track.albumTitle, track.description, explicitIds) {
            ExplicitContentDetector.isExplicit(track, explicitIds)
        }
        val onSurface = MaterialTheme.colorScheme.onSurface
        val borderBrush = remember(accent, onSurface) {
            androidx.compose.ui.graphics.Brush.horizontalGradient(
                colors = listOf(
                    accent.copy(alpha = 0.55f),
                    onSurface.copy(alpha = 0.14f),
                    accent.copy(alpha = 0.32f),
                ),
            )
        }
        val bgBrush = remember(accent) {
            androidx.compose.ui.graphics.Brush.horizontalGradient(
                colors = listOf(
                    accent.copy(alpha = 0.14f),
                    Color.Transparent,
                ),
            )
        }

        val sharedCardModifier = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
            with(sharedTransitionScope) {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "player_container_${track.id}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    enter = fadeIn(tween(220)),
                    exit = fadeOut(tween(180)),
                    boundsTransform = { _, _ -> spring(dampingRatio = 0.86f, stiffness = 360f) },
                    resizeMode = SharedTransitionScope.ResizeMode.ScaleToBounds(),
                )
            }
        } else {
            Modifier
        }

        val sharedCoverModifier = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
            with(sharedTransitionScope) {
                Modifier.sharedElement(
                    state = rememberSharedContentState(key = "player_cover_${track.id}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    boundsTransform = { _, _ -> spring(dampingRatio = 0.86f, stiffness = 360f) },
                )
            }
        } else {
            Modifier
        }

        val sharedTitleModifier = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
            with(sharedTransitionScope) {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "player_title_${track.id}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    boundsTransform = { _, _ -> spring(dampingRatio = 0.86f, stiffness = 360f) },
                    resizeMode = SharedTransitionScope.ResizeMode.ScaleToBounds(),
                )
            }
        } else {
            Modifier
        }

        val isAmoled = LocalIsAmoledTheme.current
        Surface(
            modifier = (if (animatedVisibilityScope != null) modifier else Modifier)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .then(sharedCardModifier)
                .clip(MiniPlayerShape)
                .border(
                    width = 1.dp,
                    brush = borderBrush,
                    shape = MiniPlayerShape,
                )
                .clickable(onClick = onExpand)
                .testTag("floating_mini_player"),
            shape = MiniPlayerShape,
            color = if (isAmoled) Color(0xFF0A0A0D) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.90f),
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = if (isAmoled) 0.dp else 10.dp,
            shadowElevation = if (isAmoled) 0.dp else 12.dp,
        ) {
            Box(
                modifier = if (isAmoled) Modifier else Modifier.background(bgBrush),
            ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TrackCoverArtwork(
                        track = track,
                        modifier = Modifier
                            .size(46.dp)
                            .then(sharedCoverModifier),
                        cornerRadius = 14.dp,
                        targetSizePx = 220,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.Start,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (isExplicit) {
                                ExplicitTrackBadge()
                            }
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .then(sharedTitleModifier),
                            )
                        }
                        Text(
                            text = track.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        IconButton(
                            onClick = onPrevious,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .expressivePressScale(pressedScale = 0.86f)
                                .testTag("mini_player_previous"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipPrevious,
                                contentDescription = stringResource(R.string.cd_previous_track),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(24.dp),
                            )
                        }

                        IconButton(
                            onClick = onTogglePlayPause,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .expressivePressScale(pressedScale = 0.84f)
                                .testTag("mini_player_play_pause"),
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = stringResource(R.string.cd_play_pause),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(28.dp),
                            )
                        }

                        IconButton(
                            onClick = onNext,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .expressivePressScale(pressedScale = 0.86f)
                                .testTag("mini_player_next"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipNext,
                                contentDescription = stringResource(R.string.cd_next_track),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }

                MiniPlayerProgressLine(
                    trackId = track.id,
                    positionFlow = positionFlow,
                    durationMs = durationMs,
                    isPlaying = isPlaying,
                    accent = accent,
                )
            }
            }
        }
    }

    if (animatedVisibilityScope != null) {
        content()
    } else {
        AnimatedVisibility(visible = true, modifier = modifier) {
            content()
        }
    }
}

@Composable
private fun MiniPlayerProgressLine(
    trackId: String,
    positionFlow: StateFlow<Long>,
    durationMs: Long,
    isPlaying: Boolean,
    accent: Color,
) {
    val basePosMs by positionFlow.collectAsStateWithLifecycle()
    val animFraction = remember(trackId) {
        val init = if (durationMs > 0L) (basePosMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
        Animatable(if (init.isFinite()) init else 0f)
    }

    LaunchedEffect(trackId, basePosMs, durationMs, isPlaying) {
        val target = if (durationMs > 0L) {
            (basePosMs.toFloat() / durationMs.toFloat())
                .let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        } else {
            0f
        }
        val delta = abs(target - animFraction.value)
        if (!isPlaying || delta > 0.04f || target < animFraction.value) {
            animFraction.snapTo(target)
        } else {
            animFraction.animateTo(
                targetValue = target,
                animationSpec = tween(durationMillis = 190, easing = LinearEasing),
            )
        }
    }

    val primaryColor = MaterialTheme.colorScheme.primary
    val trackBgColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 3.dp)
            .height(3.dp),
    ) {
        val stroke = size.height
        val y = stroke * 0.5f
        val fraction = animFraction.value.coerceIn(0f, 1f)
        drawLine(
            color = trackBgColor,
            start = androidx.compose.ui.geometry.Offset(0f, y),
            end = androidx.compose.ui.geometry.Offset(size.width, y),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        if (fraction > 0.001f) {
            drawLine(
                color = primaryColor,
                start = androidx.compose.ui.geometry.Offset(0f, y),
                end = androidx.compose.ui.geometry.Offset(size.width * fraction, y),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
fun LiquidBottomNavBar(
    selectedTab: SoundLapaTab,
    onSelectTab: (SoundLapaTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalAppStrings.current
    val haptics = rememberSoundLapaHaptics()
    val accent = MaterialTheme.colorScheme.primary
    val unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val isAmoled = LocalIsAmoledTheme.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val tabs = remember {
        listOf(SoundLapaTab.HOME, SoundLapaTab.SEARCH, SoundLapaTab.LIBRARY)
    }
    val selectedIndex = when (selectedTab) {
        SoundLapaTab.HOME -> 0
        SoundLapaTab.SEARCH -> 1
        SoundLapaTab.LIBRARY -> 2
    }

    // Pre-resolve vector painters once so tapping/sliding never reloads drawables on Frame 0.
    val homeFilledPainter = painterResource(R.drawable.ic_nav_home_filled)
    val homeOutlinePainter = painterResource(R.drawable.ic_nav_home_outline)
    val searchFilledPainter = painterResource(R.drawable.ic_nav_search_filled)
    val searchOutlinePainter = painterResource(R.drawable.ic_nav_search_outline)
    val libraryFilledPainter = painterResource(R.drawable.ic_nav_library_filled)
    val libraryOutlinePainter = painterResource(R.drawable.ic_nav_library_outline)

    val optimisticIndexState = remember { mutableIntStateOf(selectedIndex) }
    val isDraggingState = remember { mutableStateOf(false) }
    val dragPreviewIndexState = remember { mutableIntStateOf(selectedIndex) }
    var settleAnimJob by remember { mutableStateOf<Job?>(null) }
    var liftAnimJob by remember { mutableStateOf<Job?>(null) }
    val lensPosition = remember { Animatable(selectedIndex.toFloat()) }
    val dragLift = remember { Animatable(0f) }

    val currentOnSelectTab by rememberUpdatedState(onSelectTab)
    val lensPositionProvider = remember(lensPosition) { { lensPosition.value } }

    fun animateDragLift(target: Float) {
        liftAnimJob?.cancel()
        liftAnimJob = scope.launch {
            dragLift.animateTo(
                targetValue = target,
                animationSpec = spring(
                    dampingRatio = 0.66f,
                    stiffness = 460f,
                ),
            )
        }
    }

    fun animateLensTo(targetIndex: Int) {
        settleAnimJob?.cancel()
        settleAnimJob = scope.launch {
            if (abs(lensPosition.value - targetIndex.toFloat()) > 0.001f) {
                lensPosition.animateTo(
                    targetValue = targetIndex.toFloat(),
                    animationSpec = spring(
                        dampingRatio = 0.72f,
                        stiffness = 420f,
                    ),
                )
            }
        }
    }

    LaunchedEffect(selectedIndex) {
        if (!isDraggingState.value &&
            (optimisticIndexState.intValue != selectedIndex || abs(lensPosition.value - selectedIndex.toFloat()) > 0.001f)
        ) {
            optimisticIndexState.intValue = selectedIndex
            dragPreviewIndexState.intValue = selectedIndex
            animateLensTo(selectedIndex)
        }
    }

    fun selectTabSmoothly(targetIndex: Int) {
        val clamped = targetIndex.coerceIn(0, tabs.lastIndex)
        if (optimisticIndexState.intValue == clamped &&
            !isDraggingState.value &&
            abs(lensPosition.value - clamped.toFloat()) <= 0.001f
        ) {
            return
        }
        if (optimisticIndexState.intValue != clamped) {
            haptics.tick()
        }
        optimisticIndexState.intValue = clamped
        dragPreviewIndexState.intValue = clamped
        animateLensTo(clamped)
        // Dispatch immediately on Frame 0 so the KeepAliveMainTabHost GPU slide and 3D glass lens
        // animate in perfect lockstep with zero composition overhead.
        currentOnSelectTab(tabs[clamped])
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .height(64.dp)
                .testTag("floating_telegram_bottom_nav"),
        ) {
            val capsuleWidthPx = constraints.maxWidth.coerceAtLeast(1)
            val capsuleHeightPx = constraints.maxHeight.coerceAtLeast(1)
            val innerPadHPx = with(density) { 7.dp.toPx() }
            val innerPadVPx = with(density) { 6.dp.toPx() }
            val tabCount = tabs.size
            val innerWidthPx = (capsuleWidthPx - innerPadHPx * 2f).coerceAtLeast(1f)
            val innerHeightPx = (capsuleHeightPx - innerPadVPx * 2f).roundToInt().coerceAtLeast(1)
            val slotWidthPx = innerWidthPx / tabCount
            val pillHorizontalInsetPx = with(density) { 4.dp.toPx() }
            val pillWidthPx = (slotWidthPx - pillHorizontalInsetPx * 2f).roundToInt().coerceAtLeast(48)
            val pillWidthDp = with(density) { pillWidthPx.toDp() }
            val glowSizePx = with(density) { 38.dp.roundToPx() }.coerceAtLeast(1)
            val iconLiftMaxPx = with(density) { -2.dp.toPx() }

            // Pre-baked offscreen 3D Liquid Glass sprites (baked once per size/theme/accent)
            val glassSprites = rememberNavBarGlassSprites(
                capsuleWidthPx = capsuleWidthPx,
                capsuleHeightPx = capsuleHeightPx,
                pillWidthPx = pillWidthPx,
                pillHeightPx = innerHeightPx,
                glowSizePx = glowSizePx,
                isDark = isDark,
                isAmoled = isAmoled,
                accent = accent,
                unselectedIconColor = unselectedIconColor,
                density = density.density,
            )

            // LAYER 1 (PERMANENTLY MOUNTED VISUAL LAYER):
            // Never unmounts/remounts on tap — idle frames have 0 active animations and 0 redraws,
            // while tap & drag frames update ONLY GPU RenderNode transforms and icon draw tint.
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawImage(
                    image = glassSprites.capsuleBitmap,
                    topLeft = Offset(
                        x = -glassSprites.capsulePadPx.toFloat(),
                        y = -glassSprites.capsulePadPx.toFloat(),
                    ),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 7.dp, vertical = 6.dp),
            ) {
                // Sliding pre-baked 3D Liquid Glass lens — pure GPU RenderNode transform!
                Canvas(
                    modifier = Modifier
                        .width(pillWidthDp)
                        .fillMaxHeight()
                        .graphicsLayer {
                            val pos = lensPosition.value
                            val lift = dragLift.value
                            translationX = pos * slotWidthPx + pillHorizontalInsetPx
                            val targetF = if (isDraggingState.value) {
                                dragPreviewIndexState.intValue.toFloat()
                            } else {
                                optimisticIndexState.intValue.toFloat()
                            }
                            val travelDelta = abs(pos - targetF).coerceIn(0f, 1f)
                            val velFactor = (abs(lensPosition.velocity) / 14f).coerceIn(0f, 1f)
                            val stretch = maxOf(travelDelta * 0.75f, velFactor)
                            scaleX = 1f + stretch * 0.16f + lift * 0.06f
                            scaleY = 1f - stretch * 0.05f + lift * 0.09f
                        },
                ) {
                    drawImage(
                        image = glassSprites.lensBitmap,
                        topLeft = Offset(
                            x = -glassSprites.lensPadPx.toFloat(),
                            y = -glassSprites.lensPadPx.toFloat(),
                        ),
                    )
                }

                // Foreground icon visuals — zero-recomposition draw/layer phase animation!
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NavTabIconVisual(
                        index = 0,
                        lensPositionProvider = lensPositionProvider,
                        iconGlowBitmap = glassSprites.iconGlowBitmap,
                        selectedPainter = homeFilledPainter,
                        unselectedPainter = homeOutlinePainter,
                        accent = accent,
                        unselectedIconColor = unselectedIconColor,
                        iconLiftMaxPx = iconLiftMaxPx,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                    NavTabIconVisual(
                        index = 1,
                        lensPositionProvider = lensPositionProvider,
                        iconGlowBitmap = glassSprites.iconGlowBitmap,
                        selectedPainter = searchFilledPainter,
                        unselectedPainter = searchOutlinePainter,
                        accent = accent,
                        unselectedIconColor = unselectedIconColor,
                        iconLiftMaxPx = iconLiftMaxPx,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                    NavTabIconVisual(
                        index = 2,
                        lensPositionProvider = lensPositionProvider,
                        iconGlowBitmap = glassSprites.iconGlowBitmap,
                        selectedPainter = libraryFilledPainter,
                        unselectedPainter = libraryOutlinePainter,
                        accent = accent,
                        unselectedIconColor = unselectedIconColor,
                        iconLiftMaxPx = iconLiftMaxPx,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
            }

            // LAYER 2 (PERSISTENT INTERACTION LAYER):
            // Supports instant single-tap on any tab AND horizontal drag-to-slide.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(slotWidthPx, innerPadHPx, tabCount) {
                        var lastHapticSlot = optimisticIndexState.intValue
                        fun mapXToRubberBandSlot(rawX: Float): Float {
                            val rawSlot = ((rawX - innerPadHPx) / slotWidthPx) - 0.5f
                            val maxSlot = (tabCount - 1).toFloat()
                            return when {
                                rawSlot < 0f -> (rawSlot * 0.28f).coerceAtLeast(-0.14f)
                                rawSlot > maxSlot -> (maxSlot + (rawSlot - maxSlot) * 0.28f).coerceAtMost(maxSlot + 0.14f)
                                else -> rawSlot
                            }
                        }
                        detectHorizontalDragGestures(
                            onDragStart = { startOffset ->
                                settleAnimJob?.cancel()
                                isDraggingState.value = true
                                animateDragLift(1f)
                                val mapped = mapXToRubberBandSlot(startOffset.x)
                                val snapped = mapped.roundToInt().coerceIn(0, tabCount - 1)
                                lastHapticSlot = snapped
                                dragPreviewIndexState.intValue = snapped
                                scope.launch {
                                    lensPosition.snapTo(mapped)
                                }
                            },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                val mapped = mapXToRubberBandSlot(change.position.x)
                                val snapped = mapped.roundToInt().coerceIn(0, tabCount - 1)
                                if (snapped != lastHapticSlot) {
                                    lastHapticSlot = snapped
                                    dragPreviewIndexState.intValue = snapped
                                    haptics.tick()
                                }
                                scope.launch {
                                    lensPosition.snapTo(mapped)
                                }
                            },
                            onDragEnd = {
                                val target = lensPosition.value.roundToInt().coerceIn(0, tabCount - 1)
                                isDraggingState.value = false
                                animateDragLift(0f)
                                optimisticIndexState.intValue = target
                                dragPreviewIndexState.intValue = target
                                animateLensTo(target)
                                currentOnSelectTab(tabs[target])
                            },
                            onDragCancel = {
                                val target = optimisticIndexState.intValue.coerceIn(0, tabCount - 1)
                                isDraggingState.value = false
                                animateDragLift(0f)
                                dragPreviewIndexState.intValue = target
                                animateLensTo(target)
                            },
                        )
                    },
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val hitItems = remember(strings) {
                        listOf(
                            Triple(0, strings.tabHome, "nav_tab_home"),
                            Triple(1, strings.tabSearch, "nav_tab_search"),
                            Triple(2, strings.tabLibrary, "nav_tab_library"),
                        )
                    }
                    hitItems.forEach { (idx, label, tag) ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .minimumInteractiveComponentSize()
                                .semantics {
                                    contentDescription = label
                                    role = Role.Tab
                                    val activeIdx = if (isDraggingState.value) {
                                        dragPreviewIndexState.intValue
                                    } else {
                                        optimisticIndexState.intValue
                                    }
                                    selected = activeIdx == idx
                                }
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { selectTabSmoothly(idx) },
                                )
                                .testTag(tag),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NavTabIconVisual(
    index: Int,
    lensPositionProvider: () -> Float,
    iconGlowBitmap: ImageBitmap,
    selectedPainter: Painter,
    unselectedPainter: Painter,
    accent: Color,
    unselectedIconColor: Color,
    iconLiftMaxPx: Float,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        // Pre-baked radial accent glow driven purely via RenderNode alpha (zero recompositions)
        Canvas(
            modifier = Modifier
                .size(38.dp)
                .graphicsLayer {
                    val proximity = (1f - abs(lensPositionProvider() - index.toFloat())).coerceIn(0f, 1f)
                    alpha = if (proximity > 0.04f) proximity else 0f
                },
        ) {
            drawImage(image = iconGlowBitmap)
        }
        // Icon tint, filled/outline swap, scale, and vertical lift run 100% in draw/layer phase
        // with zero per-frame recompositions during both tap spring and horizontal drag.
        Canvas(
            modifier = Modifier
                .size(24.dp)
                .graphicsLayer {
                    val proximity = (1f - abs(lensPositionProvider() - index.toFloat())).coerceIn(0f, 1f)
                    val s = 0.94f + 0.20f * proximity
                    scaleX = s
                    scaleY = s
                    translationY = iconLiftMaxPx * proximity
                },
        ) {
            val proximity = (1f - abs(lensPositionProvider() - index.toFloat())).coerceIn(0f, 1f)
            val tint = lerp(unselectedIconColor, accent, proximity)
            val painter = if (proximity >= 0.5f) selectedPainter else unselectedPainter
            with(painter) {
                draw(
                    size = size,
                    colorFilter = ColorFilter.tint(tint),
                )
            }
        }
    }
}

@Composable
fun LiquidNavigationRail(
    selectedTab: SoundLapaTab,
    onSelectTab: (SoundLapaTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalAppStrings.current
    val haptics = rememberSoundLapaHaptics()
    val accent = MaterialTheme.colorScheme.primary
    val isAmoled = LocalIsAmoledTheme.current
    NavigationRail(
        modifier = modifier,
        containerColor = if (isAmoled) Color.Black else MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
    ) {
        Spacer(modifier = Modifier.height(16.dp))
        val items = remember(strings) {
            listOf(
                Triple(SoundLapaTab.HOME, strings.tabHome, R.drawable.ic_nav_home_filled to R.drawable.ic_nav_home_outline),
                Triple(SoundLapaTab.SEARCH, strings.tabSearch, R.drawable.ic_nav_search_filled to R.drawable.ic_nav_search_outline),
                Triple(SoundLapaTab.LIBRARY, strings.tabLibrary, R.drawable.ic_nav_library_filled to R.drawable.ic_nav_library_outline),
            )
        }
        items.forEach { (tab, label, icons) ->
            val selected = selectedTab == tab
            val scale by animateFloatAsState(
                targetValue = if (selected) 1.15f else 0.95f,
                animationSpec = spring(dampingRatio = 0.56f, stiffness = 420f),
                label = "railIconScale_${tab.name}",
            )
            NavigationRailItem(
                selected = selected,
                onClick = {
                    if (!selected) haptics.tick()
                    onSelectTab(tab)
                },
                icon = {
                    Icon(
                        painter = painterResource(if (selected) icons.first else icons.second),
                        contentDescription = label,
                        modifier = Modifier
                            .size(24.dp)
                            .scale(scale),
                    )
                },
                alwaysShowLabel = false,
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = accent,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    indicatorColor = accent.copy(alpha = 0.22f),
                ),
            )
        }
    }
}

@Composable
fun BugReportDialog(
    bugReportState: BugReportUiState,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = LocalAppStrings.current
    val haptics = rememberSoundLapaHaptics()
    val accent = MaterialTheme.colorScheme.primary
    var messageText by remember { mutableStateOf("") }

    LaunchedEffect(bugReportState.statusMessage) {
        if (bugReportState.statusMessage == "sent") {
            messageText = ""
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
        icon = {
            Icon(
                imageVector = Icons.Rounded.Flag,
                contentDescription = strings.bugReportDialogTitle,
                tint = accent,
            )
        },
        title = {
            Text(
                text = strings.bugReportDialogTitle,
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = strings.bugReportDialogHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = messageText,
                    onValueChange = { messageText = it },
                    label = { Text(strings.bugReportInputLabel) },
                    placeholder = { Text(strings.bugReportInputPlaceholder) },
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bug_report_message_input"),
                )
                if (bugReportState.statusMessage == "sent") {
                    Text(
                        text = if (bugReportState.savedOfflineOnly) {
                            strings.bugReportSavedOfflineNote
                        } else {
                            strings.bugReportSentSuccess
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = LiquidMint,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("bug_report_status_text"),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    haptics.confirm()
                    onSubmit(messageText)
                },
                enabled = messageText.isNotBlank() && !bugReportState.isSubmitting,
                colors = ButtonDefaults.buttonColors(
                    containerColor = accent,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.testTag("bug_report_submit_button"),
            ) {
                if (bugReportState.isSubmitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(strings.bugReportSendingLabel)
                } else {
                    Text(strings.bugReportSendButton)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.close)
            }
        },
    )
}

