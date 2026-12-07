package com.example.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

data class CrossfadeGains(
    val progress: Float,
    val outgoingGain: Float,
    val incomingGain: Float,
)

/**
 * Pure equal-power crossfade math used by [SoundLapaPlaybackService] so transitions remain
 * monotonic under background Doze throttling and never stretch past the outgoing track's tail.
 */
object CrossfadeMath {

    fun computeEffectiveFadeMs(
        requestedFadeMs: Long,
        outgoingDurationMs: Long,
        outgoingPositionMs: Long,
        minFadeMs: Long = 350L,
    ): Long {
        val safeRequested = requestedFadeMs.coerceIn(minFadeMs, 10_000L)
        if (outgoingDurationMs <= 0L) return safeRequested
        val remainingOut = (outgoingDurationMs - outgoingPositionMs.coerceAtLeast(0L)).coerceAtLeast(minFadeMs)
        return min(safeRequested, remainingOut).coerceAtLeast(minFadeMs)
    }

    fun computeGains(
        elapsedMs: Long,
        fadeDurationMs: Long,
        startOutgoingVolume: Float,
        targetIncomingVolume: Float,
        outgoingEnded: Boolean,
    ): CrossfadeGains {
        val safeDur = fadeDurationMs.coerceAtLeast(1L)
        val t = (elapsedMs.coerceAtLeast(0L).toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
        val smoothT = t * t * (3f - 2f * t)
        val angle = smoothT * (PI / 2.0)
        val outGain = if (outgoingEnded) {
            0f
        } else {
            (startOutgoingVolume.coerceIn(0f, 1f) * cos(angle).toFloat()).coerceIn(0f, 1f)
        }
        val inGain = (targetIncomingVolume.coerceIn(0f, 1f) * sin(angle).toFloat()).coerceIn(0f, 1f)
        return CrossfadeGains(
            progress = t,
            outgoingGain = outGain,
            incomingGain = inGain,
        )
    }
}

/**
 * Pure listening-time accumulator guard that ensures only verified, non-duplicated audio playback
 * progression counts toward listening minutes. Rejects buffering stalls, paused ticks, muted clip
 * overlays, clock jumps, and user seeks.
 */
object ListeningTimeGuard {

    private const val MAX_SINGLE_TICK_MS = 1_500L
    private const val POSITION_SLACK_MS = 180L

    fun computeVerifiedDeltaMs(
        wallDeltaMs: Long,
        previousPositionMs: Long,
        currentPositionMs: Long,
        playbackSpeed: Float = 1f,
        isActuallyPlaying: Boolean,
        isBuffering: Boolean,
        isMutedByClip: Boolean,
        isPendingSeek: Boolean,
    ): Long {
        if (!isActuallyPlaying || isBuffering || isMutedByClip || isPendingSeek) return 0L
        if (wallDeltaMs <= 0L) return 0L
        val clampedWall = wallDeltaMs.coerceAtMost(MAX_SINGLE_TICK_MS)

        if (previousPositionMs < 0L || currentPositionMs < 0L) return 0L
        val posDelta = currentPositionMs - previousPositionMs
        // Reject backwards seeks, frozen/stalled playback (posDelta <= 0), or forward jump seeks
        val safeSpeed = playbackSpeed.coerceIn(0.25f, 3.0f)
        val maxPlausiblePosDelta = (clampedWall * safeSpeed).toLong() + POSITION_SLACK_MS
        if (posDelta <= 0L) return 0L
        if (posDelta > maxPlausiblePosDelta + 1_200L) {
            // User scrubbed forward or track jumped — do not credit seek distance as listened time
            return 0L
        }
        // Convert media progress back into real listening seconds so 2x playback doesn't double wall time
        val normalizedPosDelta = (posDelta / safeSpeed).toLong().coerceAtLeast(0L)
        // Small ExoPlayer position polling jitter can make posDelta slightly smaller or larger than wallDelta
        return if (abs(normalizedPosDelta - clampedWall) <= POSITION_SLACK_MS) {
            clampedWall
        } else {
            min(clampedWall, normalizedPosDelta)
        }
    }
}
