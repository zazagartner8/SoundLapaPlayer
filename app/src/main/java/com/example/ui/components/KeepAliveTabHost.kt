package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import com.example.ui.SoundLapaTab
import kotlinx.coroutines.delay

private val TabSlideEaseOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

private fun tabOrderIndex(tab: SoundLapaTab): Int = when (tab) {
    SoundLapaTab.HOME -> 0
    SoundLapaTab.SEARCH -> 1
    SoundLapaTab.LIBRARY -> 2
}

/**
 * Isolated state holder for the 3 primary bottom-bar tabs (Home, Search, Library).
 *
 * Keeping tab selection inside a [Stable] holder read ONLY by [KeepAliveMainTabHost] and the
 * navigation bar prevents the entire root app shell (and [TopBannerVideo]) from recomposing
 * whenever the user switches tabs.
 */
@Stable
class MainTabNavController(initialTab: SoundLapaTab = SoundLapaTab.HOME) {
    var selectedTab by mutableStateOf(initialTab)
        private set

    var previousTab by mutableStateOf(initialTab)
        private set

    var transitionEpoch by mutableIntStateOf(0)
        private set

    var mountedTabs by mutableStateOf(setOf(initialTab))
        private set

    fun selectTab(target: SoundLapaTab) {
        if (target !in mountedTabs) {
            mountedTabs = mountedTabs + target
        }
        if (target == selectedTab) return
        previousTab = selectedTab
        selectedTab = target
        transitionEpoch += 1
    }

    fun prewarmTab(tab: SoundLapaTab) {
        if (tab !in mountedTabs) {
            mountedTabs = mountedTabs + tab
        }
    }

    internal fun markTransitionSettled() {
        previousTab = selectedTab
    }

    companion object {
        val Saver: Saver<MainTabNavController, String> = Saver(
            save = { it.selectedTab.name },
            restore = { savedName ->
                val tab = runCatching { SoundLapaTab.valueOf(savedName) }
                    .getOrDefault(SoundLapaTab.HOME)
                MainTabNavController(initialTab = tab)
            },
        )
    }
}

@Composable
fun rememberMainTabNavController(
    initialTab: SoundLapaTab = SoundLapaTab.HOME,
): MainTabNavController = rememberSaveable(saver = MainTabNavController.Saver) {
    MainTabNavController(initialTab = initialTab)
}

/**
 * Keep-alive 3-tab container with zero-recomposition, zero-FBO GPU RenderNode slide transitions.
 *
 * Why this eliminates tab-switch animation lag:
 * 1. Visited (and post-startup pre-warmed) tabs stay composed & measured in memory instead of
 *    being destroyed and rebuilt from scratch on Frame 0 (as [NavHost] does).
 * 2. Tab selection & slide progress are never read in [KeepAliveMainTabHost] composition or
 *    measure — only inside `Modifier.layout` placement and `placeWithLayer` graphicsLayer lambdas,
 *    giving 0 recompositions and 0 measure passes across the entire 240ms slide.
 * 3. Outgoing and incoming tabs slide contiguously side-by-side (`-dir * width * p` and
 *    `dir * width * (1 - p)`) with `alpha = 1f`, eliminating full-screen offscreen FBO allocations,
 *    RenderTarget switches, and double fill-rate overdraw on Android GPUs.
 * 4. [activeEpoch] guarantees `p = 0f` immediately on Frame 0 before the coroutine starts,
 *    eliminating any 1-frame flash.
 * 5. Offscreen hidden tabs skip placement (`placeable.place` is not called), giving 0 GPU draw
 *    calls and 0 touch hit-testing while keeping their `LazyColumn` pools & Coil painters warm.
 */
@Composable
fun KeepAliveMainTabHost(
    controller: MainTabNavController,
    isStartupReady: Boolean,
    modifier: Modifier = Modifier,
    homeContent: @Composable () -> Unit,
    searchContent: @Composable () -> Unit,
    libraryContent: @Composable (isTabActiveProvider: () -> Boolean) -> Unit,
) {
    val slideProgress = remember { Animatable(1f) }
    val activeEpoch = remember { mutableIntStateOf(controller.transitionEpoch) }

    // Isolated leaf side-effects (BackHandler, IME focus clear, slide coroutine) so reading
    // controller.selectedTab / transitionEpoch NEVER recomposes KeepAliveMainTabHost or its tabs.
    MainTabHostEffects(
        controller = controller,
        isStartupReady = isStartupReady,
        slideProgress = slideProgress,
        activeEpoch = activeEpoch,
    )

    val allTabs = remember {
        listOf(SoundLapaTab.HOME, SoundLapaTab.SEARCH, SoundLapaTab.LIBRARY)
    }
    val isLibraryActiveProvider = remember(controller) {
        { controller.selectedTab == SoundLapaTab.LIBRARY }
    }

    // Only reads controller.mountedTabs in composition (changes at most twice post-startup).
    val mountedTabs = controller.mountedTabs

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds(),
    ) {
        allTabs.forEach { tab ->
            if (tab in mountedTabs) {
                key(tab) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .layout { measurable, constraints ->
                                // Measure does NOT read selectedTab / slideProgress -> 0 re-measures on tab switch!
                                val placeable = measurable.measure(constraints)
                                layout(placeable.width, placeable.height) {
                                    val toTab = controller.selectedTab
                                    val fromTab = controller.previousTab
                                    val isAnimating = fromTab != toTab

                                    when {
                                        !isAnimating && tab == toTab -> {
                                            // At rest: plain zero-overhead direct placement
                                            placeable.place(0, 0)
                                        }
                                        isAnimating && tab == toTab -> {
                                            val dir = if (tabOrderIndex(toTab) >= tabOrderIndex(fromTab)) 1f else -1f
                                            val widthF = placeable.width.toFloat()
                                            val targetEpoch = controller.transitionEpoch
                                            placeable.placeWithLayer(0, 0, zIndex = 1f) {
                                                val p = if (activeEpoch.intValue != targetEpoch) 0f else slideProgress.value
                                                translationX = dir * widthF * (1f - p)
                                            }
                                        }
                                        isAnimating && tab == fromTab -> {
                                            val dir = if (tabOrderIndex(toTab) >= tabOrderIndex(fromTab)) 1f else -1f
                                            val widthF = placeable.width.toFloat()
                                            val targetEpoch = controller.transitionEpoch
                                            placeable.placeWithLayer(0, 0, zIndex = 0f) {
                                                val p = if (activeEpoch.intValue != targetEpoch) 0f else slideProgress.value
                                                translationX = -dir * widthF * p
                                            }
                                        }
                                        else -> {
                                            // Hidden tab: do not place -> 0 GPU draw calls, 0 touch hit-testing,
                                            // while Compose slot tree & LazyListState stay 100% warm in memory!
                                        }
                                    }
                                }
                            },
                    ) {
                        when (tab) {
                            SoundLapaTab.HOME -> homeContent()
                            SoundLapaTab.SEARCH -> searchContent()
                            SoundLapaTab.LIBRARY -> libraryContent(isLibraryActiveProvider)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MainTabHostEffects(
    controller: MainTabNavController,
    isStartupReady: Boolean,
    slideProgress: Animatable<Float, AnimationVector1D>,
    activeEpoch: MutableIntState,
) {
    val focusManager = LocalFocusManager.current
    val currentTab = controller.selectedTab
    val epoch = controller.transitionEpoch

    // Return to Home on system Back from Search or Library
    BackHandler(enabled = currentTab != SoundLapaTab.HOME) {
        controller.selectTab(SoundLapaTab.HOME)
    }

    // Dismiss search keyboard cleanly when leaving Search
    LaunchedEffect(currentTab) {
        if (currentTab != SoundLapaTab.SEARCH) {
            focusManager.clearFocus(force = true)
        }
    }

    // Quietly pre-warm Search and Library after startup settles so even the very first tap is instant
    LaunchedEffect(isStartupReady) {
        if (isStartupReady) {
            delay(500L)
            controller.prewarmTab(SoundLapaTab.SEARCH)
            delay(450L)
            controller.prewarmTab(SoundLapaTab.LIBRARY)
        }
    }

    // Drive GPU-only horizontal slide when tab changes; activeEpoch prevents any 1-frame flash
    LaunchedEffect(epoch) {
        if (controller.previousTab != controller.selectedTab) {
            slideProgress.snapTo(0f)
            activeEpoch.intValue = epoch
            slideProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 240, easing = TabSlideEaseOut),
            )
            controller.markTransitionSettled()
        } else if (slideProgress.value < 1f) {
            slideProgress.snapTo(1f)
            activeEpoch.intValue = epoch
        }
    }
}
