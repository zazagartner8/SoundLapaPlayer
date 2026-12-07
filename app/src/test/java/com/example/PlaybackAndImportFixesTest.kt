package com.example

import com.example.audio.RecommendationEngine
import com.example.data.local.ListeningHistoryEntry
import com.example.data.local.ListeningPlayEvent
import com.example.data.local.ListeningStatsAggregator
import com.example.data.local.ListeningStatsPeriod
import com.example.data.local.TrackEntity
import com.example.data.remote.SpotifyWebSessionHarvester
import com.example.player.CrossfadeMath
import com.example.player.ListeningTimeGuard
import com.example.ui.components.StartupReadinessEvaluator
import com.example.ui.i18n.stringsForLanguage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAndImportFixesTest {

    @Test
    fun crossfadeMathClampsToRemainingTailAndSilencesEndedOutgoing() {
        val effective = CrossfadeMath.computeEffectiveFadeMs(
            requestedFadeMs = 5_000L,
            outgoingDurationMs = 180_000L,
            outgoingPositionMs = 178_000L,
        )
        assertEquals(2_000L, effective)

        val midActive = CrossfadeMath.computeGains(
            elapsedMs = 1_000L,
            fadeDurationMs = 2_000L,
            startOutgoingVolume = 1f,
            targetIncomingVolume = 1f,
            outgoingEnded = false,
        )
        assertEquals(0.5f, midActive.progress, 0.001f)
        assertTrue(midActive.outgoingGain > 0.6f)
        assertTrue(midActive.incomingGain > 0.6f)

        val midEnded = CrossfadeMath.computeGains(
            elapsedMs = 1_000L,
            fadeDurationMs = 2_000L,
            startOutgoingVolume = 1f,
            targetIncomingVolume = 1f,
            outgoingEnded = true,
        )
        assertEquals(0f, midEnded.outgoingGain, 0.0001f)
        assertTrue(midEnded.incomingGain > 0.6f)

        val done = CrossfadeMath.computeGains(
            elapsedMs = 3_500L,
            fadeDurationMs = 2_000L,
            startOutgoingVolume = 1f,
            targetIncomingVolume = 1f,
            outgoingEnded = false,
        )
        assertEquals(1f, done.progress, 0.0001f)
        assertEquals(0f, done.outgoingGain, 0.001f)
        assertEquals(1f, done.incomingGain, 0.001f)
    }

    @Test
    fun listeningTimeGuardRejectsStallsSeeksBufferingAndMutedClips() {
        // Normal playback: 200ms wall, 205ms position progression -> credited 200ms
        val normal = ListeningTimeGuard.computeVerifiedDeltaMs(
            wallDeltaMs = 200L,
            previousPositionMs = 10_000L,
            currentPositionMs = 10_205L,
            isActuallyPlaying = true,
            isBuffering = false,
            isMutedByClip = false,
            isPendingSeek = false,
        )
        assertEquals(200L, normal)

        // Frozen / stalled playback (position did not advance) -> 0ms
        val stalled = ListeningTimeGuard.computeVerifiedDeltaMs(
            wallDeltaMs = 500L,
            previousPositionMs = 10_000L,
            currentPositionMs = 10_000L,
            isActuallyPlaying = true,
            isBuffering = false,
            isMutedByClip = false,
            isPendingSeek = false,
        )
        assertEquals(0L, stalled)

        // Forward user scrub (+45 seconds in 200ms) -> 0ms
        val scrubbed = ListeningTimeGuard.computeVerifiedDeltaMs(
            wallDeltaMs = 200L,
            previousPositionMs = 10_000L,
            currentPositionMs = 55_000L,
            isActuallyPlaying = true,
            isBuffering = false,
            isMutedByClip = false,
            isPendingSeek = false,
        )
        assertEquals(0L, scrubbed)

        // Muted for clip preview or buffering -> 0ms
        assertEquals(
            0L,
            ListeningTimeGuard.computeVerifiedDeltaMs(
                wallDeltaMs = 200L,
                previousPositionMs = 10_000L,
                currentPositionMs = 10_200L,
                isActuallyPlaying = true,
                isBuffering = false,
                isMutedByClip = true,
                isPendingSeek = false,
            ),
        )
        assertEquals(
            0L,
            ListeningTimeGuard.computeVerifiedDeltaMs(
                wallDeltaMs = 200L,
                previousPositionMs = 10_000L,
                currentPositionMs = 10_200L,
                isActuallyPlaying = true,
                isBuffering = true,
                isMutedByClip = false,
                isPendingSeek = false,
            ),
        )
    }

    @Test
    fun listeningStatsAggregatorDeduplicatesSameTrackAcrossIdsAndAvoidsFallbackInflation() {
        val nowMs = 1_750_000_000_000L
        val today = ListeningStatsAggregator.dayEpochFor(nowMs)

        // Same song played from Spotify import ID and YouTube search ID on the same day
        val events = listOf(
            ListeningPlayEvent(
                dayEpoch = today,
                trackId = "sp_123",
                title = "Blinding Lights",
                artist = "The Weeknd",
                listenedMs = 125_000L,
                playCount = 1,
                lastPlayedAtMs = nowMs - 60_000L,
            ),
            ListeningPlayEvent(
                dayEpoch = today,
                trackId = "yt_999",
                title = "  blinding lights ",
                artist = "the weeknd",
                listenedMs = 185_000L,
                playCount = 1,
                lastPlayedAtMs = nowMs,
            ),
        )

        val snapshot = ListeningStatsAggregator.compute(
            events = events,
            period = ListeningStatsPeriod.WEEK,
            nowMs = nowMs,
        )
        // Deduplicated using maxOf(125s, 185s) = 185s = 3 whole minutes (NOT 125+185 = 310s = 5 min!)
        assertEquals(185_000L, snapshot.totalListenedMs)
        assertEquals(3, snapshot.totalMinutes)
        assertEquals(1, snapshot.uniqueTracksCount)

        // Empty events with legacy fallbackHistory must NOT fabricate 2 min * playCount
        val emptySnapshot = ListeningStatsAggregator.compute(
            events = emptyList(),
            period = ListeningStatsPeriod.WEEK,
            nowMs = nowMs,
            fallbackHistory = listOf(
                ListeningHistoryEntry(
                    trackId = "old_1",
                    title = "Old Song",
                    artist = "Artist",
                    genre = "Pop",
                    playCount = 25,
                    lastPlayedAtMs = nowMs - 10_000L,
                ),
            ),
        )
        assertEquals(0L, emptySnapshot.totalListenedMs)
        assertEquals(0, emptySnapshot.totalMinutes)

        // Short 15-second skip must NOT round up to 1 minute
        val shortSkipSnapshot = ListeningStatsAggregator.compute(
            events = listOf(
                ListeningPlayEvent(
                    dayEpoch = today,
                    trackId = "t1",
                    title = "Short",
                    artist = "Skip",
                    listenedMs = 15_000L,
                    playCount = 0,
                    lastPlayedAtMs = nowMs,
                ),
            ),
            period = ListeningStatsPeriod.WEEK,
            nowMs = nowMs,
        )
        assertEquals(0, shortSkipSnapshot.totalMinutes)
    }

    @Test
    fun spotifyPathfinderBuilderPreservesTemplateVariablesAndParsesPaginatedPages() {
        val body = SpotifyWebSessionHarvester.buildPathfinderPostBody(
            playlistId = "37i9dQZF1DXcBWIGoYBM5M",
            operationName = "fetchPlaylist",
            sha256Hash = "abcdef123456",
            offset = 200,
            limit = 100,
            templateVariablesJson = """{"uri":"spotify:playlist:old","offset":0,"limit":25,"enableWatchFeedEntrypoint":false,"customFlag":true}""",
        )
        val parsed = Json.parseToJsonElement(body).jsonObject
        val vars = parsed["variables"]!!.jsonObject
        assertEquals("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M", vars["uri"]!!.jsonPrimitive.content)
        assertEquals(200, vars["offset"]!!.jsonPrimitive.int)
        assertEquals(100, vars["limit"]!!.jsonPrimitive.int)
        assertEquals("true", vars["customFlag"]!!.jsonPrimitive.content)
        assertEquals("false", vars["enableWatchFeedEntrypoint"]!!.jsonPrimitive.content)

        val samplePageJson = """
            {
              "data": {
                "playlistV2": {
                  "name": "Big Playlist 250",
                  "images": { "items": [ { "sources": [ { "url": "https://i.scdn.co/image/cover1" } ] } ] },
                  "content": {
                    "totalCount": 250,
                    "items": [
                      {
                        "itemV2": {
                          "data": {
                            "name": "Track 101",
                            "artists": { "items": [ { "profile": { "name": "Artist A" } } ] },
                            "trackDuration": { "totalMilliseconds": 215000 },
                            "albumOfTrack": {
                              "name": "Album A",
                              "coverArt": { "sources": [ { "url": "https://i.scdn.co/image/track101" } ] }
                            },
                            "contentRating": { "label": "EXPLICIT" }
                          }
                        }
                      },
                      {
                        "itemV2": { "data": {} }
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        val page = SpotifyWebSessionHarvester.parsePathfinderPlaylistPage(samplePageJson)
        assertNotNull(page)
        assertEquals("Big Playlist 250", page!!.playlistTitle)
        assertEquals("https://i.scdn.co/image/cover1", page.playlistCover)
        assertEquals(250, page.totalCount)
        assertEquals(2, page.rawItemCount)
        assertEquals(1, page.tracks.size)
        assertEquals("Track 101", page.tracks[0].title)
        assertEquals("Artist A", page.tracks[0].artist)
        assertEquals(215_000L, page.tracks[0].durationMs)
        assertTrue(page.tracks[0].isExplicit)
    }

    @Test
    fun version345AndFastStartupReadinessAreConfigured() {
        assertEquals("3.4.5", BuildConfig.VERSION_NAME)
        assertEquals(18, BuildConfig.VERSION_CODE)
        listOf("ru", "en", "it").forEach { lang ->
            val strings = stringsForLanguage(lang)
            assertEquals("v3.4.5", strings.changelog.versions.first().version)
            assertTrue(strings.aboutWhatsNewTitle.contains("3.4.5"))
        }

        assertEquals(1_800L, StartupReadinessEvaluator.MAX_STARTUP_WAIT_MS)
        assertFalse(
            StartupReadinessEvaluator.isHomeSectionsReady(
                quickPicksCount = 0,
                recommendedCount = 0,
                trendingCount = 0,
                filteredCount = 0,
                isOnline = true,
                isInitialFeedSettled = false,
                isRefreshingTrending = true,
                isRefreshingRecommendations = false,
            ),
        )
        assertTrue(
            StartupReadinessEvaluator.isHomeSectionsReady(
                quickPicksCount = 0,
                recommendedCount = 0,
                trendingCount = 6,
                filteredCount = 6,
                isOnline = true,
                isInitialFeedSettled = false,
                isRefreshingTrending = true,
                isRefreshingRecommendations = false,
            ),
        )
    }

    @Test
    fun recommendationEngineComputeHomeFeedsRunsFastAndProducesAllFeeds() {
        val genres = listOf("Pop", "Hip-Hop", "Electronic", "Rock", "Indie", "R&B")
        val tracks = (1..400).map { i ->
            TrackEntity(
                id = "yt_track_$i",
                title = "Neon Horizon Part $i (Remix)",
                artist = "Artist ${(i % 25) + 1} feat. Guest ${(i % 7) + 1}",
                genre = genres[i % genres.size],
                durationMs = 180_000L + (i % 60) * 1_000L,
                waveformJson = "[]",
                cachedFilePath = null,
                sourceUri = "https://example.com/stream/$i",
                coverArtPath = "https://example.com/art/$i.jpg",
                accentColorHex = 0xFF6366F1,
                secondaryColorHex = 0xFF1E293B,
                isUserUpload = false,
                isCachedOffline = false,
                fileSizeBytes = 0L,
                playCount = if (i % 10 == 0) 6 else (i % 3),
                isLiked = i % 15 == 0,
            )
        }
        val history = tracks.take(20).map { t ->
            ListeningHistoryEntry(
                trackId = t.id,
                title = t.title,
                artist = t.artist,
                genre = t.genre,
                playCount = 4,
                lastPlayedAtMs = 1_750_000_000_000L,
            )
        }

        // Warm-up JIT once, then verify single-pass computation is fast and non-empty
        RecommendationEngine.computeHomeFeeds(
            allTracks = tracks,
            recentTrackIds = tracks.take(5).map { it.id }.toSet(),
            listeningHistory = history,
            listeningEvents = emptyList(),
            searchHistory = listOf("Artist 1", "Electronic"),
            appLanguage = "ru",
        )
        val startNs = System.nanoTime()
        val bundle = RecommendationEngine.computeHomeFeeds(
            allTracks = tracks,
            recentTrackIds = tracks.take(5).map { it.id }.toSet(),
            listeningHistory = history,
            listeningEvents = emptyList(),
            searchHistory = listOf("Artist 1", "Electronic"),
            appLanguage = "ru",
        )
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertTrue("Expected trending tracks", bundle.trendingAll.isNotEmpty())
        assertTrue("Expected recommended tracks", bundle.recommendedAll.isNotEmpty())
        assertTrue("Expected forYou tracks", bundle.forYouTracks.isNotEmpty())
        assertTrue(
            "Single-pass computeHomeFeeds on 400 tracks should be fast (< 250ms), took ${elapsedMs}ms",
            elapsedMs < 250L,
        )
    }
}
