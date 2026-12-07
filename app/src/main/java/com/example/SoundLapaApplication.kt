package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.imageLoader
import coil.memory.MemoryCache
import com.example.audio.AudioCacheManager
import com.example.data.local.SoundLapaDatabase
import com.example.data.local.SoundLapaPreferences
import com.example.data.remote.AudiusRepository
import com.example.data.remote.FullStreamResolver
import com.example.data.remote.PlaylistImporter
import com.example.player.PlaybackController
import com.example.ui.cache.PlaylistVisualCache
import com.example.ui.components.NavBarGlassSpriteCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class SoundLapaApplication : Application(), ImageLoaderFactory {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val database by lazy { SoundLapaDatabase.getInstance(this) }
    val dao by lazy { database.soundLapaDao() }
    val preferences by lazy { SoundLapaPreferences(this) }
    val audioCacheManager by lazy { AudioCacheManager(this, dao) }
    val audiusRepository by lazy { AudiusRepository(this, dao) }
    val playlistImporter by lazy { PlaylistImporter(this, dao, audiusRepository) }
    val playbackController by lazy { PlaybackController(this, dao, preferences, appScope) }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.22)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("coil_image_cache"))
                    .maxSizeBytes(128L * 1024L * 1024L)
                    .build()
            }
            .respectCacheHeaders(false)
            .allowHardware(true)
            .crossfade(false)
            .build()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            PlaylistVisualCache.trimMemory(level)
            NavBarGlassSpriteCache.clear()
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            runCatching { imageLoader.memoryCache?.clear() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val initialSettings = preferences.currentSettings()
        // Pre-open Room SQLite on IO immediately so it is ready before MainActivity finishes first composition.
        appScope.launch(Dispatchers.IO) {
            runCatching { database.openHelper.readableDatabase }
        }
        // Defer heavy network/cache/cleanup singletons so cold-start Main Thread & Room queries have zero contention.
        appScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(800L)
            FullStreamResolver.isDataSaverEnabled = initialSettings.dataSaverEnabled
            FullStreamResolver.isBatterySaverEnabled = initialSettings.batterySaverEnabled
            FullStreamResolver.configureHttpCache(cacheDir)
            FullStreamResolver.warmUpAsync()
            PlaylistVisualCache.warmDiskIndexAsync(this@SoundLapaApplication, appScope)
            audioCacheManager.purgeLegacyStarterTracks()
        }
    }
}
