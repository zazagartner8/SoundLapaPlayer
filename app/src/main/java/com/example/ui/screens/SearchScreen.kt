package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.vector.ImageVector
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.data.local.TrackEntity
import com.example.data.remote.SearchArtistProfile
import com.example.data.remote.SearchPlatform
import com.example.ui.MainUiState
import com.example.ui.components.TrackRowItem
import com.example.ui.components.rememberSoundLapaHaptics
import com.example.ui.i18n.LocalAppStrings

@Composable
fun SearchScreen(
    state: MainUiState,
    onQueryChange: (String) -> Unit,
    onSubmitSearch: (String) -> Unit,
    onClearQuery: () -> Unit,
    onSelectPlatform: (SearchPlatform) -> Unit = {},
    onRemoveHistoryItem: (String) -> Unit,
    onClearHistory: () -> Unit,
    onPlayTrack: (TrackEntity, List<TrackEntity>) -> Unit,
    onToggleLike: (TrackEntity) -> Unit,
    onOpenTrackOptions: (TrackEntity) -> Unit,
    onOpenArtistProfile: (SearchArtistProfile) -> Unit = {},
    bottomContentPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val strings = LocalAppStrings.current
    val haptics = rememberSoundLapaHaptics()
    val focusManager = LocalFocusManager.current
    var isFocused by remember { mutableStateOf(false) }
    var textFieldValue by remember {
        mutableStateOf(
            TextFieldValue(
                text = state.searchQuery,
                selection = TextRange(state.searchQuery.length),
            ),
        )
    }

    LaunchedEffect(state.searchQuery, isFocused) {
        if (!isFocused && state.searchQuery != textFieldValue.text) {
            textFieldValue = TextFieldValue(
                text = state.searchQuery,
                selection = TextRange(state.searchQuery.length),
            )
        }
    }

    val trimmedQuery = textFieldValue.text.trim()

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .padding(horizontal = 16.dp),
        ) {
            Spacer(modifier = Modifier.height(6.dp))

            // Top Search Bar with Firefox-style inline platform selector on the right
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("search_tab_input_card"),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.audius.isSearching) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    Box(modifier = Modifier.weight(1f)) {
                        if (textFieldValue.text.isEmpty()) {
                            Text(
                                text = strings.searchPlaceholder,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = textFieldValue,
                            onValueChange = { next ->
                                val textChanged = next.text != textFieldValue.text
                                textFieldValue = next
                                if (textChanged) {
                                    onQueryChange(next.text)
                                }
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    onSubmitSearch(textFieldValue.text)
                                    focusManager.clearFocus()
                                },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { isFocused = it.isFocused }
                                .onPreviewKeyEvent { keyEvent ->
                                    val isEnterKey = keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter
                                    if (isEnterKey && keyEvent.type == KeyEventType.KeyUp) {
                                        onSubmitSearch(textFieldValue.text)
                                        focusManager.clearFocus()
                                        true
                                    } else {
                                        false
                                    }
                                }
                                .testTag("search_tab_text_field"),
                        )
                    }

                    if (textFieldValue.text.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                haptics.tick()
                                textFieldValue = TextFieldValue("")
                                onClearQuery()
                            },
                            modifier = Modifier
                                .size(32.dp)
                                .testTag("search_tab_clear_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = strings.close,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(22.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                    )

                    SearchPlatformMenuButton(
                        selectedPlatform = state.searchPlatform,
                        allLabel = strings.searchPlatformAll,
                        localLabel = strings.searchPlatformLocal,
                        menuHeader = strings.searchPlatformMenuHeader,
                        selectorContentDescription = strings.searchPlatformSelectorCd,
                        recommendedLabel = strings.searchPlatformRecommended,
                        onSelectPlatform = { platform ->
                            haptics.tick()
                            onSelectPlatform(platform)
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (trimmedQuery.isEmpty()) {
                // Search History below the Search Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = strings.searchHistoryTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (state.settings.searchHistory.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                haptics.tick()
                                onClearHistory()
                            },
                            modifier = Modifier.testTag("clear_search_history_button"),
                        ) {
                            Text(
                                text = strings.clearSearchHistory,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                if (state.settings.searchHistory.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.History,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp),
                            )
                            Text(
                                text = strings.emptySearchHistoryHint,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = bottomContentPadding),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(
                            items = state.settings.searchHistory,
                            key = { "hist_$it" },
                            contentType = { "history_item" },
                        ) { historyQuery ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                    .clickable {
                                        haptics.tick()
                                        textFieldValue = TextFieldValue(
                                            text = historyQuery,
                                            selection = TextRange(historyQuery.length),
                                        )
                                        focusManager.clearFocus()
                                        onSubmitSearch(historyQuery)
                                    }
                                    .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                                    .testTag("search_history_item_$historyQuery"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.History,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = historyQuery,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = {
                                        haptics.tick()
                                        onRemoveHistoryItem(historyQuery)
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize(),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = strings.close,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                // Fast Search Results
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = strings.searchResultsHeader,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (state.searchPlatform != SearchPlatform.ALL) {
                        val badgeLabel = searchPlatformLabel(
                            platform = state.searchPlatform,
                            allLabel = strings.searchPlatformAll,
                            localLabel = strings.searchPlatformLocal,
                        )
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ) {
                            Text(
                                text = badgeLabel,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                if (state.searchScreenResults.isEmpty() && state.searchArtistProfiles.isEmpty() && !state.audius.isSearching) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = strings.nothingFound,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = strings.nothingFoundHint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    val currentOnPlayTrack by rememberUpdatedState(onPlayTrack)
                    val currentOnToggleLike by rememberUpdatedState(onToggleLike)
                    val currentOnOpenTrackOptions by rememberUpdatedState(onOpenTrackOptions)
                    val currentOnOpenArtistProfile by rememberUpdatedState(onOpenArtistProfile)
                    val latestSearchResults by rememberUpdatedState(state.searchScreenResults)
                    val resultsListState = rememberLazyListState()
                    val firstArtistId = state.searchArtistProfiles.firstOrNull()?.id
                    LaunchedEffect(trimmedQuery, firstArtistId) {
                        if (trimmedQuery.isNotBlank() && firstArtistId != null) {
                            resultsListState.scrollToItem(0)
                        }
                    }
                    LazyColumn(
                        state = resultsListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = bottomContentPadding),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            items = state.searchArtistProfiles,
                            key = { "artist_${it.id}" },
                            contentType = { "artist_profile" },
                        ) { profile ->
                            val latestProfile by rememberUpdatedState(profile)
                            val onArtistClick = remember(profile.id) {
                                {
                                    haptics.tick()
                                    focusManager.clearFocus()
                                    currentOnOpenArtistProfile(latestProfile)
                                }
                            }
                            ArtistSearchResultCard(
                                profile = profile,
                                subtitle = "${strings.artistSearchProfileSubtitle} • ${profile.sourceLabel}",
                                onClick = onArtistClick,
                                modifier = Modifier.animateItem(
                                    fadeInSpec = tween(180),
                                    placementSpec = spring(
                                        dampingRatio = 0.85f,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                ),
                            )
                        }

                        items(
                            items = state.searchScreenResults,
                            key = { "search_${it.id}" },
                            contentType = { "track_row" },
                        ) { track ->
                            val isCurrent = state.playback.currentTrackId == track.id
                            val latestTrack by rememberUpdatedState(track)
                            val onPlay = remember(track.id) {
                                {
                                    haptics.tap()
                                    focusManager.clearFocus()
                                    currentOnPlayTrack(latestTrack, latestSearchResults)
                                }
                            }
                            val onLike = remember(track.id) {
                                {
                                    haptics.confirm()
                                    currentOnToggleLike(latestTrack)
                                }
                            }
                            val onMore = remember(track.id) {
                                {
                                    haptics.tick()
                                    currentOnOpenTrackOptions(latestTrack)
                                }
                            }
                            TrackRowItem(
                                track = track,
                                isCurrentTrack = isCurrent,
                                isPlaying = isCurrent && state.playback.isPlaying,
                                onPlayClick = onPlay,
                                onLikeClick = onLike,
                                onMoreClick = onMore,
                                modifier = Modifier.animateItem(
                                    fadeInSpec = tween(180),
                                    placementSpec = spring(
                                        dampingRatio = 0.85f,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistSearchResultCard(
    profile: SearchArtistProfile,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val primary = MaterialTheme.colorScheme.primary
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
            .testTag("search_artist_card_${profile.id}"),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.68f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(primary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                var avatarLoadFailed by remember(profile.avatarUrl) { mutableStateOf(false) }
                if (!profile.avatarUrl.isNullOrBlank() && !avatarLoadFailed) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(profile.avatarUrl)
                            .size(160)
                            .allowHardware(true)
                            .crossfade(false)
                            .build(),
                        contentDescription = profile.name,
                        contentScale = ContentScale.Crop,
                        onError = { avatarLoadFailed = true },
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        tint = primary,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = profile.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = profile.name,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun searchPlatformLabel(
    platform: SearchPlatform,
    allLabel: String,
    localLabel: String,
): String = when (platform) {
    SearchPlatform.ALL -> allLabel
    SearchPlatform.YOUTUBE_MUSIC -> "YouTube Music"
    SearchPlatform.SOUNDCLOUD -> "SoundCloud"
    SearchPlatform.DEEZER -> "Deezer"
    SearchPlatform.AUDIUS -> "Audius"
    SearchPlatform.LOCAL -> localLabel
}

private fun searchPlatformIcon(platform: SearchPlatform): ImageVector = when (platform) {
    SearchPlatform.ALL -> Icons.Rounded.Public
    SearchPlatform.YOUTUBE_MUSIC -> Icons.Rounded.PlayCircle
    SearchPlatform.SOUNDCLOUD -> Icons.Rounded.CloudQueue
    SearchPlatform.DEEZER -> Icons.Rounded.GraphicEq
    SearchPlatform.AUDIUS -> Icons.Rounded.Album
    SearchPlatform.LOCAL -> Icons.Rounded.LibraryMusic
}

@Composable
private fun SearchPlatformMenuButton(
    selectedPlatform: SearchPlatform,
    allLabel: String,
    localLabel: String,
    menuHeader: String,
    selectorContentDescription: String,
    recommendedLabel: String,
    onSelectPlatform: (SearchPlatform) -> Unit,
    modifier: Modifier = Modifier,
) {
    val platforms = remember { SearchPlatform.entries }
    var expanded by remember { mutableStateOf(false) }
    val isFiltered = selectedPlatform != SearchPlatform.ALL
    val arrowRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(180),
        label = "platform_dropdown_chevron",
    )
    val buttonBg by animateColorAsState(
        targetValue = if (isFiltered || expanded) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
        } else {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.65f)
        },
        animationSpec = tween(180),
        label = "platform_btn_bg",
    )
    val buttonBorder by animateColorAsState(
        targetValue = if (isFiltered || expanded) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        },
        animationSpec = tween(180),
        label = "platform_btn_border",
    )
    val selectedLabel = searchPlatformLabel(selectedPlatform, allLabel, localLabel)

    Box(modifier = modifier) {
        Surface(
            onClick = { expanded = !expanded },
            shape = CircleShape,
            color = buttonBg,
            contentColor = MaterialTheme.colorScheme.primary,
            border = BorderStroke(1.dp, buttonBorder),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("search_platform_menu_button"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Icon(
                    imageVector = searchPlatformIcon(selectedPlatform),
                    contentDescription = "$selectorContentDescription: $selectedLabel",
                    tint = if (isFiltered || expanded) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(18.dp),
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = if (isFiltered || expanded) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier
                        .size(16.dp)
                        .rotate(arrowRotation),
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(20.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .widthIn(min = 228.dp)
                .testTag("search_platform_dropdown_menu"),
        ) {
            Text(
                text = menuHeader,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                modifier = Modifier.padding(bottom = 4.dp),
            )
            platforms.forEach { platform ->
                val isSelected = platform == selectedPlatform
                val label = searchPlatformLabel(platform, allLabel, localLabel)
                DropdownMenuItem(
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (platform == SearchPlatform.YOUTUBE_MUSIC) {
                                Text(
                                    text = recommendedLabel,
                                    fontSize = 10.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                    maxLines = 1,
                                    modifier = Modifier.testTag("search_platform_ytm_recommended_label"),
                                )
                            }
                        }
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = searchPlatformIcon(platform),
                            contentDescription = null,
                            tint = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(19.dp),
                        )
                    },
                    trailingIcon = if (isSelected) {
                        {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        null
                    },
                    onClick = {
                        expanded = false
                        onSelectPlatform(platform)
                    },
                    modifier = Modifier.testTag("search_platform_${platform.id}"),
                )
            }
        }
    }
}


