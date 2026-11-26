package com.example.ui.theme

import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import com.example.data.remote.FullStreamResolver
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * When true (e.g. Battery Saver is enabled), expressive motion uses tighter, shorter springs
 * and suppresses decorative ambient motion while preserving crisp interaction feedback.
 */
val LocalReducedMotion = staticCompositionLocalOf { false }

/**
 * Centralized Material 3 Expressive spring physics tokens for SoundLap.
 * Spatial springs govern position/scale/size motion; Effects springs govern alpha/color.
 */
object SoundLapMotion {
    fun <T> spatialFast() = spring<T>(
        dampingRatio = 0.78f,
        stiffness = 620f,
    )

    fun <T> spatialDefault() = spring<T>(
        dampingRatio = 0.76f,
        stiffness = 380f,
    )

    fun <T> spatialBouncy() = spring<T>(
        dampingRatio = 0.66f,
        stiffness = 460f,
    )

    fun <T> spatialGentle() = spring<T>(
        dampingRatio = 0.88f,
        stiffness = 320f,
    )

    fun <T> effectsFast() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 900f,
    )

    fun <T> effectsDefault() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 520f,
    )
}

/**
 * Ultra-lightweight GPU-only tactile press scale micro-interaction built on Modifier.Node.
 * - Zero Modifier.composed subcomposition overhead.
 * - Zero eager coroutines or Animatable allocations while idle/scrolling.
 * - Runs strictly on the graphicsLayer placement phase without triggering recompositions.
 */
fun Modifier.expressivePressScale(
    pressedScale: Float = 0.965f,
    enabled: Boolean = true,
): Modifier = if (!enabled) {
    this
} else {
    this then ExpressivePressScaleElement(pressedScale)
}

private data class ExpressivePressScaleElement(
    val pressedScale: Float,
) : ModifierNodeElement<ExpressivePressScaleNode>() {
    override fun create(): ExpressivePressScaleNode = ExpressivePressScaleNode(pressedScale)

    override fun update(node: ExpressivePressScaleNode) {
        node.pressedScale = pressedScale
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "expressivePressScale"
        properties["pressedScale"] = pressedScale
    }
}

private class ExpressivePressScaleNode(
    var pressedScale: Float,
) : Modifier.Node(),
    LayoutModifierNode,
    PointerInputModifierNode,
    CompositionLocalConsumerModifierNode {

    private var scaleAnim: Animatable<Float, *>? = null
    private var animJob: Job? = null
    private var isPressed = false

    private fun animateToScale(target: Float, pressing: Boolean) {
        if (!isAttached) return
        if (currentValueOf(LocalReducedMotion)) return
        val anim = scaleAnim ?: Animatable(1f).also { scaleAnim = it }
        animJob?.cancel()
        animJob = coroutineScope.launch {
            anim.animateTo(
                targetValue = target,
                animationSpec = if (pressing) {
                    tween(durationMillis = 75)
                } else {
                    SoundLapMotion.spatialBouncy()
                },
            )
        }
    }

    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) {
        if (pass != PointerEventPass.Main) return
        when (pointerEvent.type) {
            PointerEventType.Press -> {
                if (!isPressed) {
                    isPressed = true
                    animateToScale(pressedScale, pressing = true)
                }
            }
            PointerEventType.Move -> {
                // If a parent scrollable consumes drag, immediately release press scale so scrolling stays crisp
                if (isPressed && pointerEvent.changes.any { it.isConsumed }) {
                    isPressed = false
                    animateToScale(1f, pressing = false)
                }
            }
            PointerEventType.Release, PointerEventType.Exit -> {
                if (isPressed) {
                    isPressed = false
                    animateToScale(1f, pressing = false)
                }
            }
            else -> Unit
        }
    }

    override fun onCancelPointerInput() {
        if (isPressed) {
            isPressed = false
            animateToScale(1f, pressing = false)
        }
    }

    override fun onDetach() {
        animJob?.cancel()
        animJob = null
        isPressed = false
        super.onDetach()
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            val anim = scaleAnim
            if (anim == null) {
                placeable.place(0, 0)
            } else {
                placeable.placeWithLayer(0, 0) {
                    val s = anim.value
                    scaleX = s
                    scaleY = s
                }
            }
        }
    }
}

private data class LocalFileCheckEntry(
    val checkedAtMs: Long,
    val valid: Boolean,
)

private val localCoverExistsCache = ConcurrentHashMap<String, LocalFileCheckEntry>(128)
private const val LOCAL_COVER_CACHE_TTL_MS = 15_000L

private fun isLocalCoverFileValidCached(file: File): Boolean {
    val path = file.path
    val now = System.currentTimeMillis()
    val cached = localCoverExistsCache[path]
    if (cached != null && (now - cached.checkedAtMs) < LOCAL_COVER_CACHE_TTL_MS) {
        return cached.valid
    }
    val valid = file.exists() && file.length() > 0L
    if (localCoverExistsCache.size > 512) {
        localCoverExistsCache.clear()
    }
    localCoverExistsCache[path] = LocalFileCheckEntry(now, valid)
    return valid
}

/**
 * Unified cover artwork data resolver for Coil ImageRequest.
 * Handles remote http(s) URLs (with artwork URL quality upgrade & optional fallback),
 * content:// and file:// URIs, and local filesystem paths (with cached existence check to avoid main-thread I/O spikes).
 */
fun resolveCoverImageData(
    rawPath: String?,
    dataSaver: Boolean = false,
    useFallbackUrl: Boolean = false,
): Any? {
    val clean = rawPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)) {
        val upgraded = FullStreamResolver.upgradeArtworkUrl(clean, dataSaver = dataSaver) ?: clean
        return if (useFallbackUrl) {
            FullStreamResolver.fallbackArtworkUrl(upgraded) ?: clean
        } else {
            upgraded
        }
    }
    if (clean.startsWith("content://", ignoreCase = true) || clean.startsWith("android.resource://", ignoreCase = true)) {
        return runCatching { Uri.parse(clean) }.getOrNull()
    }
    if (clean.startsWith("file://", ignoreCase = true)) {
        val parsedPath = runCatching { Uri.parse(clean).path }.getOrNull()
        val file = if (!parsedPath.isNullOrBlank()) File(parsedPath) else null
        return if (file != null && isLocalCoverFileValidCached(file)) file else null
    }
    val localFile = File(clean)
    return if (isLocalCoverFileValidCached(localFile)) localFile else null
}
