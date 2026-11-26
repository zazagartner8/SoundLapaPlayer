package com.example.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.example.R
import kotlin.math.roundToInt

/**
 * Pre-baked offscreen raster sprites for the iOS-style Liquid Glass bottom navigation bar.
 * - [capsuleBitmap], [lensBitmap], [iconGlowBitmap]: used during active touch/drag/glide.
 * - [frozenTabBitmaps]: 3 pre-composited static snapshots (one per tab index 0..2) drawn as
 *   a single flat `drawImage` call when the navigation bar is idle/untouched (zero animations,
 *   zero per-frame shaders, zero child recompositions until the user touches the bar).
 */
@Immutable
internal data class NavBarGlassSprites(
    val capsuleBitmap: ImageBitmap,
    val lensBitmap: ImageBitmap,
    val iconGlowBitmap: ImageBitmap,
    val frozenTabBitmaps: List<ImageBitmap>,
    val capsulePadPx: Int,
    val lensPadPx: Int,
)

internal data class NavBarGlassSpriteKey(
    val capsuleWidthPx: Int,
    val capsuleHeightPx: Int,
    val pillWidthPx: Int,
    val pillHeightPx: Int,
    val glowSizePx: Int,
    val isDark: Boolean,
    val isAmoled: Boolean,
    val quantizedAccentArgb: Int,
    val unselectedIconArgb: Int,
    val densityBucket: Int,
)

internal object NavBarGlassSpriteCache {
    private val cache = object : LruCache<NavBarGlassSpriteKey, NavBarGlassSprites>(4) {}

    // Muted lens tint factor (~40% softer color & glow than original intense fill)
    internal const val LENS_COLOR_INTENSITY_FACTOR: Float = 0.60f

    fun clear() {
        synchronized(cache) {
            cache.evictAll()
        }
    }

    fun quantizeAccentArgb(color: Color): Int {
        val argb = color.toArgb()
        val a = argb ushr 24 and 0xFF
        val r = (argb ushr 16 and 0xFF) and 0xF8
        val g = (argb ushr 8 and 0xFF) and 0xF8
        val b = (argb and 0xFF) and 0xF8
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun getOrBake(
        context: Context?,
        capsuleWidthPx: Int,
        capsuleHeightPx: Int,
        pillWidthPx: Int,
        pillHeightPx: Int,
        glowSizePx: Int,
        isDark: Boolean,
        isAmoled: Boolean,
        accent: Color,
        unselectedIconColor: Color,
        density: Float,
    ): NavBarGlassSprites {
        val safeCapW = capsuleWidthPx.coerceAtLeast(1)
        val safeCapH = capsuleHeightPx.coerceAtLeast(1)
        val safePillW = pillWidthPx.coerceAtLeast(1)
        val safePillH = pillHeightPx.coerceAtLeast(1)
        val safeGlow = glowSizePx.coerceAtLeast(1)
        val safeDensity = density.coerceAtLeast(0.5f)
        val quantized = quantizeAccentArgb(accent)
        val unselectedArgb = unselectedIconColor.toArgb()
        val key = NavBarGlassSpriteKey(
            capsuleWidthPx = safeCapW,
            capsuleHeightPx = safeCapH,
            pillWidthPx = safePillW,
            pillHeightPx = safePillH,
            glowSizePx = safeGlow,
            isDark = isDark,
            isAmoled = isAmoled,
            quantizedAccentArgb = quantized,
            unselectedIconArgb = unselectedArgb,
            densityBucket = (safeDensity * 100f).toInt(),
        )
        synchronized(cache) {
            cache.get(key)?.let { return it }
        }
        val baked = bakeSprites(
            context = context,
            capsuleWidthPx = safeCapW,
            capsuleHeightPx = safeCapH,
            pillWidthPx = safePillW,
            pillHeightPx = safePillH,
            glowSizePx = safeGlow,
            isDark = isDark,
            isAmoled = isAmoled,
            accent = Color(quantized),
            unselectedIconArgb = unselectedArgb,
            density = safeDensity,
        )
        synchronized(cache) {
            cache.put(key, baked)
        }
        return baked
    }

    private fun bakeSprites(
        context: Context?,
        capsuleWidthPx: Int,
        capsuleHeightPx: Int,
        pillWidthPx: Int,
        pillHeightPx: Int,
        glowSizePx: Int,
        isDark: Boolean,
        isAmoled: Boolean,
        accent: Color,
        unselectedIconArgb: Int,
        density: Float,
    ): NavBarGlassSprites {
        val capsulePadPx = (18f * density).toInt().coerceAtLeast(8)
        val lensPadPx = (11f * density).toInt().coerceAtLeast(6)

        val capsuleRaw = bakeCapsuleRawBitmap(
            widthPx = capsuleWidthPx,
            heightPx = capsuleHeightPx,
            padPx = capsulePadPx,
            isDark = isDark,
            isAmoled = isAmoled,
            accent = accent,
            density = density,
        )
        val lensRaw = bakeLensRawBitmap(
            widthPx = pillWidthPx,
            heightPx = pillHeightPx,
            padPx = lensPadPx,
            isDark = isDark,
            isAmoled = isAmoled,
            accent = accent,
            density = density,
        )
        val glowRaw = bakeIconGlowRawBitmap(
            sizePx = glowSizePx,
            accent = accent,
        )

        val frozenList = List(3) { selectedIdx ->
            bakeFrozenCompositeBitmap(
                context = context,
                capsuleRaw = capsuleRaw,
                lensRaw = lensRaw,
                glowRaw = glowRaw,
                capsuleWidthPx = capsuleWidthPx,
                capsuleHeightPx = capsuleHeightPx,
                capsulePadPx = capsulePadPx,
                lensPadPx = lensPadPx,
                selectedIndex = selectedIdx,
                accentArgb = accent.toArgb(),
                unselectedIconArgb = unselectedIconArgb,
                density = density,
            ).asImageBitmap()
        }

        return NavBarGlassSprites(
            capsuleBitmap = capsuleRaw.asImageBitmap(),
            lensBitmap = lensRaw.asImageBitmap(),
            iconGlowBitmap = glowRaw.asImageBitmap(),
            frozenTabBitmaps = frozenList,
            capsulePadPx = capsulePadPx,
            lensPadPx = lensPadPx,
        )
    }

    private fun bakeFrozenCompositeBitmap(
        context: Context?,
        capsuleRaw: Bitmap,
        lensRaw: Bitmap,
        glowRaw: Bitmap,
        capsuleWidthPx: Int,
        capsuleHeightPx: Int,
        capsulePadPx: Int,
        lensPadPx: Int,
        selectedIndex: Int,
        accentArgb: Int,
        unselectedIconArgb: Int,
        density: Float,
    ): Bitmap {
        val composite = Bitmap.createBitmap(capsuleRaw.width, capsuleRaw.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(composite)
        val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // 1. Draw capsule layer
        canvas.drawBitmap(capsuleRaw, 0f, 0f, bitmapPaint)

        // 2. Inner track coordinates matching LiquidBottomNavBar padding (7dp H, 6dp V, 4dp pill inset)
        val innerPadHPx = 7f * density
        val innerPadVPx = 6f * density
        val innerWidthPx = (capsuleWidthPx - innerPadHPx * 2f).coerceAtLeast(1f)
        val innerHeightPx = (capsuleHeightPx - innerPadVPx * 2f).coerceAtLeast(1f)
        val slotWidthPx = innerWidthPx / 3f
        val pillInsetPx = 4f * density

        val trackLeft = capsulePadPx + innerPadHPx
        val trackTop = capsulePadPx + innerPadVPx
        val lensLeft = trackLeft + selectedIndex * slotWidthPx + pillInsetPx - lensPadPx
        val lensTop = trackTop - lensPadPx

        // 3. Draw muted lens sprite at selected tab slot
        canvas.drawBitmap(lensRaw, lensLeft, lensTop, bitmapPaint)

        // 4. Draw soft radial glow centered under selected icon
        val activeCenterX = trackLeft + (selectedIndex + 0.5f) * slotWidthPx
        val activeCenterY = trackTop + innerHeightPx / 2f
        canvas.drawBitmap(
            glowRaw,
            activeCenterX - glowRaw.width / 2f,
            activeCenterY - glowRaw.height / 2f,
            bitmapPaint,
        )

        // 5. Draw all 3 navigation icons statically (identical size, tint, scale, and -2dp lift)
        if (context != null) {
            val iconPairs = arrayOf(
                R.drawable.ic_nav_home_filled to R.drawable.ic_nav_home_outline,
                R.drawable.ic_nav_search_filled to R.drawable.ic_nav_search_outline,
                R.drawable.ic_nav_library_filled to R.drawable.ic_nav_library_outline,
            )
            val baseIconPx = 24f * density
            val liftPx = -2f * density
            for (idx in 0 until 3) {
                val isSelected = idx == selectedIndex
                @DrawableRes val resId = if (isSelected) iconPairs[idx].first else iconPairs[idx].second
                val drawable = runCatching { ContextCompat.getDrawable(context, resId)?.mutate() }.getOrNull()
                    ?: continue
                val scale = if (isSelected) 1.14f else 0.94f
                val iconSize = (baseIconPx * scale).roundToInt().coerceAtLeast(1)
                val cx = trackLeft + (idx + 0.5f) * slotWidthPx
                val cy = trackTop + innerHeightPx / 2f + (if (isSelected) liftPx else 0f)
                val left = (cx - iconSize / 2f).roundToInt()
                val top = (cy - iconSize / 2f).roundToInt()
                drawable.setBounds(left, top, left + iconSize, top + iconSize)
                drawable.colorFilter = PorterDuffColorFilter(
                    if (isSelected) accentArgb else unselectedIconArgb,
                    PorterDuff.Mode.SRC_IN,
                )
                drawable.draw(canvas)
            }
        }

        return composite
    }

    private fun bakeCapsuleRawBitmap(
        widthPx: Int,
        heightPx: Int,
        padPx: Int,
        isDark: Boolean,
        isAmoled: Boolean,
        accent: Color,
        density: Float,
    ): Bitmap {
        val totalW = widthPx + padPx * 2
        val totalH = heightPx + padPx * 2
        val bitmap = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val padF = padPx.toFloat()
        val pillRect = RectF(padF, padF, padF + widthPx, padF + heightPx)
        val cornerRadius = heightPx / 2f

        // 1. Pre-baked soft 3D capsule drop shadow + subtle accent halo
        val ambientShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = when {
                isAmoled -> accent.copy(alpha = 0.16f).toArgb()
                isDark -> Color.Black.copy(alpha = 0.54f).toArgb()
                else -> accent.copy(alpha = 0.13f).toArgb()
            }
            val blurR = (if (isAmoled) 6.5f else if (isDark) 13f else 11f) * density
            maskFilter = BlurMaskFilter(blurR.coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
        }
        val ambientRect = RectF(pillRect).apply {
            offset(0f, (if (isAmoled) 2.5f else 4.5f) * density)
        }
        canvas.drawRoundRect(ambientRect, cornerRadius, cornerRadius, ambientShadowPaint)

        val spotShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = accent.copy(alpha = if (isAmoled) 0.13f else 0.15f).toArgb()
            val blurR = (if (isAmoled) 5f else 9.5f) * density
            maskFilter = BlurMaskFilter(blurR.coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
        }
        val spotRect = RectF(pillRect).apply {
            offset(0f, (if (isAmoled) 3.5f else 6f) * density)
        }
        canvas.drawRoundRect(spotRect, cornerRadius, cornerRadius, spotShadowPaint)

        // 2. Capsule base glass gradient
        val baseColors = when {
            isAmoled -> intArrayOf(
                Color(0xFF191922).toArgb(),
                Color(0xFF0A0A0F).toArgb(),
                Color(0xFF050508).toArgb(),
            )
            isDark -> intArrayOf(
                lerp(Color(0xFF28253A), accent, 0.08f).copy(alpha = 0.94f).toArgb(),
                Color(0xFF171523).copy(alpha = 0.95f).toArgb(),
                Color(0xFF100E19).copy(alpha = 0.97f).toArgb(),
            )
            else -> intArrayOf(
                Color(0xFFFFFFFF).copy(alpha = 0.96f).toArgb(),
                Color(0xFFF6F5FB).copy(alpha = 0.95f).toArgb(),
                Color(0xFFECEAF5).copy(alpha = 0.96f).toArgb(),
            )
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                0f,
                pillRect.top,
                0f,
                pillRect.bottom,
                baseColors,
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, fillPaint)

        // 3. Subtle glossy top-dome glass reflection clipped inside capsule
        val clipPath = Path().apply {
            addRoundRect(pillRect, cornerRadius, cornerRadius, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(clipPath)
        val domeHeight = 26f * density
        val domeRect = RectF(pillRect.left, pillRect.top, pillRect.right, pillRect.top + domeHeight)
        val domePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                0f,
                domeRect.top,
                0f,
                domeRect.bottom,
                intArrayOf(
                    Color.White.copy(alpha = if (isDark || isAmoled) 0.10f else 0.58f).toArgb(),
                    Color.Transparent.toArgb(),
                ),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(domeRect, domePaint)
        canvas.restore()

        // 4. 1dp optical rim border
        val rimColors = when {
            isAmoled -> intArrayOf(
                Color.White.copy(alpha = 0.28f).toArgb(),
                accent.copy(alpha = 0.12f).toArgb(),
                Color.White.copy(alpha = 0.08f).toArgb(),
            )
            isDark -> intArrayOf(
                Color.White.copy(alpha = 0.26f).toArgb(),
                accent.copy(alpha = 0.11f).toArgb(),
                Color.Black.copy(alpha = 0.36f).toArgb(),
            )
            else -> intArrayOf(
                Color.White.copy(alpha = 0.98f).toArgb(),
                accent.copy(alpha = 0.13f).toArgb(),
                Color.Black.copy(alpha = 0.10f).toArgb(),
            )
        }
        val strokeW = (1f * density).coerceAtLeast(1f)
        val strokeRect = RectF(pillRect).apply { inset(strokeW / 2f, strokeW / 2f) }
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeW
            shader = LinearGradient(
                0f,
                strokeRect.top,
                0f,
                strokeRect.bottom,
                rimColors,
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(strokeRect, strokeRect.height() / 2f, strokeRect.height() / 2f, rimPaint)

        return bitmap
    }

    private fun bakeLensRawBitmap(
        widthPx: Int,
        heightPx: Int,
        padPx: Int,
        isDark: Boolean,
        isAmoled: Boolean,
        accent: Color,
        density: Float,
    ): Bitmap {
        val totalW = widthPx + padPx * 2
        val totalH = heightPx + padPx * 2
        val bitmap = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val padF = padPx.toFloat()
        val lensRect = RectF(padF, padF, padF + widthPx, padF + heightPx)
        val cornerRadius = heightPx / 2f
        val k = LENS_COLOR_INTENSITY_FACTOR

        // 1. Pre-baked luminous 3D floating lens shadow / glow halo (~40% softer color)
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = accent.copy(alpha = (if (isAmoled) 0.36f else 0.44f) * k).toArgb()
            val blurR = (if (isAmoled) 5.5f else 8.5f) * density
            maskFilter = BlurMaskFilter(blurR.coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
        }
        val shadowRect = RectF(lensRect).apply {
            offset(0f, (if (isAmoled) 2f else 3f) * density)
        }
        canvas.drawRoundRect(shadowRect, cornerRadius, cornerRadius, shadowPaint)

        // 2. Refined translucent Liquid Glass lens fill (~40% less pronounced accent tint)
        val fillColors = when {
            isAmoled -> intArrayOf(
                lerp(accent, Color.White, 0.44f).copy(alpha = 0.36f * k).toArgb(),
                accent.copy(alpha = 0.22f * k).toArgb(),
                lerp(accent, Color.White, 0.18f).copy(alpha = 0.14f * k).toArgb(),
            )
            isDark -> intArrayOf(
                lerp(accent, Color.White, 0.46f).copy(alpha = 0.38f * k).toArgb(),
                accent.copy(alpha = 0.22f * k).toArgb(),
                lerp(accent, Color.White, 0.20f).copy(alpha = 0.14f * k).toArgb(),
            )
            else -> intArrayOf(
                Color.White.copy(alpha = 0.74f).toArgb(),
                lerp(accent, Color.White, 0.65f).copy(alpha = 0.34f * k).toArgb(),
                accent.copy(alpha = 0.16f * k).toArgb(),
            )
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                0f,
                lensRect.top,
                0f,
                lensRect.bottom,
                fillColors,
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(lensRect, cornerRadius, cornerRadius, fillPaint)

        // Clip specular highlights cleanly inside the lens
        val clipPath = Path().apply {
            addRoundRect(lensRect, cornerRadius, cornerRadius, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(clipPath)

        // 3. Top optical specular catch-light arc (crisp glass shine preserved)
        val topArcW = widthPx * 0.78f
        val topArcH = 15f * density
        val topArcLeft = lensRect.left + (widthPx - topArcW) / 2f
        val topArcTop = lensRect.top + 2f * density
        val topArcRect = RectF(topArcLeft, topArcTop, topArcLeft + topArcW, topArcTop + topArcH)
        val topArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                0f,
                topArcRect.top,
                0f,
                topArcRect.bottom,
                intArrayOf(
                    Color.White.copy(alpha = if (isDark || isAmoled) 0.24f else 0.68f).toArgb(),
                    Color.Transparent.toArgb(),
                ),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(topArcRect, topArcH / 2f, topArcH / 2f, topArcPaint)

        // 4. Subtle bottom refraction sheen (~40% calmer accent)
        val botArcW = widthPx * 0.58f
        val botArcH = 8f * density
        val botArcLeft = lensRect.left + (widthPx - botArcW) / 2f
        val botArcBottom = lensRect.bottom - 2f * density
        val botArcRect = RectF(botArcLeft, botArcBottom - botArcH, botArcLeft + botArcW, botArcBottom)
        val botArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                0f,
                botArcRect.top,
                0f,
                botArcRect.bottom,
                intArrayOf(
                    Color.Transparent.toArgb(),
                    accent.copy(alpha = (if (isDark || isAmoled) 0.26f else 0.18f) * k).toArgb(),
                ),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(botArcRect, botArcH / 2f, botArcH / 2f, botArcPaint)
        canvas.restore()

        // 5. Crisp 1dp optical bevel border (~40% softer accent mid-stop)
        val borderColors = intArrayOf(
            Color.White.copy(alpha = if (isDark || isAmoled) 0.44f else 0.88f).toArgb(),
            accent.copy(alpha = (if (isDark || isAmoled) 0.38f else 0.32f) * k).toArgb(),
            Color.White.copy(alpha = if (isDark || isAmoled) 0.14f else 0.42f).toArgb(),
        )
        val strokeW = (1f * density).coerceAtLeast(1f)
        val strokeRect = RectF(lensRect).apply { inset(strokeW / 2f, strokeW / 2f) }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeW
            shader = LinearGradient(
                0f,
                strokeRect.top,
                0f,
                strokeRect.bottom,
                borderColors,
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(strokeRect, strokeRect.height() / 2f, strokeRect.height() / 2f, borderPaint)

        return bitmap
    }

    private fun bakeIconGlowRawBitmap(
        sizePx: Int,
        accent: Color,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val center = sizePx / 2f
        val k = LENS_COLOR_INTENSITY_FACTOR
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = RadialGradient(
                center,
                center,
                center.coerceAtLeast(1f),
                intArrayOf(
                    accent.copy(alpha = 0.30f * k).toArgb(),
                    accent.copy(alpha = 0.06f * k).toArgb(),
                    Color.Transparent.toArgb(),
                ),
                floatArrayOf(0f, 0.58f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(center, center, center, paint)
        return bitmap
    }
}

@Composable
internal fun rememberNavBarGlassSprites(
    capsuleWidthPx: Int,
    capsuleHeightPx: Int,
    pillWidthPx: Int,
    pillHeightPx: Int,
    glowSizePx: Int,
    isDark: Boolean,
    isAmoled: Boolean,
    accent: Color,
    unselectedIconColor: Color,
    density: Float,
): NavBarGlassSprites {
    val context = LocalContext.current
    val quantizedAccent = remember(accent) { NavBarGlassSpriteCache.quantizeAccentArgb(accent) }
    val unselectedArgb = remember(unselectedIconColor) { unselectedIconColor.toArgb() }
    return remember(
        capsuleWidthPx,
        capsuleHeightPx,
        pillWidthPx,
        pillHeightPx,
        glowSizePx,
        isDark,
        isAmoled,
        quantizedAccent,
        unselectedArgb,
        density,
    ) {
        NavBarGlassSpriteCache.getOrBake(
            context = context,
            capsuleWidthPx = capsuleWidthPx,
            capsuleHeightPx = capsuleHeightPx,
            pillWidthPx = pillWidthPx,
            pillHeightPx = pillHeightPx,
            glowSizePx = glowSizePx,
            isDark = isDark,
            isAmoled = isAmoled,
            accent = Color(quantizedAccent),
            unselectedIconColor = unselectedIconColor,
            density = density,
        )
    }
}
