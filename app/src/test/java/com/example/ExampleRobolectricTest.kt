package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.RecommendationEngine
import com.example.data.local.ListeningHistoryEntry
import com.example.data.local.PlaylistEntity
import com.example.data.local.PlaylistTrackCrossRef
import com.example.data.local.SoundLapaDatabase
import com.example.data.local.SoundLapaSettings
import com.example.data.local.TrackEntity
import com.example.data.remote.AudiusRepository
import com.example.data.remote.FullStreamResolver
import com.example.data.remote.SpotifyCatalogClient
import com.example.data.remote.isTrackPlayableOffline
import androidx.compose.ui.text.font.FontWeight
import com.example.ui.HomeRoute
import com.example.ui.i18n.stringsForLanguage
import com.example.ui.theme.ComfortaaBoldFamily
import com.example.ui.theme.SoundLapaTypography
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("SoundLap", appName)
  }

  @Test
  fun `default theme accent is purple and v3_4 strings are configured`() {
    assertEquals(0xFF8B5CF6L, SoundLapaSettings().accentColorArgb)
    assertFalse(SoundLapaSettings().isGuestMode)
    assertFalse(SoundLapaSettings().batterySaverEnabled)
    assertEquals(com.example.data.local.AudioFocusMode.PAUSE, SoundLapaSettings().audioFocusMode)
    assertEquals("3.4.5", BuildConfig.VERSION_NAME)
    assertNotNull(HomeRoute)

    val ru = stringsForLanguage("ru")
    assertEquals("Недавно прослушанные", ru.quickPicks)
    assertEquals("Лайкнутые", ru.favoritesTab)
    assertEquals("Загруженные треки", ru.myTracksTab)
    assertEquals("Сингл", ru.singleReleaseLabel)
    assertTrue(ru.aboutWhatsNewTitle.contains("3.4.5"))
    assertTrue(stringsForLanguage("en").aboutWhatsNewTitle.contains("3.4.5"))
    assertTrue(stringsForLanguage("it").aboutWhatsNewTitle.contains("3.4.5"))
    assertTrue(ru.confirmDeleteTitle.isNotBlank())
    assertTrue(ru.deleteConfirmAction.isNotBlank())
    assertTrue(ru.artistSearchProfileSubtitle.isNotBlank())

    assertTrue(ru.aboutWhatsNewItems.isNotEmpty())
    assertTrue(stringsForLanguage("en").aboutWhatsNewItems.isNotEmpty())
    assertTrue(stringsForLanguage("it").aboutWhatsNewItems.isNotEmpty())
  }

  @Test
  fun `playlist entity persists coverArtPath and preserves ordered track positions`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, SoundLapaDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    try {
      val dao = db.soundLapaDao()
      val tracks = listOf(
        TrackEntity(
          id = "t_first",
          title = "First Song",
          artist = "Artist A",
          genre = "Pop",
          durationMs = 180_000L,
          waveformJson = "[]",
          cachedFilePath = null,
          sourceUri = null,
          coverArtPath = null,
          accentColorHex = 0xFF10B981L,
          secondaryColorHex = 0xFF065F46L,
          isUserUpload = false,
          isCachedOffline = false,
          fileSizeBytes = 0L,
        ),
        TrackEntity(
          id = "t_second",
          title = "Second Song",
          artist = "Artist A",
          genre = "Pop",
          durationMs = 190_000L,
          waveformJson = "[]",
          cachedFilePath = null,
          sourceUri = null,
          coverArtPath = null,
          accentColorHex = 0xFF10B981L,
          secondaryColorHex = 0xFF065F46L,
          isUserUpload = false,
          isCachedOffline = false,
          fileSizeBytes = 0L,
        ),
      )
      dao.upsertTracks(tracks)
      dao.upsertPlaylist(
        PlaylistEntity(
          id = "pl_1",
          name = "Ordered Mix",
          description = "Spotify",
          coverArtPath = "https://i.scdn.co/image/cover123",
          createdAt = 1000L,
        ),
      )
      // Insert in reverse ID order but explicit position order 0, 1
      dao.addTrackToPlaylist(
        PlaylistTrackCrossRef(playlistId = "pl_1", trackId = "t_second", position = 1, addedAt = 1001L),
      )
      dao.addTrackToPlaylist(
        PlaylistTrackCrossRef(playlistId = "pl_1", trackId = "t_first", position = 0, addedAt = 1000L),
      )

      val playlists = dao.observeAllPlaylists().first()
      assertEquals(1, playlists.size)
      assertEquals("https://i.scdn.co/image/cover123", playlists.first().coverArtPath)

      val refs = dao.observeOrderedPlaylistRefs().first()
      assertEquals(listOf("t_first", "t_second"), refs.map { it.trackId })
      assertEquals(1, dao.getMaxPlaylistTrackPosition("pl_1"))
    } finally {
      db.close()
    }
  }

  @Test
  fun `strict artist track matcher accepts target artist and rejects unrelated artists`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, SoundLapaDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    try {
      val repo = AudiusRepository(context, db.soundLapaDao())
      val ownTrack = TrackEntity(
        id = "o1",
        title = "Yamakasi",
        artist = "Miyagi & Andy Panda",
        genre = "Hip-Hop",
        durationMs = 200_000L,
        waveformJson = "[]",
        cachedFilePath = null,
        sourceUri = null,
        coverArtPath = null,
        accentColorHex = 0xFF10B981L,
        secondaryColorHex = 0xFF065F46L,
        isUserUpload = false,
        isCachedOffline = false,
        fileSizeBytes = 0L,
      )
      val fanReupload = ownTrack.copy(id = "o2", artist = "Miyagi Type Beat Producer")
      val wrongArtist = ownTrack.copy(id = "o3", artist = "Random Cover Band")

      assertTrue(repo.isTrackByArtist(ownTrack, listOf("Miyagi")))
      assertFalse(repo.isTrackByArtist(fanReupload, listOf("Miyagi")))
      assertFalse(repo.isTrackByArtist(wrongArtist, listOf("Miyagi")))
    } finally {
      db.close()
    }
  }

  @Test
  fun `app typography uses Comfortaa Bold 700 with Cyrillic and Latin support across all text styles`() {
    val styles = listOf(
      SoundLapaTypography.displayLarge,
      SoundLapaTypography.displayMedium,
      SoundLapaTypography.displaySmall,
      SoundLapaTypography.headlineLarge,
      SoundLapaTypography.headlineMedium,
      SoundLapaTypography.headlineSmall,
      SoundLapaTypography.titleLarge,
      SoundLapaTypography.titleMedium,
      SoundLapaTypography.titleSmall,
      SoundLapaTypography.bodyLarge,
      SoundLapaTypography.bodyMedium,
      SoundLapaTypography.bodySmall,
      SoundLapaTypography.labelLarge,
      SoundLapaTypography.labelMedium,
      SoundLapaTypography.labelSmall,
    )
    styles.forEach { style ->
      assertEquals(ComfortaaBoldFamily, style.fontFamily)
      assertEquals(FontWeight.Bold, style.fontWeight)
      assertEquals(700, style.fontWeight?.weight)
    }
  }

  @Test
  fun `spotify SSR initialState and embed artist parsers extract tracks and albums`() {
    val initialJson = """
      {"entities":{"items":{"spotify:artist:abc123":{
        "profile":{"name":"MiyaGi"},
        "visuals":{"avatarImage":{"sources":[{"width":640,"url":"https://i.scdn.co/image/avatar640"}]}},
        "stats":{"followers":3021020},
        "discography":{
          "topTracks":{"items":[{"track":{
            "uri":"spotify:track:t999",
            "name":"Bismarck",
            "playcount":"57223089",
            "artists":{"items":[{"profile":{"name":"MiyaGi"}},{"profile":{"name":"TumaniYO"}}]},
            "albumOfTrack":{"name":"Buster Keaton","coverArt":{"sources":[{"width":640,"url":"https://i.scdn.co/image/alb640"}]}}
          }}]},
          "popularReleasesAlbums":{"items":[
            {"uri":"spotify:album:alb1","name":"Buster Keaton","coverArt":{"sources":[{"width":640,"url":"https://i.scdn.co/image/alb640"}]}}
          ]}
        }
      }}}}
    """.trimIndent()
    val encoded = android.util.Base64.encodeToString(initialJson.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
    val fakeSsrHtml = """<html><body><script id="initialState">$encoded</script></body></html>"""

    val parsedSsr = SpotifyCatalogClient.parseArtistInitialState(fakeSsrHtml, "abc123")
    assertNotNull(parsedSsr)
    assertEquals("MiyaGi", parsedSsr!!.info.name)
    assertEquals("https://i.scdn.co/image/avatar640", parsedSsr.info.avatarUrl)
    assertEquals(1, parsedSsr.topTracks.size)
    assertEquals("Bismarck", parsedSsr.topTracks[0].title)
    assertEquals("MiyaGi, TumaniYO", parsedSsr.topTracks[0].artist)
    assertEquals("Buster Keaton", parsedSsr.topTracks[0].albumTitle)
    assertEquals(1, parsedSsr.albums.size)
    assertEquals("https://open.spotify.com/album/alb1", parsedSsr.albums[0].sourceUrl)

    val fakeEmbedHtml = """
      <html><body><script id="__NEXT_DATA__" type="application/json">
      {"props":{"pageProps":{"state":{"data":{"entity":{
        "name":"MiyaGi",
        "trackList":[
          {"uri":"spotify:track:t111","title":"Captain","subtitle":"MiyaGi","duration":215000}
        ]
      }}}}}}
      </script></body></html>
    """.trimIndent()
    val embedTracks = SpotifyCatalogClient.parseArtistEmbedTracks(fakeEmbedHtml, "MiyaGi", "https://i.scdn.co/image/avatar640")
    assertEquals(1, embedTracks.size)
    assertEquals("Captain", embedTracks[0].title)
    assertEquals(215_000L, embedTracks[0].durationMs)
    assertTrue(embedTracks[0].sourceUri?.startsWith("soundlap://resolve-full") == true)
  }

  @Test
  fun `soundcloud api track parser maps tracks and filters out hour-long sets`() {
    val json = """
      [
        {
          "id": 1001,
          "title": "Fabula",
          "permalink_url": "https://soundcloud.com/miyagi-andy-panda/fabula",
          "duration": 195000,
          "streamable": true,
          "artwork_url": "https://i1.sndcdn.com/artworks-abc-large.jpg",
          "playback_count": 450000,
          "likes_count": 12000,
          "genre": "Hip-hop",
          "user": {"username": "Miyagi & Эндшпиль"}
        },
        {
          "id": 1002,
          "title": "Burning Man 1 Hour DJ Set",
          "permalink_url": "https://soundcloud.com/miyagi/set",
          "duration": 3600000,
          "streamable": true,
          "user": {"username": "DJ Miyagi"}
        }
      ]
    """.trimIndent()
    val arr = Json.parseToJsonElement(json).jsonArray
    val mapped = FullStreamResolver.parseSoundCloudApiTracks(arr, "Miyagi", null)
    assertEquals(1, mapped.size)
    assertEquals("Fabula", mapped[0].title)
    assertEquals("https://soundcloud.com/miyagi-andy-panda/fabula", mapped[0].sourceUri)
    assertEquals("https://i1.sndcdn.com/artworks-abc-t500x500.jpg", mapped[0].coverArtPath)
  }

  @Test
  fun `offline track detection distinguishes cached and uploaded tracks from remote streams`() {
    val tempAudio = java.io.File.createTempFile("offline_track_", ".mp3").apply {
      writeBytes(byteArrayOf(1, 2, 3))
      deleteOnExit()
    }
    val base = TrackEntity(
      id = "t_base",
      title = "Track",
      artist = "Artist",
      genre = "Pop",
      durationMs = 180_000L,
      waveformJson = "[]",
      cachedFilePath = null,
      sourceUri = "https://example.com/stream.mp3",
      coverArtPath = null,
      accentColorHex = 0xFF10B981L,
      secondaryColorHex = 0xFF065F46L,
      isUserUpload = false,
      isCachedOffline = false,
      fileSizeBytes = 0L,
    )
    assertFalse(isTrackPlayableOffline(base))
    assertTrue(isTrackPlayableOffline(base.copy(cachedFilePath = tempAudio.absolutePath, isCachedOffline = true)))
    assertTrue(isTrackPlayableOffline(base.copy(sourceUri = "content://media/external/audio/123", isUserUpload = true)))

    listOf("ru", "en", "it").forEach { lang ->
      val s = stringsForLanguage(lang)
      assertTrue(s.offlineErrorTitle.isNotBlank())
      assertTrue(s.offlineGoToDownloadedAction.isNotBlank())
      assertTrue(s.offlineErrorWithDownloadsMessage(2).contains("2"))
      assertTrue(s.settingsImportPublicNotice.isNotBlank())
      assertTrue(s.networkReconnectedMessage.isNotBlank())
      assertTrue(s.playlistShuffleLabel.isNotBlank())
      assertTrue(s.playlistTotalDurationMinutes(12).contains("12"))
    }
  }

  @Test
  fun `trending similar tracks prioritize high-play tracks matching listening history`() {
    fun track(
      id: String,
      artist: String,
      genre: String,
      playCount: Int,
      likeCount: Int,
      title: String = "Song $id",
    ) = TrackEntity(
      id = id,
      title = title,
      artist = artist,
      genre = genre,
      durationMs = 180_000L,
      waveformJson = "[]",
      cachedFilePath = null,
      sourceUri = "https://example.com/$id.mp3",
      coverArtPath = null,
      accentColorHex = 0xFF10B981L,
      secondaryColorHex = 0xFF065F46L,
      isUserUpload = false,
      isCachedOffline = false,
      fileSizeBytes = 0L,
      playCount = playCount,
      likeCount = likeCount,
    )

    val tracks = listOf(
      track("pop_low_match", "Miyagi", "Hip-Hop", playCount = 50, likeCount = 5, title = "Demo"),
      track("hiphop_hit_1", "Miyagi", "Hip-Hop", playCount = 950_000, likeCount = 35_000, title = "Yamakasi"),
      track("hiphop_hit_2", "Miyagi", "Hip-Hop", playCount = 720_000, likeCount = 24_000, title = "Minor"),
      track("hiphop_hit_3", "Miyagi", "Hip-Hop", playCount = 650_000, likeCount = 21_000, title = "Captain"),
      track("hiphop_other", "Andy Panda", "Hip-Hop", playCount = 610_000, likeCount = 19_000, title = "Kosandra"),
      track("unrelated_hit", "Classical Orchestra", "Classical", playCount = 500_000, likeCount = 12_000, title = "Symphony"),
      track("ambient_hit", "Lo-Fi Radio", "Ambient", playCount = 120_000, likeCount = 4_000, title = "Rain"),
    )
    val history = listOf(
      ListeningHistoryEntry(
        trackId = "seed_1",
        title = "Yamakasi",
        artist = "Miyagi",
        genre = "Hip-Hop",
        playCount = 6,
        lastPlayedAtMs = 10_000L,
      ),
    )

    val trending = RecommendationEngine.computeTrendingSimilarTracks(
      allTracks = tracks,
      listeningHistory = history,
      searchHistory = listOf("Miyagi Hip-Hop"),
      limit = 4,
    )

    assertEquals(4, trending.size)
    assertTrue(trending.zipWithNext().all { (a, b) -> a.playCount >= b.playCount })
    // High-play matching Hip-Hop tracks rank above low-play match and unrelated genres,
    // while enforcing max 2 tracks per artist in primary pass.
    assertTrue(trending.take(3).any { it.id == "hiphop_hit_1" || it.id == "hiphop_hit_2" })
    assertTrue(trending.any { it.id == "hiphop_other" })
    val miyagiCount = trending.count { it.artist == "Miyagi" }
    assertTrue(miyagiCount <= 2)
    assertFalse(trending.take(3).any { it.id == "pop_low_match" })
  }

  @Test
  fun `upsertTrack and upsertPlaylist preserve existing playlist track cross refs`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, SoundLapaDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    try {
      val dao = db.soundLapaDao()
      val originalTrack = TrackEntity(
        id = "t_keep",
        title = "Minor",
        artist = "Miyagi & Andy Panda",
        genre = "Hip-Hop",
        durationMs = 175_000L,
        waveformJson = "[]",
        cachedFilePath = null,
        sourceUri = "https://example.com/minor.mp3",
        coverArtPath = "https://i.scdn.co/image/minor",
        accentColorHex = 0xFF10B981L,
        secondaryColorHex = 0xFF065F46L,
        isUserUpload = false,
        isCachedOffline = false,
        fileSizeBytes = 0L,
        isLiked = true,
      )
      val playlist = PlaylistEntity(
        id = "pl_persist",
        name = "Saved Mix",
        description = "Cloud",
        coverArtPath = "https://i.scdn.co/image/cover",
        createdAt = 5000L,
      )
      dao.upsertTrack(originalTrack)
      dao.upsertPlaylist(playlist)
      dao.addTrackToPlaylist(
        PlaylistTrackCrossRef(playlistId = "pl_persist", trackId = "t_keep", position = 0, addedAt = 5001L),
      )

      // Re-upserting the same track and playlist must update in-place without CASCADE-deleting cross refs
      dao.upsertTracks(listOf(originalTrack.copy(playCount = 999)))
      dao.upsertPlaylist(playlist.copy(description = "Updated"))

      val refs = dao.getAllPlaylistRefsOnce()
      assertEquals(1, refs.size)
      assertEquals("t_keep", refs.first().trackId)
      assertEquals("pl_persist", refs.first().playlistId)
    } finally {
      db.close()
    }
  }

  @Test
  fun `artist track matcher includes featured collaborations in title and credits`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, SoundLapaDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    try {
      val repo = AudiusRepository(context, db.soundLapaDao())
      val base = TrackEntity(
        id = "c1",
        title = "Колибри",
        artist = "Other Artist",
        genre = "Hip-Hop",
        durationMs = 200_000L,
        waveformJson = "[]",
        cachedFilePath = null,
        sourceUri = null,
        coverArtPath = null,
        accentColorHex = 0xFF10B981L,
        secondaryColorHex = 0xFF065F46L,
        isUserUpload = false,
        isCachedOffline = false,
        fileSizeBytes = 0L,
      )
      val featInTitle = base.copy(id = "c2", title = "Колибри (feat. Miyagi)", artist = "Скриптонит")
      val collabX = base.copy(id = "c3", title = "Yamakasi", artist = "Miyagi x TumaniYO")
      val typeBeatNoise = base.copy(id = "c4", title = "Miyagi Type Beat (feat. Miyagi)", artist = "Beatmaker")

      assertTrue(repo.isTrackByArtist(featInTitle, listOf("Miyagi")))
      assertTrue(repo.isTrackByArtist(collabX, listOf("Miyagi")))
      assertFalse(repo.isTrackByArtist(typeBeatNoise, listOf("Miyagi")))
    } finally {
      db.close()
    }
  }

  @Test
  fun `haptic defaults and localized playlist duration strings are configured`() {
    val defaults = SoundLapaSettings()
    assertTrue(defaults.hapticsEnabled)
    assertEquals(70, defaults.hapticIntensity)
    assertTrue(defaults.syncedCloudUids.isEmpty())

    val ru = stringsForLanguage("ru")
    val en = stringsForLanguage("en")
    val it = stringsForLanguage("it")

    assertEquals("Длительность плейлиста: 15 мин", ru.playlistDurationLabel("15 мин"))
    assertEquals("Playlist duration: 15 min", en.playlistDurationLabel("15 min"))
    assertEquals("Durata playlist: 15 min", it.playlistDurationLabel("15 min"))

    listOf(ru, en, it).forEach { s ->
      assertTrue(s.settingsHapticsTitle.isNotBlank())
      assertTrue(s.settingsHapticsSubtitle.isNotBlank())
      assertTrue(s.settingsHapticsIntensityLabel(80).contains("80"))
    }
  }

  @Test
  fun `new settings labels guest warning and developer section match requirements`() {
    val ru = stringsForLanguage("ru")
    assertEquals("Плавность перехода трека и файлы", ru.settingsPlaybackSection)
    assertEquals(
      "Длительность кроссфейда (сливание треков при переходе): 4 сек",
      ru.settingsSmoothTransitionDurationLabel(4),
    )
    assertEquals("Виброотклик", ru.settingsHapticsSection)
    assertEquals("Экономия трафика", ru.settingsDataSaverSection)
    assertEquals("Для разработчика и админов", ru.settingsDeveloperSection)
    assertEquals("Репорты", ru.settingsDeveloperReportsTitle)
    assertEquals("Войти как гость", ru.authContinueAsGuest)
    assertTrue(ru.authGuestWarningMessage.contains("Google"))

    listOf("ru", "en", "it").forEach { lang ->
      val s = stringsForLanguage(lang)
      assertTrue(s.authContinueAsGuest.isNotBlank())
      assertTrue(s.authGuestWarningMessage.isNotBlank())
      assertTrue(s.bugReportDialogTitle.isNotBlank())
      assertTrue(s.settingsDeveloperSection.isNotBlank())
      assertTrue(s.settingsDeveloperReportsTitle.isNotBlank())
      assertTrue(s.settingsProfileEditTitle.isNotBlank())
      assertTrue(s.settingsProfileModeratingLabel.isNotBlank())
      assertTrue(s.settingsProfileAvatarBlockedTitle.isNotBlank())
      assertTrue(s.settingsProfileAvatarBlockedNotice.isNotBlank())
      assertTrue(s.settingsProfileModerationErrorFallback.isNotBlank())
    }
  }

  @Test
  fun `avatar moderation service parses safe, flagged 18 plus, and invalid verdicts strictly`() {
    val safe = com.example.data.remote.AvatarModerationService.parseModerationVerdictJson(
      """{"isUnsafeAdultContent": false, "reason": "Portrait photo"}""",
    )
    assertTrue(safe is com.example.data.remote.AvatarModerationVerdict.Safe)

    val flagged = com.example.data.remote.AvatarModerationService.parseModerationVerdictJson(
      """{"isUnsafeAdultContent": true, "reason": "Explicit nudity"}""",
    )
    assertTrue(flagged is com.example.data.remote.AvatarModerationVerdict.Flagged18Plus)
    assertEquals(
      "Explicit nudity",
      (flagged as com.example.data.remote.AvatarModerationVerdict.Flagged18Plus).reason,
    )

    val invalid = com.example.data.remote.AvatarModerationService.parseModerationVerdictJson("not-json")
    assertTrue(invalid is com.example.data.remote.AvatarModerationVerdict.Error)
  }

  @Test
  fun `cloud storage headline formats real 1 GiB quota, exact sizes, and tracks payload compaction`() {
    assertEquals(1_073_741_824L, com.example.data.remote.DEFAULT_CLOUD_QUOTA_BYTES)
    assertEquals(
      "0.5ГБ/1ГБ | 50.0%",
      com.example.data.remote.formatCloudStorageHeadline(
        usedBytes = 536_870_912L,
        quotaBytes = com.example.data.remote.DEFAULT_CLOUD_QUOTA_BYTES,
        gbUnit = "ГБ",
      ),
    )
    assertEquals(
      "<0.0001ГБ/1ГБ | <0.01%",
      com.example.data.remote.formatCloudStorageHeadline(
        usedBytes = 10_240L,
        quotaBytes = com.example.data.remote.DEFAULT_CLOUD_QUOTA_BYTES,
        gbUnit = "ГБ",
      ),
    )
    assertEquals(
      "0.0ГБ/1ГБ | 0.0%",
      com.example.data.remote.formatCloudStorageHeadline(
        usedBytes = 0L,
        quotaBytes = com.example.data.remote.DEFAULT_CLOUD_QUOTA_BYTES,
        gbUnit = "ГБ",
      ),
    )
    assertEquals(
      "10.0 КБ",
      com.example.data.remote.formatCloudExactSize(10_240L),
    )
    assertEquals(
      "512.00 МБ",
      com.example.data.remote.formatCloudExactSize(536_870_912L),
    )

    val stripped = com.example.data.remote.compactCloudUrl(
      "https://open.spotify.com/track/123?si=abcdef&utm_source=copy&foo=bar",
    )
    assertEquals("https://open.spotify.com/track/123?foo=bar", stripped)

    val preservedLocalResolve = com.example.data.remote.compactCloudUrl(
      "soundlapa://resolve-full?artist=Miyagi&title=Yamakasi",
    )
    assertEquals("soundlapa://resolve-full?artist=Miyagi&title=Yamakasi", preservedLocalResolve)
  }

  @Test
  fun `developer biometric storage and startup loading strings are localized in RU EN IT`() {
    listOf("ru", "en", "it").forEach { lang ->
      val s = stringsForLanguage(lang)
      assertTrue(s.settingsDeveloperEntrySubtitle.isNotBlank())
      assertTrue(s.settingsDeveloperBiometricButton.isNotBlank())
      assertTrue(s.settingsDeveloperStorageTitle.isNotBlank())
      assertTrue(s.cloudStorageGbUnit.isNotBlank())
      assertTrue(s.cloudStorageQuotaBadge.isNotBlank())
      assertTrue(s.developerDeleteReportConfirmButton.isNotBlank())
      assertTrue(s.startupLoadingTitle.isNotBlank())
      assertTrue(s.startupLoadingCoversStatus(2, 5).contains("2"))
    }
    assertEquals("Использование хранилища облака", stringsForLanguage("ru").settingsDeveloperStorageTitle)
    assertEquals("Пользователи", stringsForLanguage("ru").devExtras.tabUsers)
    assertEquals("Users", stringsForLanguage("en").devExtras.tabUsers)
    assertEquals("Utenti", stringsForLanguage("it").devExtras.tabUsers)
    listOf("ru", "en", "it").forEach { lang ->
      val hint = stringsForLanguage(lang).settingsV33.biometricOwnerOnlyHint
      assertFalse(hint.contains("@"))
    }
  }

  @Test
  fun `v3_3 and v3_4 settings, social, lyrics, and changelog strings are localized cleanly`() {
    listOf("ru", "en", "it").forEach { lang ->
      val s = stringsForLanguage(lang)
      assertTrue(s.settingsV33.libraryPlaylistTracksCount(5).contains("5"))
      assertTrue(s.settingsV33.removeAvatarButton.isNotBlank())
      assertTrue(s.settingsV33.batterySaverTitle.isNotBlank())
      assertTrue(s.settingsV33.audioFocusPauseTitle.isNotBlank())
      assertTrue(s.playerV33.coverToggleLabel.isNotBlank())
      assertTrue(s.playerV33.clipToggleLabel.isNotBlank())
      assertTrue(s.playerV33.lyricsSectionTitle.isNotBlank())
      assertTrue(s.social.friendsEntryButton.isNotBlank())
      assertTrue(s.changelog.versions.any { it.version == "v3.3" })
      assertTrue(s.changelog.versions.any { it.version == "v3.4" })
      assertTrue(s.v34.subscriptionsTab.isNotBlank())
      assertTrue(s.v34.pinPlaylistAction.isNotBlank())
      assertTrue(s.v34.unpinPlaylistAction.isNotBlank())
      assertTrue(s.v34.statsRestoreButton.isNotBlank())
      assertTrue(s.v34.customHexLabel.isNotBlank())
      assertTrue(s.v34.sortLabel.isNotBlank())
    }
    assertEquals("Треков: 7", stringsForLanguage("ru").settingsV33.libraryPlaylistTracksCount(7))
  }

  @Test
  fun `light theme rename and wave localization strings are configured in RU EN IT`() {
    assertEquals("Светлая тема", stringsForLanguage("ru").settingsLightThemeButton)
    assertEquals("Light theme", stringsForLanguage("en").settingsLightThemeButton)
    assertEquals("Tema chiaro", stringsForLanguage("it").settingsLightThemeButton)

    assertEquals("Ссылка плейлиста", stringsForLanguage("ru").settingsImportInputLabel)
    assertEquals("Playlist link", stringsForLanguage("en").settingsImportInputLabel)
    assertEquals("Link playlist", stringsForLanguage("it").settingsImportInputLabel)

    assertEquals("Предпросмотр текста", stringsForLanguage("ru").playerV33.lyricsSectionTitle)
    assertEquals("Показать текст", stringsForLanguage("ru").playerV33.showLyricsButton)
    assertEquals("Lyrics preview", stringsForLanguage("en").playerV33.lyricsSectionTitle)
    assertEquals("Show lyrics", stringsForLanguage("en").playerV33.showLyricsButton)
    assertEquals(3, com.example.ui.SoundLapaTab.entries.size)

    listOf("ru", "en", "it").forEach { lang ->
      val s = stringsForLanguage(lang)
      assertTrue(s.tabWave.isNotBlank())
      assertTrue(s.wave.title.isNotBlank())
      assertTrue(s.wave.moodEnergetic.isNotBlank())
      assertTrue(s.wave.langRussian.isNotBlank())
      assertTrue(s.wave.vocalsInstrumental.isNotBlank())
      assertTrue(s.playerV33.lyricsSectionTitle.isNotBlank())
      assertTrue(s.playerV33.showLyricsButton.isNotBlank())
      assertTrue(s.playerV33.lyricsExpandCd.isNotBlank())
      assertTrue(s.playerV33.lyricsCollapseCd.isNotBlank())
      assertTrue(s.settingsV33.moderationAppCheckError.isNotBlank())
      assertTrue(s.settingsV33.moderationNetworkError.isNotBlank())
      assertTrue(s.settingsV33.moderationTimeoutError.isNotBlank())
      assertTrue(s.settingsImportInputLabel.isNotBlank())
      assertTrue(s.settingsV33.importTitleFineHint.isNotBlank())
    }
  }

  @Test
  fun `avatar moderation json parser strips markdown fences and classifies failures`() {
    val fencedSafe = """
      ```json
      {
        "isUnsafeAdultContent": false,
        "reason": "Clean portrait avatar"
      }
      ```
    """.trimIndent()
    val safeVerdict = com.example.data.remote.AvatarModerationService.parseModerationVerdictJson(fencedSafe)
    assertTrue(safeVerdict is com.example.data.remote.AvatarModerationVerdict.Safe)

    val flaggedJson = """{"isUnsafeAdultContent": true, "reason": "Explicit nudity"}"""
    val flaggedVerdict = com.example.data.remote.AvatarModerationService.parseModerationVerdictJson(flaggedJson)
    assertTrue(flaggedVerdict is com.example.data.remote.AvatarModerationVerdict.Flagged18Plus)
    assertEquals(
      "Explicit nudity",
      (flaggedVerdict as com.example.data.remote.AvatarModerationVerdict.Flagged18Plus).reason,
    )

    assertEquals(
      com.example.data.remote.AvatarModerationService.ERR_APPCHECK,
      com.example.data.remote.AvatarModerationService.classifyErrorCode(
        IllegalStateException("403 App Check token attestation failed"),
      ),
    )
    assertEquals(
      com.example.data.remote.AvatarModerationService.ERR_NETWORK,
      com.example.data.remote.AvatarModerationService.classifyErrorCode(
        java.net.UnknownHostException("Unable to resolve host"),
      ),
    )
    assertEquals(
      com.example.data.remote.AvatarModerationService.ERR_TIMEOUT,
      com.example.data.remote.AvatarModerationService.classifyErrorCode(
        RuntimeException("Request timed out"),
      ),
    )
  }

  @Test
  fun `wave engine derives personal defaults and filters by genre language and vocals`() {
    val tracks = listOf(
      TrackEntity(
        id = "w_ru_hiphop",
        title = "Ночной бит",
        artist = "Miyagi",
        genre = "Хип-хоп",
        durationMs = 195_000L,
        waveformJson = "[]",
        cachedFilePath = null,
        sourceUri = "soundlapa://resolve-full?artist=Miyagi",
        coverArtPath = null,
        accentColorHex = 0xFF8B5CF6L,
        secondaryColorHex = 0xFF5B21B6L,
        isUserUpload = false,
        isCachedOffline = false,
        fileSizeBytes = 0L,
        isLiked = true,
      ),
      TrackEntity(
        id = "w_en_inst",
        title = "Rainy Campus (Instrumental)",
        artist = "Lofi Mind",
        genre = "Lo-Fi",
        durationMs = 140_000L,
        waveformJson = "[]",
        cachedFilePath = null,
        sourceUri = "soundlapa://resolve-full?artist=Lofi+Mind",
        coverArtPath = null,
        accentColorHex = 0xFF10B981L,
        secondaryColorHex = 0xFF065F46L,
        isUserUpload = false,
        isCachedOffline = false,
        fileSizeBytes = 0L,
      ),
      TrackEntity(
        id = "w_en_rock",
        title = "Thunder Highway",
        artist = "Neon Echo",
        genre = "Рок",
        durationMs = 210_000L,
        waveformJson = "[]",
        cachedFilePath = null,
        sourceUri = "soundlapa://resolve-full?artist=Neon+Echo",
        coverArtPath = null,
        accentColorHex = 0xFFF59E0BL,
        secondaryColorHex = 0xFF92400EL,
        isUserUpload = false,
        isCachedOffline = false,
        fileSizeBytes = 0L,
      ),
    )
    val history = listOf(
      ListeningHistoryEntry(
        trackId = "w_ru_hiphop",
        title = "Ночной бит",
        artist = "Miyagi",
        genre = "Хип-хоп",
        playCount = 6,
        lastPlayedAtMs = 10_000L,
      ),
    )

    val derived = RecommendationEngine.deriveDefaultWaveConfig(tracks, history, appLanguage = "ru")
    assertEquals("hiphop", derived.genre)
    assertEquals("ru", derived.language)
    assertFalse(derived.hasCustomized)

    val instrumentalQueue = RecommendationEngine.computeWaveTracks(
      allTracks = tracks,
      listeningHistory = history,
      config = com.example.data.local.WaveFilterConfig(
        genre = "lofi",
        language = "en",
        vocals = "instrumental",
        mood = "chill",
        hasCustomized = true,
      ),
    )
    assertEquals("w_en_inst", instrumentalQueue.first().id)

    val ruHipHopQueue = RecommendationEngine.computeWaveTracks(
      allTracks = tracks,
      listeningHistory = history,
      config = com.example.data.local.WaveFilterConfig(
        genre = "hiphop",
        language = "ru",
        vocals = "with_vocals",
        mood = "energetic",
        hasCustomized = true,
      ),
    )
    assertEquals("w_ru_hiphop", ruHipHopQueue.first().id)

    val verticalStream = com.example.data.remote.ResolvedVideoStream(
      videoUrl = "https://example.com/clip.mp4",
      title = "Vertical Clip",
      durationMs = 30_000L,
      sourcePageUrl = "https://youtube.com/watch?v=test",
      width = 1080,
      height = 1920,
    )
    val clampedRatio = (verticalStream.width.toFloat() / verticalStream.height.toFloat()).coerceIn(0.56f, 1.85f)
    assertTrue(clampedRatio in 0.56f..0.57f)
  }

  @Test
  fun `listening stats backup manager encodes decodes and merges history cleanly`() {
    val nowMs = System.currentTimeMillis()
    val day = com.example.data.local.ListeningStatsAggregator.dayEpochFor(nowMs)
    val events = listOf(
      com.example.data.local.ListeningPlayEvent(
        dayEpoch = day,
        trackId = "t_backup_1",
        title = "Kosandra",
        artist = "Miyagi",
        genre = "Хип-хоп",
        listenedMs = 240_000L,
        playCount = 3,
        lastPlayedAtMs = nowMs,
      ),
    )
    val history = listOf(
      ListeningHistoryEntry(
        trackId = "t_backup_1",
        title = "Kosandra",
        artist = "Miyagi",
        genre = "Хип-хоп",
        playCount = 3,
        lastPlayedAtMs = nowMs,
      ),
    )

    val jsonStr = com.example.data.local.ListeningStatsBackupManager.encodeBackup(events, history, nowMs)
    val decoded = com.example.data.local.ListeningStatsBackupManager.decodeBackup(jsonStr)
    assertNotNull(decoded)
    assertEquals(1, decoded!!.listeningEvents.size)
    assertEquals("t_backup_1", decoded.listeningEvents.first().trackId)
    assertEquals(240_000L, decoded.listeningEvents.first().listenedMs)
    assertEquals(1, decoded.listeningHistory.size)

    val mergedHistory = com.example.data.local.ListeningStatsBackupManager.mergeHistory(
      local = history,
      imported = listOf(
        history.first().copy(playCount = 7, lastPlayedAtMs = nowMs + 5000L),
        ListeningHistoryEntry(
          trackId = "t_backup_2",
          title = "Minor",
          artist = "Miyagi",
          genre = "Хип-хоп",
          playCount = 2,
          lastPlayedAtMs = nowMs - 1000L,
        ),
      ),
    )
    assertEquals(2, mergedHistory.size)
    assertEquals(7, mergedHistory.first { it.trackId == "t_backup_1" }.playCount)
  }

  @Test
  fun `explicit detector pre-marks tracks before lyrics load`() {
    val uniqueId = "pre_explicit_test_track_991"
    val cleanTrack = TrackEntity(
      id = uniqueId,
      title = "Calm Midnight Walk",
      artist = "Acoustic Ensemble",
      genre = "Indie",
      durationMs = 180_000L,
      waveformJson = "[]",
      cachedFilePath = null,
      sourceUri = null,
      coverArtPath = null,
      accentColorHex = 0xFF8B5CF6L,
      secondaryColorHex = 0xFF5B21B6L,
      isUserUpload = false,
      isCachedOffline = false,
      fileSizeBytes = 0L,
    )
    assertFalse(com.example.data.local.ExplicitContentDetector.isPreDetectedExplicit(uniqueId))
    assertFalse(com.example.data.local.ExplicitContentDetector.isExplicit(cleanTrack))

    com.example.data.local.ExplicitContentDetector.markPreDetectedExplicit(uniqueId)
    assertTrue(com.example.data.local.ExplicitContentDetector.isPreDetectedExplicit(uniqueId))
    assertTrue(com.example.data.local.ExplicitContentDetector.isExplicit(cleanTrack))
  }

  @Test
  fun `dao persists playlist pin ordering sortMode and custom track reordering`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, SoundLapaDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    try {
      val dao = db.soundLapaDao()
      val t1 = TrackEntity(
        id = "ro_1", title = "A", artist = "X", genre = "Pop", durationMs = 120_000L,
        waveformJson = "[]", cachedFilePath = null, sourceUri = null, coverArtPath = null,
        accentColorHex = 0xFF8B5CF6L, secondaryColorHex = 0xFF5B21B6L,
        isUserUpload = false, isCachedOffline = false, fileSizeBytes = 0L,
      )
      val t2 = t1.copy(id = "ro_2", title = "B")
      dao.upsertTracks(listOf(t1, t2))

      dao.upsertPlaylist(PlaylistEntity(id = "pl_a", name = "Older Unpinned", description = "", createdAt = 100L))
      dao.upsertPlaylist(PlaylistEntity(id = "pl_b", name = "Newer Pinned", description = "", createdAt = 200L))
      dao.updatePlaylistPin("pl_a", isPinned = true, pinnedAtMs = 5000L)
      dao.updatePlaylistSortMode("pl_a", "TITLE")

      val orderedPlaylists = dao.observeAllPlaylists().first()
      assertEquals(listOf("pl_a", "pl_b"), orderedPlaylists.map { it.id })
      assertTrue(orderedPlaylists.first().isPinned)
      assertEquals("TITLE", orderedPlaylists.first().sortMode)

      val ref1 = PlaylistTrackCrossRef(playlistId = "pl_a", trackId = "ro_1", position = 0, addedAt = 100L)
      val ref2 = PlaylistTrackCrossRef(playlistId = "pl_a", trackId = "ro_2", position = 1, addedAt = 101L)
      dao.addTrackToPlaylist(ref1)
      dao.addTrackToPlaylist(ref2)

      dao.replacePlaylistTrackOrder("pl_a", listOf(ref2, ref1))
      val reorderedRefs = dao.observeOrderedPlaylistRefs().first().filter { it.playlistId == "pl_a" }
      assertEquals(listOf("ro_2", "ro_1"), reorderedRefs.map { it.trackId })
      assertEquals(listOf(0, 1), reorderedRefs.map { it.position })
    } finally {
      db.close()
    }
  }

  @Test
  fun `v3_4_5 strings changelog listening duration formatting and clip audio labels are populated across languages`() {
    listOf("ru", "en", "it").forEach { code ->
      val s = stringsForLanguage(code)
      assertEquals("v3.4.5", s.changelog.versions.first().version)
      assertTrue(s.changelog.versions.any { it.version == "v3.4.4" })
      assertTrue(s.changelog.versions.any { it.version == "v3.4.1" })
      assertTrue(s.aboutWhatsNewTitle.contains("3.4.5"))
      assertTrue(s.social.usernameClaimedButton.isNotBlank())
      assertTrue(s.social.developerBadgeInfoTitle.isNotBlank())
      assertTrue(s.social.developerBadgeInfoBody.isNotBlank())
      assertTrue(s.v34.importPlaylistShort.isNotBlank())
      assertTrue(s.v34.importPlaylistShort.length < s.v34.importPlaylistButton.length)
      assertTrue(s.social.settingsSignedInAsCaption.isNotBlank())
      assertTrue(s.social.settingsUsernamePrefixLabel.isNotBlank())
      assertTrue(s.devExtras.banUserButton.isNotBlank())
      assertTrue(s.devExtras.unbanUserButton.isNotBlank())
      assertTrue(s.devExtras.deleteUserFromServerButton.isNotBlank())
      assertTrue(s.v34.bannedScreenTitle.isNotBlank())
      assertTrue(s.v34.chooseArtistDialogTitle.isNotBlank())
      assertTrue(s.playerV33.clipAudioTrackLabel.isNotBlank())
      assertTrue(s.playerV33.clipAudioClipLabel.isNotBlank())
    }

    val ru = stringsForLanguage("ru")
    val en = stringsForLanguage("en")
    val it = stringsForLanguage("it")

    assertEquals("45 мин", ru.stats.minutesUnitShort(45))
    assertEquals("1 ч", ru.stats.minutesUnitShort(60))
    assertEquals("2 ч 15 мин", ru.stats.minutesUnitShort(135))
    assertEquals("1 д", ru.stats.minutesUnitShort(1440))
    assertEquals("2 д 3 ч", ru.stats.minutesUnitShort(3060))
    assertEquals("1 d 2 h", en.stats.minutesUnitShort(1560))
    assertEquals("1 g 2 h", it.stats.minutesUnitShort(1560))

    assertEquals("Пользователи", ru.devExtras.tabUsers)
    assertEquals("Вы вошли как", ru.social.settingsSignedInAsCaption)
    assertEquals("Юзернейм", ru.social.settingsUsernamePrefixLabel)
    assertEquals("Отправить на проверку", ru.playerV33.cropAvatarApplyButton)
    assertEquals("Пасхалка", ru.v34.easterEggTitle)
    assertEquals("катись нахуй отсюда", ru.v34.easterEggDescription)
    assertEquals("Звук трека", ru.playerV33.clipAudioTrackLabel)
    assertEquals("Звук клипа", ru.playerV33.clipAudioClipLabel)
  }

  @Test
  fun `play count session tracker credits once after 40s natural playback and rejects forward seeks`() {
    val tracker = com.example.player.PlayCountSessionTracker()
    tracker.onTrackStarted("track_a", startPositionMs = 0L)

    // Simulate 40 seconds of natural playback in 1s increments -> credits once at 40s
    var creditedCount = 0
    for (sec in 1..45) {
      if (tracker.onProgressSample("track_a", posMs = sec * 1_000L, isActuallyPlaying = true, wallDeltaMs = 1_000L)) {
        creditedCount++
      }
    }
    assertEquals(1, creditedCount)
    assertTrue(tracker.isCredited)

    // Looping back to < 3s starts a fresh session and earns another credit after 40s
    var loopCredited = false
    for (sec in 0..42) {
      if (tracker.onProgressSample("track_a", posMs = sec * 1_000L, isActuallyPlaying = true, wallDeltaMs = 1_000L)) {
        loopCredited = true
      }
    }
    assertTrue(loopCredited)

    // Forward seeking past 40s disqualifies play count credit for that session
    val seekTracker = com.example.player.PlayCountSessionTracker()
    seekTracker.onTrackStarted("track_b", startPositionMs = 0L)
    seekTracker.onUserSeek(fromPosMs = 2_000L, toPosMs = 41_000L)
    assertTrue(seekTracker.isSeekDisqualified)
    val creditedAfterSeek = (41..60).any { sec ->
      seekTracker.onProgressSample("track_b", posMs = sec * 1_000L, isActuallyPlaying = true, wallDeltaMs = 1_000L)
    }
    assertFalse(creditedAfterSeek)
  }

  @Test
  fun `easter egg search matcher and artist collaborator splitter work as specified`() {
    assertTrue(com.example.ui.screens.isEasterEggSearchQuery("Тайлер Винстон"))
    assertTrue(com.example.ui.screens.isEasterEggSearchQuery("тайлер  винстон!"))
    assertTrue(com.example.ui.screens.isEasterEggSearchQuery("Tyler Winston"))
    assertTrue(com.example.ui.screens.isEasterEggSearchQuery("@tylerw1nston"))
    assertFalse(com.example.ui.screens.isEasterEggSearchQuery("Miyagi"))
    assertFalse(com.example.ui.screens.isEasterEggSearchQuery(""))

    assertEquals(
      listOf("Miyagi", "Эндшпиль", "TumaniYO"),
      com.example.ui.components.splitArtistCredits("Miyagi & Эндшпиль, TumaniYO"),
    )
    assertEquals(
      listOf("Artist One", "Artist Two"),
      com.example.ui.components.splitArtistCredits("Artist One feat. Artist Two"),
    )
    assertEquals(
      listOf("Solo Artist"),
      com.example.ui.components.splitArtistCredits("Solo Artist"),
    )
  }

  @Test
  fun `music video activated state auto enables clip audio and clip duration only for non canvas clips`() {
    val fullMvStream = com.example.data.remote.ResolvedVideoStream(
      videoUrl = "https://example.com/mv.mp4",
      title = "Official Video",
      durationMs = 245_000L,
      sourcePageUrl = "https://youtube.com/watch?v=abc",
      isMuxed = true,
      isLoopingCanvas = false,
      sourceKind = com.example.data.remote.VideoStreamSource.YOUTUBE_MUSIC,
    )
    val mvUi = com.example.ui.MusicVideoUiState.activatedState(
      trackId = "track_mv_1",
      stream = fullMvStream,
      previousSessionId = 0,
    )
    assertTrue(mvUi.isVideoModeEnabled)
    assertTrue(mvUi.useClipAudio)
    assertEquals(245_000L, mvUi.clipDurationMs)
    assertEquals(1, mvUi.clipAudioSessionId)

    val canvasStream = com.example.data.remote.ResolvedVideoStream(
      videoUrl = "https://canvaz.scdn.co/upload/artist/canvas.cnvs.mp4",
      title = "Spotify Canvas",
      durationMs = 8_000L,
      sourcePageUrl = "https://open.spotify.com/track/123",
      isMuxed = false,
      isLoopingCanvas = true,
      sourceKind = com.example.data.remote.VideoStreamSource.SPOTIFY_CANVAS,
    )
    val canvasUi = com.example.ui.MusicVideoUiState.activatedState(
      trackId = "track_canvas_1",
      stream = canvasStream,
      previousSessionId = 1,
    )
    assertTrue(canvasUi.isVideoModeEnabled)
    assertFalse(canvasUi.useClipAudio)
    assertEquals(0L, canvasUi.clipDurationMs)
    assertEquals(1, canvasUi.clipAudioSessionId)
  }

  @Test
  fun `estimateUserCloudStorageBytes includes listeningStatsJson searchHistory friends and subscriptions`() {
    val baseProfile = com.example.data.remote.CloudUserProfile(
      userId = "u_weight_1",
      displayName = "Alex",
      username = "alex_music",
      email = "alex@example.com",
      accountUid = "SL-123456",
      appVersion = "3.4.4",
    )
    val baseBytes = com.example.data.remote.estimateUserCloudStorageBytes(
      profile = baseProfile,
      tracks = emptyList(),
      playlists = emptyList(),
      playlistItemsCount = 0,
    )
    val richProfile = baseProfile.copy(
      searchHistory = listOf("miyagi", "scriptonite", "lo-fi beats"),
      listeningStatsJson = """[{"trackId":"t1","title":"Song","artist":"Artist","genre":"Pop","listenedMs":3600000,"playedAtMs":1700000000000}]""",
    )
    val richBytes = com.example.data.remote.estimateUserCloudStorageBytes(
      profile = richProfile,
      tracks = emptyList(),
      playlists = emptyList(),
      playlistItemsCount = 4,
      friendsCount = 3,
      subscriptionsCount = 5,
    )
    assertTrue("Base profile bytes must be positive", baseBytes > 200L)
    assertTrue("Full account weight must include stats, history, items, friends, and subscriptions", richBytes > baseBytes + 3000L)
  }

  @Test
  fun `startupArtworkTracker waits until all registered visible covers settle`() {
    val tracker = com.example.ui.shaders.StartupArtworkTracker()
    assertFalse(tracker.snapshot.value.allSettled)

    tracker.register("cover_1")
    tracker.register("cover_2")
    assertFalse(tracker.snapshot.value.allSettled)
    assertEquals(2, tracker.snapshot.value.registered)
    assertEquals(0, tracker.snapshot.value.settled)

    tracker.markSettled("cover_1")
    assertFalse(tracker.snapshot.value.allSettled)
    assertEquals(1, tracker.snapshot.value.settled)

    tracker.markSettled("cover_2")
    assertTrue(tracker.snapshot.value.allSettled)
    assertEquals(2, tracker.snapshot.value.settled)

    tracker.register("cover_3")
    assertFalse(tracker.snapshot.value.allSettled)
    tracker.unregister("cover_3")
    assertTrue(tracker.snapshot.value.allSettled)
  }

  @Test
  fun `startupReadinessEvaluator enforces fast 1800ms cap and unlocks as soon as Home has content`() {
    assertEquals(1_800L, com.example.ui.components.StartupReadinessEvaluator.MAX_STARTUP_WAIT_MS)

    // Empty Home while initial feed is still loading -> keep waiting
    assertFalse(
      com.example.ui.components.StartupReadinessEvaluator.isHomeSectionsReady(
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

    // Cached/populated primary Home content -> fast-unlock immediately without waiting on remote refresh
    assertTrue(
      com.example.ui.components.StartupReadinessEvaluator.isHomeSectionsReady(
        quickPicksCount = 0,
        recommendedCount = 0,
        trendingCount = 8,
        filteredCount = 10,
        isOnline = true,
        isInitialFeedSettled = false,
        isRefreshingTrending = true,
        isRefreshingRecommendations = false,
      ),
    )

    // Offline with cached local tracks once feed is settled -> READY
    assertTrue(
      com.example.ui.components.StartupReadinessEvaluator.isHomeSectionsReady(
        quickPicksCount = 1,
        recommendedCount = 0,
        trendingCount = 0,
        filteredCount = 3,
        isOnline = false,
        isInitialFeedSettled = true,
        isRefreshingTrending = false,
        isRefreshingRecommendations = false,
      ),
    )
  }

  @Test
  fun `navBarGlassSpriteCache bakes padded 3D bitmaps, frozen tab snapshots, and 40 percent muted lens once`() {
    assertEquals(0.60f, com.example.ui.components.NavBarGlassSpriteCache.LENS_COLOR_INTENSITY_FACTOR, 0.001f)
    com.example.ui.components.NavBarGlassSpriteCache.clear()

    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    val first = com.example.ui.components.NavBarGlassSpriteCache.getOrBake(
      context = context,
      capsuleWidthPx = 900,
      capsuleHeightPx = 192,
      pillWidthPx = 270,
      pillHeightPx = 156,
      glowSizePx = 114,
      isDark = true,
      isAmoled = false,
      accent = androidx.compose.ui.graphics.Color(0xFF8B5CF6),
      unselectedIconColor = androidx.compose.ui.graphics.Color(0xFFB3B3B3),
      density = 3f,
    )
    assertTrue(first.capsuleBitmap.width > 900)
    assertTrue(first.capsuleBitmap.height > 192)
    assertTrue(first.lensBitmap.width > 270)
    assertTrue(first.lensBitmap.height > 156)
    assertEquals(114, first.iconGlowBitmap.width)
    assertEquals(114, first.iconGlowBitmap.height)
    assertEquals(3, first.frozenTabBitmaps.size)
    first.frozenTabBitmaps.forEach { frozen ->
      assertEquals(first.capsuleBitmap.width, frozen.width)
      assertEquals(first.capsuleBitmap.height, frozen.height)
    }

    // Identical parameters + nearby quantized accent hit the same cached sprite instance (zero re-bake)
    val second = com.example.ui.components.NavBarGlassSpriteCache.getOrBake(
      context = context,
      capsuleWidthPx = 900,
      capsuleHeightPx = 192,
      pillWidthPx = 270,
      pillHeightPx = 156,
      glowSizePx = 114,
      isDark = true,
      isAmoled = false,
      accent = androidx.compose.ui.graphics.Color(0xFF8C5DF7),
      unselectedIconColor = androidx.compose.ui.graphics.Color(0xFFB3B3B3),
      density = 3f,
    )
    assertTrue(first === second)

    // Clearing cache on memory pressure forces fresh bake on next access
    com.example.ui.components.NavBarGlassSpriteCache.clear()
    val afterClear = com.example.ui.components.NavBarGlassSpriteCache.getOrBake(
      context = context,
      capsuleWidthPx = 900,
      capsuleHeightPx = 192,
      pillWidthPx = 270,
      pillHeightPx = 156,
      glowSizePx = 114,
      isDark = true,
      isAmoled = false,
      accent = androidx.compose.ui.graphics.Color(0xFF8B5CF6),
      unselectedIconColor = androidx.compose.ui.graphics.Color(0xFFB3B3B3),
      density = 3f,
    )
    assertTrue(first !== afterClear)
  }

  @Test
  fun `mainTabNavController keeps visited tabs mounted and advances transition epochs cleanly`() {
    val controller = com.example.ui.components.MainTabNavController()
    assertEquals(com.example.ui.SoundLapaTab.HOME, controller.selectedTab)
    assertEquals(com.example.ui.SoundLapaTab.HOME, controller.previousTab)
    assertEquals(0, controller.transitionEpoch)
    assertEquals(setOf(com.example.ui.SoundLapaTab.HOME), controller.mountedTabs)

    // Pre-warming mounts the tab without switching selection or triggering a transition
    controller.prewarmTab(com.example.ui.SoundLapaTab.SEARCH)
    assertEquals(com.example.ui.SoundLapaTab.HOME, controller.selectedTab)
    assertEquals(0, controller.transitionEpoch)
    assertTrue(com.example.ui.SoundLapaTab.SEARCH in controller.mountedTabs)

    // Selecting Library mounts it and starts a HOME -> LIBRARY transition
    controller.selectTab(com.example.ui.SoundLapaTab.LIBRARY)
    assertEquals(com.example.ui.SoundLapaTab.LIBRARY, controller.selectedTab)
    assertEquals(com.example.ui.SoundLapaTab.HOME, controller.previousTab)
    assertEquals(1, controller.transitionEpoch)
    assertEquals(
      setOf(
        com.example.ui.SoundLapaTab.HOME,
        com.example.ui.SoundLapaTab.SEARCH,
        com.example.ui.SoundLapaTab.LIBRARY,
      ),
      controller.mountedTabs,
    )

    // Re-selecting the same tab is a no-op
    controller.selectTab(com.example.ui.SoundLapaTab.LIBRARY)
    assertEquals(1, controller.transitionEpoch)

    // Settling clears previousTab -> selectedTab
    controller.markTransitionSettled()
    assertEquals(com.example.ui.SoundLapaTab.LIBRARY, controller.previousTab)
  }
}




