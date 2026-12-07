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
 * Pre-baked offscreen 3D Liquid Glass bitmaps for [LiquidBottomNavBar].
 *
 * All multi-layer drop shadows, blur halos, specular domes, and optical rim strokes are
 * rasterized ONCE per (size, theme, quantized accent, density) into immutable hardware-uploadable
 * [ImageBitmap] sprites so every frame of the sliding lens animation runs purely on GPU
 * RenderNode transforms (`translationX`, `scaleX`, `scaleY`, `alpha`) with zero per-frame blur.
 */
internal data class NavBarGlassSprites(
    val capsuleBitmap: ImageBitmap,
    val capsulePadPx: Int,
    val lensBitmap: ImageBitmap,
    val lensPadPx: Int,
    val iconGlowBitmap: ImageBitmap,
    val frozenTabBitmaps: List<ImageBitmap>,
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
    /** 40% softer color intensity on the 3D floating glass lens so it stays refined and airy. */
    const val LENS_COLOR_INTENSITY_FACTOR: Float = 0.60f

    private val cache = object : LruCache<NavBarGlassSpriteKey, NavBarGlassSprites>(8) {}

    fun clear() {
        cache.evictAll()
    }

    fun quantizeAccentArgb(color: Color): Int {
        val argb = color.toArgb()
        val a = (argb ushr 24) and 0xFF
        val r = ((argb ushr 16) and 0xFF) and 0xF8
        val g = ((argb ushr 8) and 0xFF) and 0xF8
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
        val safeCapsuleW = capsuleWidthPx.coerceAtLeast(1)
        val safeCapsuleH = capsuleHeightPx.coerceAtLeast(1)
        val safePillW = pillWidthPx.coerceAtLeast(1)
        val safePillH = pillHeightPx.coerceAtLeast(1)
        val safeGlow = glowSizePx.coerceAtLeast(1)
        val quantizedAccent = quantizeAccentArgb(accent)
        val unselectedArgb = unselectedIconColor.toArgb()
        val densityBucket = (density * 100f).roundToInt().coerceAtLeast(100)

        val key = NavBarGlassSpriteKey(
            capsuleWidthPx = safeCapsuleW,
            capsuleHeightPx = safeCapsuleH,
            pillWidthPx = safePillW,
            pillHeightPx = safePillH,
            glowSizePx = safeGlow,
            isDark = isDark,
            isAmoled = isAmoled,
            quantizedAccentArgb = quantizedAccent,
            unselectedIconArgb = unselectedArgb,
            densityBucket = densityBucket,
        )

        synchronized(cache) {
            cache.get(key)?.let { return it }
        }

        val baked = bakeSprites(
            context = context,
            capsuleWidthPx = safeCapsuleW,
            capsuleHeightPx = safeCapsuleH,
            pillWidthPx = safePillW,
            pillHeightPx = safePillH,
            glowSizePx = safeGlow,
            isDark = isDark,
            isAmoled = isAmoled,
            accent = Color(quantizedAccent),
            unselectedIconArgb = unselectedArgb,
            density = density.coerceAtLeast(1f),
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
        val capsulePadPx = (20f * density).roundToInt().coerceAtLeast(16)
        val lensPadPx = (14f * density).roundToInt().coerceAtLeast(12)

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
            isAmoled = isAmoled,
        )

        val accentArgb = accent.toArgb()
        val frozenComposites = List(3) { tabIndex ->
            bakeFrozenCompositeBitmap(
                context = context,
                capsuleRaw = capsuleRaw,
                capsulePadPx = capsulePadPx,
                capsuleWidthPx = capsuleWidthPx,
                capsuleHeightPx = capsuleHeightPx,
                lensRaw = lensRaw,
                lensPadPx = lensPadPx,
                glowRaw = glowRaw,
                selectedIndex = tabIndex,
                accentArgb = accentArgb,
                unselectedIconArgb = unselectedIconArgb,
                density = density,
            ).asImageBitmap()
        }

        return NavBarGlassSprites(
            capsuleBitmap = capsuleRaw.asImageBitmap(),
            capsulePadPx = capsulePadPx,
            lensBitmap = lensRaw.asImageBitmap(),
            lensPadPx = lensPadPx,
            iconGlowBitmap = glowRaw.asImageBitmap(),
            frozenTabBitmaps = frozenComposites,
        )
    }

    private fun bakeFrozenCompositeBitmap(
        context: Context?,
        capsuleRaw: Bitmap,
        capsulePadPx: Int,
        capsuleWidthPx: Int,
        capsuleHeightPx: Int,
        lensRaw: Bitmap,
        lensPadPx: Int,
        glowRaw: Bitmap,
        selectedIndex: Int,
        accentArgb: Int,
        unselectedIconArgb: Int,
        density: Float,
    ): Bitmap {
        val composite = Bitmap.createBitmap(
            capsuleRaw.width,
            capsuleRaw.height,
            Bitmap.Config.ARGB_8888,
        )
        val canvas = Canvas(composite)
        canvas.drawBitmap(capsuleRaw, 0f, 0f, null)

        // Inner track coordinates matching LiquidBottomNavBar padding (7dp H, 6dp V, 4dp pill inset)
        val innerPadHPx = 7f * density
        val innerPadVPx = 6f * density
        val pillInsetPx = 4f * density
        val innerWidthPx = (capsuleWidthPx - innerPadHPx * 2f).coerceAtLeast(1f)
        val innerHeightPx = (capsuleHeightPx - innerPadVPx * 2f).coerceAtLeast(1f)
        val slotWidthPx = innerWidthPx / 3f

        val trackLeft = capsulePadPx + innerPadHPx
        val trackTop = capsulePadPx + innerPadVPx

        // Draw settled 3D lens sprite
        val lensLeft = trackLeft + selectedIndex * slotWidthPx + pillInsetPx - lensPadPx
        val lensTop = trackTop - lensPadPx
        canvas.drawBitmap(lensRaw, lensLeft, lensTop, null)

        // Draw settled active icon radial glow
        val activeCenterX = trackLeft + (selectedIndex + 0.5f) * slotWidthPx
        val activeCenterY = trackTop + innerHeightPx / 2f
        canvas.drawBitmap(
            glowRaw,
            activeCenterX - glowRaw.width / 2f,
            activeCenterY - glowRaw.height / 2f,
            null,
        )

        // Draw settled tab icons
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

        // 3. Top specular glass dome reflection clipped inside lens
        val clipPath = Path().apply {
            addRoundRect(lensRect, cornerRadius, cornerRadius, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(clipPath)
        val specularRect = RectF(
            lensRect.left,
            lensRect.top,
            lensRect.right,
            lensRect.top + heightPx * 0.56f,
        )
        val specularPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                0f,
                specularRect.top,
                0f,
                specularRect.bottom,
                intArrayOf(
                    Color.White.copy(alpha = if (isDark || isAmoled) 0.26f else 0.72f).toArgb(),
                    Color.White.copy(alpha = if (isDark || isAmoled) 0.06f else 0.20f).toArgb(),
                    Color.Transparent.toArgb(),
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(specularRect, specularPaint)

        // Subtle inner bottom caustic bounce
        val causticRect = RectF(
            lensRect.left,
            lensRect.bottom - heightPx * 0.34f,
            lensRect.right,
            lensRect.bottom,
        )
        val causticPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                0f,
                causticRect.top,
                0f,
                causticRect.bottom,
                intArrayOf(
                    Color.Transparent.toArgb(),
                    lerp(accent, Color.White, 0.55f).copy(alpha = 0.20f * k).toArgb(),
                ),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(causticRect, causticPaint)
        canvas.restore()

        // 4. Crisp 1dp refractive specular border rim
        val rimColors = when {
            isAmoled || isDark -> intArrayOf(
                Color.White.copy(alpha = 0.44f).toArgb(),
                lerp(accent, Color.White, 0.35f).copy(alpha = 0.28f * k).toArgb(),
                Color.White.copy(alpha = 0.14f).toArgb(),
            )
            else -> intArrayOf(
                Color.White.copy(alpha = 0.96f).toArgb(),
                accent.copy(alpha = 0.26f * k).toArgb(),
                Color.White.copy(alpha = 0.60f).toArgb(),
            )
        }
        val strokeW = (1.1f * density).coerceAtLeast(1f)
        val strokeRect = RectF(lensRect).apply { inset(strokeW / 2f, strokeW / 2f) }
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

    private fun bakeIconGlowRawBitmap(
        sizePx: Int,
        accent: Color,
        isAmoled: Boolean,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val center = sizePx / 2f
        val radius = (sizePx / 2f).coerceAtLeast(1f)
        val k = LENS_COLOR_INTENSITY_FACTOR
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = RadialGradient(
                center,
                center,
                radius,
                intArrayOf(
                    accent.copy(alpha = (if (isAmoled) 0.36f else 0.32f) * k).toArgb(),
                    accent.copy(alpha = 0.10f * k).toArgb(),
                    Color.Transparent.toArgb(),
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(center, center, radius, glowPaint)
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
    val unselectedArgb = unselectedIconColor.toArgb()
    val densityBucket = (density * 100f).roundToInt()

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
        densityBucket,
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
            accent = accent,
            unselectedIconColor = unselectedIconColor,
            density = density,
        )
    }
}
