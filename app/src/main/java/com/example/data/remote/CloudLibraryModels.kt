package com.example.data.remote

import android.net.Uri
import androidx.annotation.Keep
import com.example.data.local.ListeningPlayEvent
import com.example.data.local.ListeningStatsAggregator
import com.example.data.local.PlaylistEntity
import com.example.data.local.SoundLapUidFormatter
import com.example.data.local.TrackEntity
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.PropertyName
import com.google.firebase.firestore.ServerTimestamp
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest

internal fun safeFirestoreDocId(rawId: String): String {
    val trimmed = rawId.trim()
    if (trimmed.length in 1..128 && trimmed.matches(Regex("^[a-zA-Z0-9_\\-]+$"))) {
        return trimmed
    }
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(trimmed.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
        .take(24)
    val sanitizedPrefix = trimmed
        .replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        .trim('_')
        .take(96)
    return if (sanitizedPrefix.isNotEmpty()) {
        "${sanitizedPrefix}_$digest"
    } else {
        "doc_$digest"
    }
}

internal fun playlistItemDocId(playlistId: String, trackId: String): String =
    safeFirestoreDocId("${safeFirestoreDocId(playlistId)}__${safeFirestoreDocId(trackId)}")

internal const val DEFAULT_CLOUD_QUOTA_BYTES: Long = 1_073_741_824L // 1 GiB Firebase Spark Firestore free-tier quota
internal const val MAX_CLOUD_AVATAR_LEN = 24_000
private const val MAX_CLOUD_URL_LEN = 360
private const val FIRESTORE_DOC_OVERHEAD_BYTES = 160L

private val STRIP_TRACKING_PARAMS = setOf(
    "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
    "si", "fbclid", "gclid", "igshid", "feature", "ref", "nd", "usp",
)

internal fun compactCloudUrl(raw: String?, maxLen: Int = MAX_CLOUD_URL_LEN): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("soundlapa://", ignoreCase = true) || trimmed.startsWith("soundlap://", ignoreCase = true)) {
        return trimmed.take(maxLen)
    }
    if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
        return null
    }
    val parsed = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return trimmed.take(maxLen)
    val queryNames = runCatching { parsed.queryParameterNames }.getOrDefault(emptySet())
    if (queryNames.isEmpty() || queryNames.none { it.lowercase() in STRIP_TRACKING_PARAMS }) {
        return trimmed.take(maxLen)
    }
    val builder = parsed.buildUpon().clearQuery()
    queryNames.forEach { key ->
        if (key.lowercase() !in STRIP_TRACKING_PARAMS) {
            parsed.getQueryParameters(key).forEach { value ->
                builder.appendQueryParameter(key, value)
            }
        }
    }
    return builder.build().toString().take(maxLen)
}

internal fun sanitizeCloudSourceUri(track: TrackEntity): String? {
    val compacted = compactCloudUrl(track.sourceUri, MAX_CLOUD_URL_LEN)
    if (compacted != null) {
        return compacted
    }
    // Preserve playable search-resolution fallback if original was local content URI
    if (track.title.isNotBlank() && track.artist.isNotBlank()) {
        val fallback = "soundlapa://resolve-full?artist=${Uri.encode(track.artist.take(80))}&title=${Uri.encode(track.title.take(80))}"
        if (fallback.length <= MAX_CLOUD_URL_LEN) return fallback
    }
    return null
}

internal fun sanitizeCloudCoverArt(coverArtPath: String?): String? =
    compactCloudUrl(coverArtPath, 960)

internal fun compactCloudTrackDescription(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val lower = trimmed.lowercase()
    if (lower == "загружено пользователем" ||
        lower == "авто-загружено в офлайн-кэш soundlapa" ||
        lower == "авто-загружено в кэш soundlap" ||
        lower == "auto-imported"
    ) {
        return null
    }
    return trimmed.take(120)
}

const val DEVELOPER_DEFAULT_HANDLE: String = "tylerw1nston"

internal fun normalizeUsernameHandle(raw: String): String =
    raw.trim().removePrefix("@").lowercase()

internal fun isValidUsernameHandle(handle: String): Boolean =
    handle.matches(Regex("^[a-z0-9_]{3,24}$"))

internal fun artistSubscriptionDocId(artistName: String): String =
    safeFirestoreDocId("art_${artistName.trim().lowercase()}")

data class CloudUserSettings(
    val appLanguage: String = "ru",
    val darkLiquidGlass: Boolean = true,
    val themeMode: String? = null,
    val accentColorArgb: Long = 0xFF8B5CF6L,
    val smoothTransitionEnabled: Boolean = true,
    val smoothTransitionDurationSec: Int = 3,
    val hapticsEnabled: Boolean = true,
    val hapticIntensity: Int = 70,
    val autoCacheOnPlay: Boolean = true,
    val dataSaverEnabled: Boolean = false,
    val autoUploadEnabled: Boolean = true,
    val batterySaverEnabled: Boolean = false,
    val audioFocusMode: String = "PAUSE",
    val updatedAtMs: Long = 0L,
) {
    fun resolvedThemeMode(): String {
        val normalized = themeMode?.trim()?.uppercase()
        return if (normalized in setOf("LIGHT", "DARK", "AMOLED")) {
            normalized!!
        } else if (darkLiquidGlass) {
            "DARK"
        } else {
            "LIGHT"
        }
    }

    fun toMap(): Map<String, Any> = mapOf(
        "appLanguage" to appLanguage.trim().ifBlank { "ru" }.take(10),
        "darkLiquidGlass" to darkLiquidGlass,
        "themeMode" to resolvedThemeMode(),
        "accentColorArgb" to accentColorArgb,
        "smoothTransitionEnabled" to smoothTransitionEnabled,
        "smoothTransitionDurationSec" to smoothTransitionDurationSec.coerceIn(1, 10),
        "hapticsEnabled" to hapticsEnabled,
        "hapticIntensity" to hapticIntensity.coerceIn(10, 100),
        "autoCacheOnPlay" to autoCacheOnPlay,
        "dataSaverEnabled" to dataSaverEnabled,
        "autoUploadEnabled" to autoUploadEnabled,
        "batterySaverEnabled" to batterySaverEnabled,
        "audioFocusMode" to (if (audioFocusMode in setOf("PAUSE", "DUCK", "MIX")) audioFocusMode else "PAUSE"),
        "updatedAtMs" to updatedAtMs.coerceAtLeast(0L),
    )

    companion object {
        fun fromSoundLapaSettings(s: com.example.data.local.SoundLapaSettings): CloudUserSettings =
            CloudUserSettings(
                appLanguage = s.appLanguage,
                darkLiquidGlass = s.themeMode.isDark,
                themeMode = s.themeMode.name,
                accentColorArgb = s.accentColorArgb,
                smoothTransitionEnabled = s.smoothTransitionEnabled,
                smoothTransitionDurationSec = s.smoothTransitionDurationSec,
                hapticsEnabled = s.hapticsEnabled,
                hapticIntensity = s.hapticIntensity,
                autoCacheOnPlay = s.autoCacheOnPlay,
                dataSaverEnabled = s.dataSaverEnabled,
                autoUploadEnabled = s.autoUploadEnabled,
                batterySaverEnabled = s.batterySaverEnabled,
                audioFocusMode = s.audioFocusMode.name,
                updatedAtMs = s.settingsUpdatedAtMs,
            )

        fun fromRawMap(map: Map<String, Any?>?): CloudUserSettings? {
            if (map == null || map.isEmpty()) return null
            val rawFocus = (map["audioFocusMode"] as? String)?.trim()?.uppercase()
            val normalizedFocus = if (rawFocus in setOf("PAUSE", "DUCK", "MIX")) rawFocus!! else "PAUSE"
            val darkFlag = map["darkLiquidGlass"] as? Boolean ?: true
            val rawTheme = (map["themeMode"] as? String)?.trim()?.uppercase()
            val normalizedTheme = if (rawTheme in setOf("LIGHT", "DARK", "AMOLED")) {
                rawTheme!!
            } else if (darkFlag) {
                "DARK"
            } else {
                "LIGHT"
            }
            return CloudUserSettings(
                appLanguage = (map["appLanguage"] as? String)?.take(10)?.ifBlank { "ru" } ?: "ru",
                darkLiquidGlass = normalizedTheme != "LIGHT",
                themeMode = normalizedTheme,
                accentColorArgb = (map["accentColorArgb"] as? Number)?.toLong() ?: 0xFF8B5CF6L,
                smoothTransitionEnabled = map["smoothTransitionEnabled"] as? Boolean ?: true,
                smoothTransitionDurationSec = ((map["smoothTransitionDurationSec"] as? Number)?.toInt() ?: 3).coerceIn(1, 10),
                hapticsEnabled = map["hapticsEnabled"] as? Boolean ?: true,
                hapticIntensity = ((map["hapticIntensity"] as? Number)?.toInt() ?: 70).coerceIn(10, 100),
                autoCacheOnPlay = map["autoCacheOnPlay"] as? Boolean ?: true,
                dataSaverEnabled = map["dataSaverEnabled"] as? Boolean ?: false,
                autoUploadEnabled = map["autoUploadEnabled"] as? Boolean ?: true,
                batterySaverEnabled = map["batterySaverEnabled"] as? Boolean ?: false,
                audioFocusMode = normalizedFocus,
                updatedAtMs = (map["updatedAtMs"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L,
            )
        }
    }
}

@IgnoreExtraProperties
data class CloudUserProfile(
    @DocumentId val docId: String = "",
    val userId: String = "",
    val displayName: String = "",
    val username: String? = null,
    val email: String? = null,
    val photoUrl: String? = null,
    val bio: String? = null,
    val avatarBlocked: Boolean = false,
    val accountUid: String? = null,
    val searchHistory: List<String>? = null,
    val listeningStatsJson: String? = null,
    val settings: Map<String, Any?>? = null,
    @get:PropertyName("isOnline")
    @set:PropertyName("isOnline")
    var isOnline: Boolean = false,
    val lastActiveAtMs: Long = 0L,
    val currentTrackId: String? = null,
    val currentTrackTitle: String? = null,
    val currentTrackArtist: String? = null,
    val currentTrackCoverUrl: String? = null,
    @get:PropertyName("currentTrackIsPlaying")
    @set:PropertyName("currentTrackIsPlaying")
    var currentTrackIsPlaying: Boolean = false,
    val currentTrackUpdatedAtMs: Long = 0L,
    val appVersion: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun parsedSettings(): CloudUserSettings? = CloudUserSettings.fromRawMap(settings)

    fun parsedListeningEvents(): List<ListeningPlayEvent> {
        val raw = listeningStatsJson?.trim().orEmpty()
        if (raw.isEmpty()) return emptyList()
        return runCatching {
            ListeningStatsAggregator.pruneOldEvents(Json.decodeFromString<List<ListeningPlayEvent>>(raw))
        }.getOrDefault(emptyList())
    }

    fun toCreateMap(uid: String): Map<String, Any> = buildMap {
        put("userId", uid)
        put("displayName", displayName.trim().ifBlank { "SoundLap User" }.take(64))
        username?.let(::normalizeUsernameHandle)?.takeIf(::isValidUsernameHandle)?.let { put("username", it) }
        email?.trim()?.takeIf { it.isNotEmpty() }?.let { put("email", it.take(120)) }
        if (!avatarBlocked) {
            photoUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { put("photoUrl", it.take(MAX_CLOUD_AVATAR_LEN)) }
        } else {
            put("avatarBlocked", true)
        }
        bio?.trim()?.takeIf { it.isNotEmpty() }?.let { put("bio", it.take(180)) }
        put("accountUid", accountUid?.takeIf { it.length in 3..32 } ?: SoundLapUidFormatter.format(uid))
        searchHistory?.let { list ->
            val clean = list.map { it.trim() }.filter { it.length >= 2 }.take(25)
            put("searchHistory", clean)
        }
        listeningStatsJson?.trim()?.takeIf { it.isNotEmpty() && it.length <= 75_000 }?.let {
            put("listeningStatsJson", it)
        }
        settings?.let { raw ->
            CloudUserSettings.fromRawMap(raw)?.let { put("settings", it.toMap()) }
        }
        appVersion?.trim()?.takeIf { it.isNotEmpty() }?.let { put("appVersion", it.take(32)) }
        put("createdAt", FieldValue.serverTimestamp())
        put("updatedAt", FieldValue.serverTimestamp())
    }

    fun toUpdateMap(includeBio: Boolean = true, includeSettings: Boolean = false): Map<String, Any> = buildMap {
        put("displayName", displayName.trim().ifBlank { "SoundLap User" }.take(64))
        username?.let(::normalizeUsernameHandle)?.takeIf(::isValidUsernameHandle)?.let { put("username", it) }
        email?.trim()?.takeIf { it.isNotEmpty() }?.let { put("email", it.take(120)) }
        if (avatarBlocked) {
            put("avatarBlocked", true)
        } else {
            photoUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { put("photoUrl", it.take(MAX_CLOUD_AVATAR_LEN)) }
        }
        if (includeBio) {
            put("bio", bio?.trim()?.take(180) ?: "")
        }
        accountUid?.trim()?.takeIf { it.length in 3..32 }?.let { put("accountUid", it) }
        appVersion?.trim()?.takeIf { it.isNotEmpty() }?.let { put("appVersion", it.take(32)) }
        if (includeSettings) {
            CloudUserSettings.fromRawMap(settings)?.let { put("settings", it.toMap()) }
        }
        put("updatedAt", FieldValue.serverTimestamp())
    }

    companion object {
        fun encodeListeningEventsForCloud(events: List<ListeningPlayEvent>): String? {
            if (events.isEmpty()) return null
            val pruned = ListeningStatsAggregator.pruneOldEvents(events)
            if (pruned.isEmpty()) return null
            // Keep under 75KB so Firestore user doc stays compact alongside settings
            var count = minOf(pruned.size, 260)
            while (count > 0) {
                val slice = pruned.take(count).map { ev ->
                    ev.copy(
                        title = ev.title.take(80),
                        artist = ev.artist.take(80),
                        genre = ev.genre.take(32),
                        coverArtPath = null, // Keep cloud JSON super compact
                    )
                }
                val encoded = Json.encodeToString(slice)
                if (encoded.length <= 75_000) return encoded
                count = (count * 2) / 3
            }
            return null
        }
    }
}

@IgnoreExtraProperties
data class CloudPublicProfile(
    @DocumentId val docId: String = "",
    val userId: String = "",
    val displayName: String = "",
    val username: String? = null,
    val photoUrl: String? = null,
    val bio: String? = null,
    @get:PropertyName("isDeveloper")
    @set:PropertyName("isDeveloper")
    var isDeveloper: Boolean = false,
    @get:PropertyName("isModerator")
    @set:PropertyName("isModerator")
    var isModerator: Boolean = false,
    @get:PropertyName("isPublic")
    @set:PropertyName("isPublic")
    var isPublic: Boolean = true,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toWriteMap(
        uid: String,
        allowDeveloperFlag: Boolean,
        allowModeratorFlag: Boolean = false,
    ): Map<String, Any> = buildMap {
        put("userId", uid)
        put("displayName", displayName.trim().ifBlank { "SoundLap User" }.take(64))
        username?.let(::normalizeUsernameHandle)?.takeIf(::isValidUsernameHandle)?.let { put("username", it) }
        photoUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { put("photoUrl", it.take(MAX_CLOUD_AVATAR_LEN)) }
        bio?.trim()?.takeIf { it.isNotEmpty() }?.let { put("bio", it.take(180)) }
        put("isDeveloper", allowDeveloperFlag && isDeveloper)
        if (allowModeratorFlag && isModerator) {
            put("isModerator", true)
        }
        put("isPublic", true)
        put("updatedAt", FieldValue.serverTimestamp())
    }
}

@Keep
@IgnoreExtraProperties
data class CloudAppUpdatePolicy(
    @DocumentId val docId: String = "",
    val enabled: Boolean = false,
    val minVersionCode: Int = 1,
    val latestVersionName: String? = null,
    val message: String? = null,
    val updateUrl: String? = null,
    val updatedByUid: String = "",
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun isUpdateRequiredFor(currentVersionCode: Int): Boolean =
        enabled && minVersionCode > currentVersionCode

    fun toWriteMap(actorUid: String): Map<String, Any> = buildMap {
        put("enabled", enabled)
        put("minVersionCode", minVersionCode.coerceIn(1, 1_000_000))
        latestVersionName?.trim()?.takeIf { it.isNotEmpty() }?.let {
            put("latestVersionName", it.take(32))
        }
        message?.trim()?.takeIf { it.isNotEmpty() }?.let {
            put("message", it.take(500))
        }
        updateUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { rawUrl ->
            val safeUrl = rawUrl.take(500)
            require(safeUrl.length >= 10 && safeUrl.startsWith("https://")) {
                "Update URL must start with https://"
            }
            put("updateUrl", safeUrl)
        }
        put("updatedByUid", actorUid)
        put("updatedAt", FieldValue.serverTimestamp())
    }
}

@Keep
@IgnoreExtraProperties
data class CloudUserForcedUpdate(
    @DocumentId val docId: String = "",
    val userId: String = "",
    val minVersionCode: Int = 1,
    val requireImmediate: Boolean = false,
    val latestVersionName: String? = null,
    val message: String? = null,
    val updateUrl: String? = null,
    val forcedByUid: String = "",
    val forcedAtMs: Long = 0L,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun isUpdateRequiredFor(currentVersionCode: Int): Boolean =
        requireImmediate || minVersionCode > currentVersionCode

    fun toEffectivePolicy(globalFallback: CloudAppUpdatePolicy? = null): CloudAppUpdatePolicy =
        CloudAppUpdatePolicy(
            docId = docId.ifBlank { userId },
            enabled = true,
            minVersionCode = minVersionCode,
            latestVersionName = latestVersionName?.trim()?.takeIf { it.isNotEmpty() }
                ?: globalFallback?.latestVersionName,
            message = message?.trim()?.takeIf { it.isNotEmpty() }
                ?: globalFallback?.message,
            updateUrl = updateUrl?.trim()?.takeIf { it.isNotEmpty() }
                ?: globalFallback?.updateUrl,
            updatedByUid = forcedByUid,
            updatedAt = updatedAt,
        )

    fun toWriteMap(targetUid: String, actorUid: String): Map<String, Any> = buildMap {
        put("userId", safeFirestoreDocId(targetUid))
        put("minVersionCode", minVersionCode.coerceIn(1, 1_000_000))
        put("requireImmediate", requireImmediate)
        latestVersionName?.trim()?.takeIf { it.isNotEmpty() }?.let {
            put("latestVersionName", it.take(32))
        }
        message?.trim()?.takeIf { it.isNotEmpty() }?.let {
            put("message", it.take(500))
        }
        updateUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { rawUrl ->
            val safeUrl = rawUrl.take(500)
            require(safeUrl.length >= 10 && safeUrl.startsWith("https://")) {
                "Update URL must start with https://"
            }
            put("updateUrl", safeUrl)
        }
        put("forcedByUid", actorUid)
        put("forcedAtMs", forcedAtMs.coerceAtLeast(0L))
        put("updatedAt", FieldValue.serverTimestamp())
    }
}

@IgnoreExtraProperties
data class CloudUsernameHandle(
    @DocumentId val docId: String = "",
    val username: String = "",
    val userId: String = "",
    val displayName: String = "",
    val photoUrl: String? = null,
    @get:PropertyName("isDeveloper")
    @set:PropertyName("isDeveloper")
    var isDeveloper: Boolean = false,
    @get:PropertyName("isModerator")
    @set:PropertyName("isModerator")
    var isModerator: Boolean = false,
    @get:PropertyName("isPublic")
    @set:PropertyName("isPublic")
    var isPublic: Boolean = true,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toWriteMap(
        uid: String,
        allowDeveloperFlag: Boolean,
        allowModeratorFlag: Boolean = false,
    ): Map<String, Any> = buildMap {
        val handle = normalizeUsernameHandle(username)
        put("username", handle)
        put("userId", uid)
        put("displayName", displayName.trim().ifBlank { "SoundLap User" }.take(64))
        photoUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { put("photoUrl", it.take(MAX_CLOUD_AVATAR_LEN)) }
        put("isDeveloper", allowDeveloperFlag && isDeveloper)
        if (allowModeratorFlag && isModerator) {
            put("isModerator", true)
        }
        put("isPublic", true)
        put("updatedAt", FieldValue.serverTimestamp())
    }
}

@IgnoreExtraProperties
data class CloudFriend(
    @DocumentId val docId: String = "",
    val userId: String = "",
    val friendUid: String = "",
    val username: String? = null,
    val displayName: String = "",
    val photoUrl: String? = null,
    @get:PropertyName("isDeveloper")
    @set:PropertyName("isDeveloper")
    var isDeveloper: Boolean = false,
    @get:PropertyName("isModerator")
    @set:PropertyName("isModerator")
    var isModerator: Boolean = false,
    val addedAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toCreateMap(uid: String): Map<String, Any> = buildMap {
        put("userId", uid)
        put("friendUid", safeFirestoreDocId(friendUid))
        username?.let(::normalizeUsernameHandle)?.takeIf(::isValidUsernameHandle)?.let { put("username", it) }
        put("displayName", displayName.trim().ifBlank { "SoundLap User" }.take(64))
        photoUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { put("photoUrl", it.take(MAX_CLOUD_AVATAR_LEN)) }
        put("isDeveloper", isDeveloper)
        if (isModerator) put("isModerator", true)
        put("addedAtMs", addedAtMs.coerceAtLeast(0L))
        put("createdAt", FieldValue.serverTimestamp())
        put("updatedAt", FieldValue.serverTimestamp())
    }

    fun toUpdateMap(): Map<String, Any> = buildMap {
        username?.let(::normalizeUsernameHandle)?.takeIf(::isValidUsernameHandle)?.let { put("username", it) }
        put("displayName", displayName.trim().ifBlank { "SoundLap User" }.take(64))
        photoUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { put("photoUrl", it.take(MAX_CLOUD_AVATAR_LEN)) }
        put("isDeveloper", isDeveloper)
        if (isModerator) put("isModerator", true)
        put("addedAtMs", addedAtMs.coerceAtLeast(0L))
        put("updatedAt", FieldValue.serverTimestamp())
    }
}

@IgnoreExtraProperties
data class CloudArtistSubscription(
    @DocumentId val docId: String = "",
    val userId: String = "",
    val artistKey: String = "",
    val artistName: String = "",
    val avatarUrl: String? = null,
    val soundCloudUrl: String? = null,
    val spotifyArtistId: String? = null,
    val subscribedAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toCreateMap(uid: String): Map<String, Any> = buildMap {
        val safeKey = safeFirestoreDocId(artistKey.ifBlank { artistSubscriptionDocId(artistName) })
        put("userId", uid)
        put("artistKey", safeKey)
        put("artistName", artistName.trim().ifBlank { "Artist" }.take(120))
        compactCloudUrl(avatarUrl, 320)?.let { put("avatarUrl", it) }
        compactCloudUrl(soundCloudUrl, 320)?.let { put("soundCloudUrl", it) }
        spotifyArtistId?.trim()?.takeIf { it.isNotEmpty() }?.let { put("spotifyArtistId", it.take(160)) }
        put("subscribedAtMs", subscribedAtMs.coerceAtLeast(0L))
        put("createdAt", FieldValue.serverTimestamp())
        put("updatedAt", FieldValue.serverTimestamp())
    }

    fun toUpdateMap(): Map<String, Any> = buildMap {
        put("artistName", artistName.trim().ifBlank { "Artist" }.take(120))
        compactCloudUrl(avatarUrl, 320)?.let { put("avatarUrl", it) }
        compactCloudUrl(soundCloudUrl, 320)?.let { put("soundCloudUrl", it) }
        spotifyArtistId?.trim()?.takeIf { it.isNotEmpty() }?.let { put("spotifyArtistId", it.take(160)) }
        put("subscribedAtMs", subscribedAtMs.coerceAtLeast(0L))
        put("updatedAt", FieldValue.serverTimestamp())
    }
}

enum class BugReportStatus(val wireValue: String) {
    OPEN("open"),
    IN_PROGRESS("in_progress"),
    RESOLVED("resolved");

    companion object {
        fun fromWire(raw: String?): BugReportStatus =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: OPEN
    }
}

@IgnoreExtraProperties
data class CloudBugReport(
    @DocumentId val docId: String = "",
    val reportId: String = "",
    val userId: String = "",
    val reporterName: String = "",
    val reporterAvatarUrl: String? = null,
    val message: String = "",
    val appVersion: String = "",
    val status: String = BugReportStatus.OPEN.wireValue,
    val createdAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun parsedStatus(): BugReportStatus = BugReportStatus.fromWire(status)

    fun toCreateMap(uid: String): Map<String, Any> = buildMap {
        put("reportId", safeFirestoreDocId(reportId.ifBlank { "rep_${System.currentTimeMillis()}" }))
        put("userId", uid)
        put("reporterName", reporterName.trim().ifBlank { "SoundLap User" }.take(64))
        reporterAvatarUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { put("reporterAvatarUrl", it.take(MAX_CLOUD_AVATAR_LEN)) }
        put("message", message.trim().ifBlank { "Bug report" }.take(1000))
        put("appVersion", appVersion.trim().ifBlank { "3.4.5" }.take(32))
        put("status", BugReportStatus.OPEN.wireValue)
        put("createdAtMs", createdAtMs.coerceAtLeast(0L))
        put("createdAt", FieldValue.serverTimestamp())
    }
}

enum class AvatarModerationStatus(val wireValue: String) {
    PENDING("pending"),
    APPROVED("approved"),
    REJECTED("rejected");

    companion object {
        fun fromWire(raw: String?): AvatarModerationStatus =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: PENDING
    }
}

@IgnoreExtraProperties
data class CloudAvatarModerationRequest(
    @DocumentId val docId: String = "",
    val userId: String = "",
    val accountUid: String = "",
    val displayName: String = "",
    val username: String? = null,
    val currentPhotoUrl: String? = null,
    val proposedPhotoUrl: String = "",
    val status: String = AvatarModerationStatus.PENDING.wireValue,
    val rejectReason: String? = null,
    val reviewedByUid: String? = null,
    val reviewedByName: String? = null,
    val createdAtMs: Long = 0L,
    val reviewedAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun parsedStatus(): AvatarModerationStatus = AvatarModerationStatus.fromWire(status)

    fun toCreateMap(uid: String): Map<String, Any> = buildMap {
        put("userId", uid)
        put("accountUid", accountUid.trim().takeIf { it.length in 3..32 } ?: SoundLapUidFormatter.format(uid))
        put("displayName", displayName.trim().ifBlank { "SoundLap User" }.take(64))
        username?.let(::normalizeUsernameHandle)?.takeIf(::isValidUsernameHandle)?.let { put("username", it) }
        currentPhotoUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { put("currentPhotoUrl", it.take(MAX_CLOUD_AVATAR_LEN)) }
        put("proposedPhotoUrl", proposedPhotoUrl.trim().take(MAX_CLOUD_AVATAR_LEN))
        put("status", AvatarModerationStatus.PENDING.wireValue)
        put("createdAtMs", createdAtMs.coerceAtLeast(0L))
        put("createdAt", FieldValue.serverTimestamp())
        put("updatedAt", FieldValue.serverTimestamp())
    }
}

@IgnoreExtraProperties
data class CloudSavedTrack(
    @DocumentId val docId: String = "",
    val userId: String = "",
    val trackId: String = "",
    val title: String = "",
    val artist: String = "",
    val genre: String = "",
    val durationMs: Long = 0L,
    val sourceUri: String? = null,
    val coverArtPath: String? = null,
    val accentColorHex: Long = 0xFF8B5CF6L,
    val secondaryColorHex: Long = 0xFF5CE1E6L,
    @get:PropertyName("isUserUpload")
    @set:PropertyName("isUserUpload")
    var isUserUpload: Boolean = false,
    @get:PropertyName("isLiked")
    @set:PropertyName("isLiked")
    var isLiked: Boolean = false,
    val playCount: Long = 0L,
    val likeCount: Long = 0L,
    val description: String? = null,
    val albumTitle: String? = null,
    val trackCreatedAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toCreateMap(uid: String): Map<String, Any> = buildMap {
        put("userId", uid)
        put("trackId", trackId.trim().ifBlank { "track_${System.currentTimeMillis()}" }.take(140))
        put("title", title.trim().ifBlank { "Unknown Track" }.take(120))
        put("artist", artist.trim().ifBlank { "Unknown Artist" }.take(120))
        put("genre", genre.trim().take(40))
        put("durationMs", durationMs.coerceAtLeast(0L))
        compactCloudUrl(sourceUri, MAX_CLOUD_URL_LEN)?.let { put("sourceUri", it) }
        compactCloudUrl(coverArtPath, 320)?.let { put("coverArtPath", it) }
        put("accentColorHex", accentColorHex)
        put("secondaryColorHex", secondaryColorHex)
        put("isUserUpload", isUserUpload)
        put("isLiked", isLiked)
        put("playCount", playCount.coerceAtLeast(0L))
        put("likeCount", likeCount.coerceAtLeast(0L))
        compactCloudTrackDescription(description)?.let { put("description", it) }
        albumTitle?.trim()?.takeIf { it.isNotEmpty() }?.let { put("albumTitle", it.take(100)) }
        put("trackCreatedAtMs", trackCreatedAtMs.coerceAtLeast(0L))
        put("createdAt", FieldValue.serverTimestamp())
        put("updatedAt", FieldValue.serverTimestamp())
    }

    fun toUpdateMap(): Map<String, Any> = buildMap {
        put("title", title.trim().ifBlank { "Unknown Track" }.take(120))
        put("artist", artist.trim().ifBlank { "Unknown Artist" }.take(120))
        put("genre", genre.trim().take(40))
        put("durationMs", durationMs.coerceAtLeast(0L))
        compactCloudUrl(sourceUri, MAX_CLOUD_URL_LEN)?.let { put("sourceUri", it) }
        compactCloudUrl(coverArtPath, 320)?.let { put("coverArtPath", it) }
        put("accentColorHex", accentColorHex)
        put("secondaryColorHex", secondaryColorHex)
        put("isUserUpload", isUserUpload)
        put("isLiked", isLiked)
        put("playCount", playCount.coerceAtLeast(0L))
        put("likeCount", likeCount.coerceAtLeast(0L))
        compactCloudTrackDescription(description)?.let { put("description", it) }
        albumTitle?.trim()?.takeIf { it.isNotEmpty() }?.let { put("albumTitle", it.take(100)) }
        put("trackCreatedAtMs", trackCreatedAtMs.coerceAtLeast(0L))
        put("updatedAt", FieldValue.serverTimestamp())
    }

    fun toLocalTrackEntity(existing: TrackEntity?): TrackEntity {
        val localSource = existing?.sourceUri?.takeIf {
            it.startsWith("content://") || it.startsWith("file://")
        }
        val localCover = existing?.coverArtPath?.takeIf {
            !it.startsWith("http", ignoreCase = true)
        }
        return TrackEntity(
            id = trackId,
            title = existing?.takeIf { it.isUserUpload }?.title ?: title,
            artist = existing?.takeIf { it.isUserUpload }?.artist ?: artist,
            genre = genre.ifBlank { existing?.genre ?: "Pop" },
            durationMs = durationMs.coerceAtLeast(existing?.durationMs ?: 0L),
            waveformJson = existing?.waveformJson ?: TrackEntity.encodeWaveform(TrackEntity.defaultWaveform()),
            cachedFilePath = existing?.cachedFilePath,
            sourceUri = localSource ?: sourceUri ?: existing?.sourceUri,
            coverArtPath = localCover ?: coverArtPath ?: existing?.coverArtPath,
            accentColorHex = accentColorHex,
            secondaryColorHex = secondaryColorHex,
            isUserUpload = isUserUpload || (existing?.isUserUpload == true),
            isAutoImported = existing?.isAutoImported ?: false,
            isCachedOffline = existing?.isCachedOffline ?: false,
            fileSizeBytes = existing?.fileSizeBytes ?: 0L,
            playCount = maxOf(playCount.toInt(), existing?.playCount ?: 0),
            likeCount = maxOf(likeCount.toInt(), existing?.likeCount ?: 0),
            isLiked = isLiked || (existing?.isLiked == true),
            description = description ?: existing?.description ?: "",
            createdAt = if (trackCreatedAtMs > 0L) trackCreatedAtMs else (existing?.createdAt ?: System.currentTimeMillis()),
            albumTitle = albumTitle ?: existing?.albumTitle,
        )
    }

    companion object {
        fun fromTrackEntity(userId: String, track: TrackEntity): CloudSavedTrack = CloudSavedTrack(
            userId = userId,
            trackId = track.id.take(140),
            title = track.title.trim().ifBlank { "Track" }.take(120),
            artist = track.artist.trim().ifBlank { "Artist" }.take(120),
            genre = track.genre.trim().take(40),
            durationMs = track.durationMs.coerceAtLeast(0L),
            sourceUri = sanitizeCloudSourceUri(track),
            coverArtPath = sanitizeCloudCoverArt(track.coverArtPath),
            accentColorHex = track.accentColorHex,
            secondaryColorHex = track.secondaryColorHex,
            isUserUpload = track.isUserUpload,
            isLiked = track.isLiked,
            playCount = track.playCount.toLong().coerceAtLeast(0L),
            likeCount = track.likeCount.toLong().coerceAtLeast(0L),
            description = compactCloudTrackDescription(track.description),
            albumTitle = track.albumTitle?.trim()?.takeIf { it.isNotEmpty() }?.take(100),
            trackCreatedAtMs = track.createdAt.coerceAtLeast(0L),
        )
    }
}

@IgnoreExtraProperties
data class CloudUserPlaylist(
    @DocumentId val docId: String = "",
    val userId: String = "",
    val playlistId: String = "",
    val name: String = "",
    val description: String? = null,
    val coverArtPath: String? = null,
    @get:PropertyName("isPinned")
    @set:PropertyName("isPinned")
    var isPinned: Boolean = false,
    val pinnedAtMs: Long = 0L,
    val sortMode: String = "CUSTOM",
    val playlistCreatedAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toCreateMap(uid: String): Map<String, Any> = buildMap {
        put("userId", uid)
        put("playlistId", playlistId.trim().ifBlank { "pl_${System.currentTimeMillis()}" }.take(120))
        put("name", name.trim().ifBlank { "Playlist" }.take(100))
        description?.trim()?.takeIf { it.isNotEmpty() }?.let { put("description", it.take(160)) }
        compactCloudUrl(coverArtPath, 320)?.let { put("coverArtPath", it) }
        put("isPinned", isPinned)
        put("pinnedAtMs", pinnedAtMs.coerceAtLeast(0L))
        put("sortMode", sortMode.trim().ifBlank { "CUSTOM" }.take(24))
        put("playlistCreatedAtMs", playlistCreatedAtMs.coerceAtLeast(0L))
        put("createdAt", FieldValue.serverTimestamp())
        put("updatedAt", FieldValue.serverTimestamp())
    }

    fun toUpdateMap(): Map<String, Any> = buildMap {
        put("name", name.trim().ifBlank { "Playlist" }.take(100))
        description?.trim()?.takeIf { it.isNotEmpty() }?.let { put("description", it.take(160)) }
        compactCloudUrl(coverArtPath, 320)?.let { put("coverArtPath", it) }
        put("isPinned", isPinned)
        put("pinnedAtMs", pinnedAtMs.coerceAtLeast(0L))
        put("sortMode", sortMode.trim().ifBlank { "CUSTOM" }.take(24))
        put("playlistCreatedAtMs", playlistCreatedAtMs.coerceAtLeast(0L))
        put("updatedAt", FieldValue.serverTimestamp())
    }

    fun toLocalPlaylistEntity(existing: PlaylistEntity?): PlaylistEntity {
        val localCover = existing?.coverArtPath?.takeIf { raw ->
            val trimmed = raw.trim()
            when {
                trimmed.isEmpty() -> false
                trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) -> false
                trimmed.startsWith("content://", ignoreCase = true) -> true
                trimmed.startsWith("file://", ignoreCase = true) -> {
                    val p = runCatching { Uri.parse(trimmed).path }.getOrNull()
                    !p.isNullOrBlank() && java.io.File(p).let { it.exists() && it.length() > 0L }
                }
                else -> java.io.File(trimmed).let { it.exists() && it.length() > 0L }
            }
        }
        val remoteCover = coverArtPath?.trim()?.takeIf { it.isNotEmpty() }
        val existingHttpCover = existing?.coverArtPath?.trim()?.takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        }
        return PlaylistEntity(
            id = playlistId,
            name = name.ifBlank { existing?.name ?: "Playlist" },
            description = description ?: existing?.description ?: "",
            createdAt = if (playlistCreatedAtMs > 0L) playlistCreatedAtMs else (existing?.createdAt ?: System.currentTimeMillis()),
            coverArtPath = localCover ?: remoteCover ?: existingHttpCover,
            isPinned = isPinned || (existing?.isPinned == true),
            pinnedAtMs = maxOf(pinnedAtMs, existing?.pinnedAtMs ?: 0L),
            sortMode = sortMode.ifBlank { existing?.sortMode ?: "CUSTOM" },
        )
    }

    companion object {
        fun fromPlaylistEntity(userId: String, playlist: PlaylistEntity): CloudUserPlaylist = CloudUserPlaylist(
            userId = userId,
            playlistId = playlist.id.take(120),
            name = playlist.name.trim().ifBlank { "Playlist" }.take(100),
            description = playlist.description.trim().takeIf { it.isNotEmpty() }?.take(160),
            coverArtPath = sanitizeCloudCoverArt(playlist.coverArtPath),
            isPinned = playlist.isPinned,
            pinnedAtMs = playlist.pinnedAtMs,
            sortMode = playlist.sortMode,
            playlistCreatedAtMs = playlist.createdAt.coerceAtLeast(0L),
        )
    }
}

@IgnoreExtraProperties
data class CloudPlaylistItem(
    @DocumentId val docId: String = "",
    val userId: String = "",
    val playlistId: String = "",
    val trackId: String = "",
    val position: Int = 0,
    val addedAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toCreateMap(uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "playlistId" to playlistId.trim().take(120),
        "trackId" to trackId.trim().take(140),
        "position" to position.coerceAtLeast(0),
        "addedAtMs" to addedAtMs.coerceAtLeast(0L),
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
    )

    fun toUpdateMap(): Map<String, Any> = mapOf(
        "position" to position.coerceAtLeast(0),
        "addedAtMs" to addedAtMs.coerceAtLeast(0L),
        "updatedAt" to FieldValue.serverTimestamp(),
    )
}

@IgnoreExtraProperties
data class CloudUserMetrics(
    @DocumentId val docId: String = "",
    val userId: String = "",
    val storageBytes: Long = 0L,
    val tracksCount: Int = 0,
    val playlistsCount: Int = 0,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toCreateMap(uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "storageBytes" to storageBytes.coerceAtLeast(0L),
        "tracksCount" to tracksCount.coerceAtLeast(0),
        "playlistsCount" to playlistsCount.coerceAtLeast(0),
        "updatedAt" to FieldValue.serverTimestamp(),
    )

    fun toUpdateMap(): Map<String, Any> = mapOf(
        "storageBytes" to storageBytes.coerceAtLeast(0L),
        "tracksCount" to tracksCount.coerceAtLeast(0),
        "playlistsCount" to playlistsCount.coerceAtLeast(0),
        "updatedAt" to FieldValue.serverTimestamp(),
    )
}

@IgnoreExtraProperties
data class CloudBanRecord(
    @DocumentId val docId: String = "",
    val userId: String = "",
    val reason: String? = null,
    val bannedByUid: String = "",
    val bannedAtMs: Long = 0L,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toWriteMap(targetUid: String, actorUid: String): Map<String, Any> = buildMap {
        put("userId", safeFirestoreDocId(targetUid))
        reason?.trim()?.takeIf { it.isNotEmpty() }?.let { put("reason", it.take(300)) }
        put("bannedByUid", actorUid)
        put("bannedAtMs", bannedAtMs.coerceAtLeast(0L))
        put("updatedAt", FieldValue.serverTimestamp())
    }
}

data class DeveloperUserPlaylistDetails(
    val playlist: CloudUserPlaylist,
    val tracks: List<CloudSavedTrack> = emptyList(),
)

data class DeveloperUserOverview(
    val userId: String,
    val accountUid: String? = null,
    val displayName: String = "SoundLap User",
    val username: String? = null,
    val email: String? = null,
    val photoUrl: String? = null,
    val bio: String? = null,
    val isOnline: Boolean = false,
    val lastActiveAtMs: Long = 0L,
    val currentTrackId: String? = null,
    val currentTrackTitle: String? = null,
    val currentTrackArtist: String? = null,
    val currentTrackCoverUrl: String? = null,
    val currentTrackIsPlaying: Boolean = false,
    val currentTrackUpdatedAtMs: Long = 0L,
    val storageBytes: Long = 0L,
    val tracksCount: Int = 0,
    val playlistsCount: Int = 0,
    val listeningEvents: List<ListeningPlayEvent> = emptyList(),
    val searchHistory: List<String> = emptyList(),
    val settings: CloudUserSettings? = null,
    val profileUpdatedAtMs: Long = 0L,
    val appVersion: String? = null,
    val isBanned: Boolean = false,
    val banReason: String? = null,
    val bannedAtMs: Long = 0L,
    val isModerator: Boolean = false,
    val forcedUpdateRecord: CloudUserForcedUpdate? = null,
) {
    val hasForcedUpdate: Boolean
        get() = forcedUpdateRecord != null
}

data class DeveloperUserFullDetails(
    val overview: DeveloperUserOverview,
    val tracks: List<CloudSavedTrack> = emptyList(),
    val playlists: List<DeveloperUserPlaylistDetails> = emptyList(),
    val friends: List<CloudFriend> = emptyList(),
    val subscriptions: List<CloudArtistSubscription> = emptyList(),
)

data class CloudStorageUserSlice(
    val userId: String,
    val displayName: String,
    val accountUid: String? = null,
    val storageBytes: Long = 0L,
    val tracksCount: Int = 0,
    val playlistsCount: Int = 0,
)

data class LocalDeviceCacheStats(
    val audioPrefetchBytes: Long = 0L,
    val audioPrefetchTracksCount: Int = 0,
    val audioPrefetchMaxBytes: Long = 180L * 1024L * 1024L,
    val imageCacheBytes: Long = 0L,
    val roomDatabaseBytes: Long = 0L,
    val offlineAudioBytes: Long = 0L,
    val offlineTracksCount: Int = 0,
) {
    val totalLocalBytes: Long
        get() = (audioPrefetchBytes + imageCacheBytes + roomDatabaseBytes + offlineAudioBytes).coerceAtLeast(0L)
}

data class CloudStorageStats(
    val usedBytes: Long = 0L,
    val quotaBytes: Long = DEFAULT_CLOUD_QUOTA_BYTES,
    val activeUsersCount: Int = 0,
    val totalTracks: Int = 0,
    val totalPlaylists: Int = 0,
    val totalBugReports: Int = 0,
    val totalAvatarRequests: Int = 0,
    val accountsBytes: Long = 0L,
    val reportsBytes: Long = 0L,
    val avatarRequestsBytes: Long = 0L,
    val topUsers: List<CloudStorageUserSlice> = emptyList(),
    val isCloudLive: Boolean = false,
) {
    val usageFraction: Float
        get() = if (quotaBytes <= 0L) 0f else (usedBytes.toDouble() / quotaBytes.toDouble()).toFloat().coerceIn(0f, 1f)

    val freeBytes: Long
        get() = (quotaBytes - usedBytes).coerceAtLeast(0L)
}

fun formatCloudStorageHeadline(
    usedBytes: Long,
    quotaBytes: Long = DEFAULT_CLOUD_QUOTA_BYTES,
    gbUnit: String = "ГБ",
): String {
    val safeUsed = usedBytes.coerceAtLeast(0L)
    val safeQuota = quotaBytes.coerceAtLeast(1L)
    val gib = 1_073_741_824.0
    val usedGb = safeUsed.toDouble() / gib
    val quotaGb = safeQuota.toDouble() / gib
    val pct = (safeUsed.toDouble() * 100.0) / safeQuota.toDouble()

    val usedStr = when {
        safeUsed == 0L -> "0.0"
        usedGb < 0.0001 -> "<0.0001"
        usedGb < 0.005 -> String.format(java.util.Locale.US, "%.4f", usedGb).trimEnd('0').trimEnd('.')
        usedGb < 0.05 -> String.format(java.util.Locale.US, "%.3f", usedGb).trimEnd('0').trimEnd('.')
        usedGb < 1.0 -> String.format(java.util.Locale.US, "%.2f", usedGb).trimEnd('0').trimEnd('.')
        else -> String.format(java.util.Locale.US, "%.1f", usedGb)
    }
    val quotaStr = if (quotaGb % 1.0 == 0.0) {
        quotaGb.toLong().toString()
    } else {
        String.format(java.util.Locale.US, "%.1f", quotaGb)
    }
    val pctStr = when {
        safeUsed == 0L -> "0.0"
        pct < 0.01 -> "<0.01"
        pct < 0.1 -> String.format(java.util.Locale.US, "%.2f", pct)
        else -> String.format(java.util.Locale.US, "%.1f", pct)
    }
    return "$usedStr$gbUnit/$quotaStr$gbUnit | $pctStr%"
}

fun formatCloudExactSize(
    bytes: Long,
    gbUnit: String = "ГБ",
    mbUnit: String = "МБ",
    kbUnit: String = "КБ",
    bUnit: String = "Б",
): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe < 1024L -> "$safe $bUnit"
        safe < 1_048_576L -> String.format(java.util.Locale.US, "%.1f %s", safe / 1024.0, kbUnit)
        safe < 1_073_741_824L -> String.format(java.util.Locale.US, "%.2f %s", safe / 1_048_576.0, mbUnit)
        else -> String.format(java.util.Locale.US, "%.2f %s", safe / 1_073_741_824.0, gbUnit)
    }
}

private fun estimateFieldValueBytes(value: Any?): Long = when (value) {
    null -> 1L
    is Boolean -> 1L
    is Number -> 8L
    is Timestamp -> 8L
    is String -> value.toByteArray(Charsets.UTF_8).size.toLong() + 1L
    is Map<*, *> -> @Suppress("UNCHECKED_CAST") estimateMapPayloadBytes(value as Map<String, Any?>)
    is Iterable<*> -> value.sumOf { estimateFieldValueBytes(it) }
    else -> 16L
}

internal fun estimateFirestoreDocBytes(path: String, data: Map<String, Any?>?): Long {
    val pathBytes = path.toByteArray(Charsets.UTF_8).size.toLong() + 32L
    var fieldsBytes = 0L
    if (data != null) {
        for ((key, value) in data) {
            fieldsBytes += key.toByteArray(Charsets.UTF_8).size.toLong() + 1L
            fieldsBytes += estimateFieldValueBytes(value)
        }
    }
    return pathBytes + fieldsBytes
}

internal fun estimateMapPayloadBytes(map: Map<String, Any?>): Long {
    var total = FIRESTORE_DOC_OVERHEAD_BYTES
    for ((key, value) in map) {
        total += key.toByteArray(Charsets.UTF_8).size + 8L
        total += estimateFieldValueBytes(value)
    }
    return total
}

internal fun estimateUserCloudStorageBytes(
    profile: CloudUserProfile?,
    tracks: List<CloudSavedTrack>,
    playlists: List<CloudUserPlaylist>,
    playlistItemsCount: Int,
    friendsCount: Int = 0,
    subscriptionsCount: Int = 0,
): Long {
    var total = 0L
    if (profile != null) {
        total += estimateMapPayloadBytes(
            buildMap {
                put("userId", profile.userId)
                put("displayName", profile.displayName)
                put("username", profile.username)
                put("email", profile.email)
                put("photoUrl", profile.photoUrl)
                put("bio", profile.bio)
                put("avatarBlocked", profile.avatarBlocked)
                put("accountUid", profile.accountUid)
                put("appVersion", profile.appVersion)
                put("searchHistory", profile.searchHistory)
                put("listeningStatsJson", profile.listeningStatsJson)
                put("settings", profile.settings)
                put("isOnline", profile.isOnline)
                put("lastActiveAtMs", profile.lastActiveAtMs)
                put("currentTrackId", profile.currentTrackId)
                put("currentTrackTitle", profile.currentTrackTitle)
                put("currentTrackArtist", profile.currentTrackArtist)
                put("currentTrackCoverUrl", profile.currentTrackCoverUrl)
                put("currentTrackIsPlaying", profile.currentTrackIsPlaying)
                put("currentTrackUpdatedAtMs", profile.currentTrackUpdatedAtMs)
            },
        )
    } else {
        total += 220L
    }
    tracks.forEach { t ->
        total += estimateMapPayloadBytes(
            mapOf(
                "userId" to t.userId,
                "trackId" to t.trackId,
                "title" to t.title,
                "artist" to t.artist,
                "genre" to t.genre,
                "durationMs" to t.durationMs,
                "sourceUri" to t.sourceUri,
                "coverArtPath" to t.coverArtPath,
                "accentColorHex" to t.accentColorHex,
                "secondaryColorHex" to t.secondaryColorHex,
                "isUserUpload" to t.isUserUpload,
                "isLiked" to t.isLiked,
                "playCount" to t.playCount,
                "likeCount" to t.likeCount,
                "description" to t.description,
                "albumTitle" to t.albumTitle,
                "trackCreatedAtMs" to t.trackCreatedAtMs,
            ),
        )
    }
    playlists.forEach { pl ->
        total += estimateMapPayloadBytes(
            mapOf(
                "userId" to pl.userId,
                "playlistId" to pl.playlistId,
                "name" to pl.name,
                "description" to pl.description,
                "coverArtPath" to pl.coverArtPath,
                "isPinned" to pl.isPinned,
                "pinnedAtMs" to pl.pinnedAtMs,
                "sortMode" to pl.sortMode,
                "playlistCreatedAtMs" to pl.playlistCreatedAtMs,
            ),
        )
    }
    total += playlistItemsCount.toLong().coerceAtLeast(0L) * 260L
    total += friendsCount.toLong().coerceAtLeast(0L) * 340L
    total += subscriptionsCount.toLong().coerceAtLeast(0L) * 320L
    return total
}

internal fun estimateBugReportBytes(report: CloudBugReport): Long =
    estimateMapPayloadBytes(
        mapOf(
            "reportId" to report.reportId,
            "userId" to report.userId,
            "reporterName" to report.reporterName,
            "reporterAvatarUrl" to report.reporterAvatarUrl,
            "message" to report.message,
            "appVersion" to report.appVersion,
            "createdAtMs" to report.createdAtMs,
        ),
    )
