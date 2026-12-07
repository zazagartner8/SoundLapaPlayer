package com.example.data.remote

import android.content.Context
import com.example.R
import com.example.data.local.PlaylistEntity
import com.example.data.local.PlaylistTrackCrossRef
import com.example.data.local.SoundLapaDao
import com.example.data.local.TrackEntity
import com.example.ui.auth.isVerifiedDeveloperAccount
import com.example.ui.auth.isVerifiedModeratorUid
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

data class CloudSyncSummary(
    val restoredTracks: Int,
    val restoredPlaylists: Int,
    val uploadedTracks: Int,
    val uploadedPlaylists: Int,
    val totalCloudTracks: Int,
    val totalCloudPlaylists: Int,
)

class CloudLibraryRepository private constructor(
    dbProvider: () -> FirebaseFirestore,
    private val auth: FirebaseAuth,
) {
    private val db: FirebaseFirestore by lazy(dbProvider)

    constructor(
        db: FirebaseFirestore,
        auth: FirebaseAuth = Firebase.auth,
    ) : this(dbProvider = { db }, auth = auth)

    constructor(context: Context) : this(
        dbProvider = {
            val appCtx = context.applicationContext
            FirebaseFirestore.getInstance(
                appCtx.getString(R.string.firestore_database_id),
            )
        },
        auth = Firebase.auth,
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    private fun userDocRef(uid: String) = db.collection("users").document(uid)

    private fun friendsCollection(uid: String) = userDocRef(uid).collection("friends")

    private fun artistSubscriptionsCollection(uid: String) = userDocRef(uid).collection("artist_subscriptions")

    private fun publicProfilesCollection() = db.collection("public_profiles")

    private fun usernamesCollection() = db.collection("usernames")

    private fun tracksCollection(uid: String) = userDocRef(uid).collection("tracks")

    private fun playlistsCollection(uid: String) = userDocRef(uid).collection("playlists")

    private fun playlistItemsCollection(uid: String, playlistId: String) =
        playlistsCollection(uid).document(safeFirestoreDocId(playlistId)).collection("items")

    private fun avatarRequestsCollection() = db.collection("avatar_requests")

    private fun appConfigCollection() = db.collection("app_config")

    private fun updatePolicyDocRef() = appConfigCollection().document("update_policy")

    private fun forcedUpdatesCollection() = db.collection("forced_updates")

    fun isCurrentUserVerifiedDeveloper(): Boolean {
        val user = auth.currentUser ?: return false
        return isVerifiedDeveloperAccount(
            firebaseUid = user.uid,
            email = user.email.takeIf { user.isEmailVerified },
        )
    }

    fun isCurrentUserVerifiedModerator(): Boolean {
        val user = auth.currentUser ?: return false
        return isVerifiedModeratorUid(user.uid)
    }

    fun isCurrentUserAvatarReviewer(): Boolean =
        isCurrentUserVerifiedDeveloper() || isCurrentUserVerifiedModerator()

    suspend fun upsertUserProfile(
        displayName: String?,
        email: String?,
        photoUrl: String?,
        localSettings: com.example.data.local.SoundLapaSettings? = null,
    ): Result<CloudUserProfile?> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docRef = userDocRef(uid)
        val fallbackName = displayName?.trim()?.ifBlank { null }
            ?: email?.substringBefore('@')?.takeIf { it.isNotBlank() }
            ?: "SoundLap User"
        try {
            val snapshot = docRef.get().await()
            if (snapshot.exists()) {
                val existing = snapshot.toObject(
                    CloudUserProfile::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                )
                val isBlocked = existing?.avatarBlocked == true || localSettings?.avatarModerationBlocked == true
                // Preserve user's custom displayName, username, bio, and custom photoUrl unless avatar is blocked!
                val resolvedName = existing?.displayName?.takeIf { it.isNotBlank() } ?: fallbackName
                val resolvedUsername = existing?.username?.takeIf { isValidUsernameHandle(it) }
                    ?: localSettings?.customUsername?.let(::normalizeUsernameHandle)?.takeIf(::isValidUsernameHandle)
                val resolvedEmail = existing?.email?.takeIf { it.isNotBlank() } ?: email
                val resolvedPhoto = if (isBlocked) null else (existing?.photoUrl?.takeIf { it.isNotBlank() } ?: photoUrl)
                val resolvedBio = existing?.bio

                val cloudSettings = existing?.parsedSettings()
                val mergedSettingsMap = when {
                    localSettings == null -> existing?.settings
                    cloudSettings == null -> CloudUserSettings.fromSoundLapaSettings(localSettings).toMap()
                    localSettings.settingsUpdatedAtMs > cloudSettings.updatedAtMs ->
                        CloudUserSettings.fromSoundLapaSettings(localSettings).toMap()
                    else -> cloudSettings.toMap()
                }
                val resolvedAccountUid = existing?.accountUid?.takeIf { it.length in 3..32 }
                    ?: com.example.data.local.SoundLapUidFormatter.format(uid)
                val mergedSearchHistory = localSettings?.let { ls ->
                    val combined = ls.searchHistory + existing?.searchHistory.orEmpty()
                    val seen = HashSet<String>()
                    combined.map { it.trim() }.filter { it.length >= 2 && seen.add(it.lowercase()) }.take(25)
                } ?: existing?.searchHistory
                val mergedEvents = localSettings?.let { ls ->
                    com.example.data.local.ListeningStatsAggregator.mergeEvents(
                        local = ls.listeningEvents,
                        remote = existing?.parsedListeningEvents().orEmpty(),
                    )
                }
                val encodedStatsJson = mergedEvents?.let { CloudUserProfile.encodeListeningEventsForCloud(it) }
                    ?: existing?.listeningStatsJson

                val merged = CloudUserProfile(
                    docId = snapshot.id,
                    userId = uid,
                    displayName = resolvedName,
                    username = resolvedUsername,
                    email = resolvedEmail,
                    photoUrl = resolvedPhoto,
                    bio = resolvedBio,
                    avatarBlocked = isBlocked,
                    accountUid = resolvedAccountUid,
                    searchHistory = mergedSearchHistory,
                    listeningStatsJson = encodedStatsJson,
                    settings = mergedSettingsMap,
                )
                val needsCloudWrite = existing?.displayName.isNullOrBlank() ||
                    existing?.accountUid.isNullOrBlank() ||
                    (existing?.username.isNullOrBlank() && !resolvedUsername.isNullOrBlank()) ||
                    (existing?.email.isNullOrBlank() && !resolvedEmail.isNullOrBlank()) ||
                    (!isBlocked && existing?.photoUrl.isNullOrBlank() && !resolvedPhoto.isNullOrBlank()) ||
                    (isBlocked && (existing?.avatarBlocked != true || !existing?.photoUrl.isNullOrBlank())) ||
                    (localSettings != null && (cloudSettings == null || localSettings.settingsUpdatedAtMs > cloudSettings.updatedAtMs)) ||
                    (mergedSearchHistory != null && mergedSearchHistory != existing?.searchHistory) ||
                    (encodedStatsJson != null && encodedStatsJson != existing?.listeningStatsJson)
                if (needsCloudWrite) {
                    val updateMap = merged.toUpdateMap(includeBio = false, includeSettings = mergedSettingsMap != null)
                        .toMutableMap()
                    updateMap["accountUid"] = resolvedAccountUid
                    mergedSearchHistory?.let { updateMap["searchHistory"] = it }
                    encodedStatsJson?.let { updateMap["listeningStatsJson"] = it }
                    if (isBlocked) {
                        updateMap["avatarBlocked"] = true
                        updateMap["photoUrl"] = com.google.firebase.firestore.FieldValue.delete()
                    }
                    docRef.update(updateMap).await()
                }
                runCatching {
                    syncPublicProfileInternal(
                        uid = uid,
                        displayName = resolvedName,
                        username = resolvedUsername,
                        photoUrl = resolvedPhoto,
                        bio = resolvedBio,
                    )
                }
                Result.success(merged)
            } else {
                val isBlocked = localSettings?.avatarModerationBlocked == true
                val settingsMap = localSettings?.let { CloudUserSettings.fromSoundLapaSettings(it).toMap() }
                val initialUsername = localSettings?.customUsername
                    ?.let(::normalizeUsernameHandle)
                    ?.takeIf(::isValidUsernameHandle)
                val profile = CloudUserProfile(
                    docId = uid,
                    userId = uid,
                    displayName = fallbackName,
                    username = initialUsername,
                    email = email,
                    photoUrl = if (isBlocked) null else photoUrl,
                    bio = null,
                    avatarBlocked = isBlocked,
                    accountUid = com.example.data.local.SoundLapUidFormatter.format(uid),
                    searchHistory = localSettings?.searchHistory?.take(25),
                    listeningStatsJson = localSettings?.listeningEvents
                        ?.let { CloudUserProfile.encodeListeningEventsForCloud(it) },
                    settings = settingsMap,
                )
                docRef.set(profile.toCreateMap(uid)).await()
                runCatching {
                    syncPublicProfileInternal(
                        uid = uid,
                        displayName = fallbackName,
                        username = initialUsername,
                        photoUrl = if (isBlocked) null else photoUrl,
                        bio = null,
                    )
                }
                Result.success(profile)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val op = OperationType.WRITE
            handleFirestoreError(e, op, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun revokeBlockedAvatar(
        email: String? = null,
        displayName: String? = null,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docRef = userDocRef(uid)
        try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(
                    mapOf(
                        "avatarBlocked" to true,
                        "photoUrl" to com.google.firebase.firestore.FieldValue.delete(),
                        "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                    ),
                ).await()
            } else {
                val fallbackName = displayName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: auth.currentUser?.displayName?.takeIf { it.isNotBlank() }
                    ?: "SoundLap User"
                val profile = CloudUserProfile(
                    docId = uid,
                    userId = uid,
                    displayName = fallbackName,
                    email = email ?: auth.currentUser?.email,
                    photoUrl = null,
                    avatarBlocked = true,
                )
                docRef.set(profile.toCreateMap(uid)).await()
            }
            runCatching {
                val pubSnap = publicProfilesCollection().document(uid).get().await()
                if (pubSnap.exists()) {
                    publicProfilesCollection().document(uid).update(
                        mapOf(
                            "photoUrl" to com.google.firebase.firestore.FieldValue.delete(),
                            "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                        ),
                    ).await()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun updateUserCustomProfile(
        displayName: String,
        bio: String?,
        photoUrl: String?,
        email: String? = null,
        clearAvatar: Boolean = false,
        username: String? = null,
    ): Result<CloudUserProfile> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docRef = userDocRef(uid)
        val cleanName = displayName.trim().ifBlank { "SoundLap User" }.take(64)
        val cleanBio = bio?.trim()?.take(180)
        val cleanPhoto = photoUrl?.trim()?.takeIf { it.isNotEmpty() }?.take(24_000)
        val cleanHandle = username?.let(::normalizeUsernameHandle)?.takeIf(::isValidUsernameHandle)
        try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                val isBlocked = snap.getBoolean("avatarBlocked") == true
                val existingUsername = snap.getString("username")?.takeIf(::isValidUsernameHandle)
                val resolvedHandle = cleanHandle ?: existingUsername
                val updateMap = buildMap<String, Any> {
                    put("displayName", cleanName)
                    put("bio", cleanBio ?: "")
                    if (cleanHandle != null) {
                        put("username", cleanHandle)
                    }
                    when {
                        isBlocked -> {
                            put("avatarBlocked", true)
                            put("photoUrl", com.google.firebase.firestore.FieldValue.delete())
                        }
                        clearAvatar -> {
                            put("photoUrl", com.google.firebase.firestore.FieldValue.delete())
                        }
                        cleanPhoto != null -> {
                            put("photoUrl", cleanPhoto)
                        }
                    }
                    put("updatedAt", com.google.firebase.firestore.FieldValue.serverTimestamp())
                }
                docRef.update(updateMap).await()
                val effectivePhoto = if (isBlocked || clearAvatar) null else (cleanPhoto ?: snap.getString("photoUrl"))
                runCatching {
                    syncPublicProfileInternal(
                        uid = uid,
                        displayName = cleanName,
                        username = resolvedHandle,
                        photoUrl = effectivePhoto,
                        bio = cleanBio,
                    )
                }
                Result.success(
                    CloudUserProfile(
                        docId = uid,
                        userId = uid,
                        displayName = cleanName,
                        username = resolvedHandle,
                        email = email,
                        photoUrl = effectivePhoto,
                        bio = cleanBio,
                        avatarBlocked = isBlocked,
                    ),
                )
            } else {
                val effectivePhoto = if (clearAvatar) null else cleanPhoto
                val profile = CloudUserProfile(
                    userId = uid,
                    displayName = cleanName,
                    username = cleanHandle,
                    email = email,
                    photoUrl = effectivePhoto,
                    bio = cleanBio,
                )
                docRef.set(profile.toCreateMap(uid)).await()
                runCatching {
                    syncPublicProfileInternal(
                        uid = uid,
                        displayName = cleanName,
                        username = cleanHandle,
                        photoUrl = effectivePhoto,
                        bio = cleanBio,
                    )
                }
                Result.success(profile.copy(docId = uid))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun syncUserSettings(settings: com.example.data.local.SoundLapaSettings): Result<Unit> =
        withContext(Dispatchers.IO) {
            val uid = try {
                requireUserId()
            } catch (e: Exception) {
                return@withContext Result.failure(e)
            }
            val docRef = userDocRef(uid)
            val settingsMap = CloudUserSettings.fromSoundLapaSettings(settings).toMap()
            try {
                val snap = docRef.get().await()
                if (snap.exists()) {
                    docRef.update(
                        mapOf(
                            "settings" to settingsMap,
                            "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                        ),
                    ).await()
                } else {
                    val isBlocked = settings.avatarModerationBlocked
                    val profile = CloudUserProfile(
                        userId = uid,
                        displayName = settings.customDisplayName ?: auth.currentUser?.displayName ?: "SoundLap User",
                        username = settings.customUsername?.let(::normalizeUsernameHandle)?.takeIf(::isValidUsernameHandle),
                        email = auth.currentUser?.email,
                        photoUrl = if (isBlocked) null else (settings.customAvatarData ?: auth.currentUser?.photoUrl?.toString()),
                        bio = settings.customBio,
                        avatarBlocked = isBlocked,
                        settings = settingsMap,
                    )
                    docRef.set(profile.toCreateMap(uid)).await()
                }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.WRITE, docRef.path)
                Result.failure(e)
            }
        }

    suspend fun syncSearchHistoryAndListeningStats(
        searchHistory: List<String>,
        listeningEvents: List<com.example.data.local.ListeningPlayEvent>,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docRef = userDocRef(uid)
        val cleanHistory = searchHistory.map { it.trim() }.filter { it.length >= 2 }.take(25)
        val encodedStats = CloudUserProfile.encodeListeningEventsForCloud(listeningEvents)
        try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                val updateMap = buildMap<String, Any> {
                    put("accountUid", com.example.data.local.SoundLapUidFormatter.format(uid))
                    put("searchHistory", cleanHistory)
                    encodedStats?.let { put("listeningStatsJson", it) }
                    put("updatedAt", com.google.firebase.firestore.FieldValue.serverTimestamp())
                }
                docRef.update(updateMap).await()
            } else {
                val profile = CloudUserProfile(
                    docId = uid,
                    userId = uid,
                    displayName = auth.currentUser?.displayName ?: "SoundLap User",
                    email = auth.currentUser?.email,
                    accountUid = com.example.data.local.SoundLapUidFormatter.format(uid),
                    searchHistory = cleanHistory,
                    listeningStatsJson = encodedStats,
                )
                docRef.set(profile.toCreateMap(uid)).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun submitBugReport(report: CloudBugReport): Result<String> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docId = safeFirestoreDocId(report.reportId.ifBlank { "rep_${System.currentTimeMillis()}" })
        val docRef = db.collection("bug_reports").document(docId)
        try {
            docRef.set(report.copy(reportId = docId, userId = uid).toCreateMap(uid)).await()
            Result.success(docId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun fetchDeveloperBugReports(): Result<List<CloudBugReport>> =
        withContext(Dispatchers.IO) {
            try {
                requireUserId()
            } catch (e: Exception) {
                return@withContext Result.failure(e)
            }
            if (!isCurrentUserVerifiedDeveloper()) {
                return@withContext Result.failure(IllegalAccessException("Verified developer account required"))
            }
            val path = "bug_reports"
            try {
                val snapshot = db.collection(path)
                    .get()
                    .await()
                val reports = snapshot.toObjects(
                    CloudBugReport::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                ).sortedByDescending { it.createdAtMs }
                Result.success(reports)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, path)
                Result.failure(e)
            }
        }

    suspend fun updateDeveloperBugReportStatus(
        docIdOrReportId: String,
        status: BugReportStatus,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        if (!isCurrentUserVerifiedDeveloper()) {
            return@withContext Result.failure(IllegalAccessException("Verified developer account required"))
        }
        val cleanId = docIdOrReportId.trim()
        if (cleanId.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Empty report ID"))
        }
        val docRef = db.collection("bug_reports").document(cleanId)
        try {
            docRef.update(
                mapOf(
                    "status" to status.wireValue,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docRef.path)
            Result.failure(e)
        }
    }

    fun observeDeveloperBugReports(): Flow<List<CloudBugReport>> = flow {
        val uid = requireUserId()
        if (!isCurrentUserVerifiedDeveloper()) {
            emit(emptyList())
            return@flow
        }
        emitAll(
            db.collection("bug_reports")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        CloudBugReport::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    ).sortedByDescending { it.createdAtMs }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, "bug_reports")
                    }
                    emit(emptyList())
                },
        )
    }

    suspend fun deleteDeveloperBugReport(
        docIdOrReportId: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        if (!isCurrentUserVerifiedDeveloper()) {
            return@withContext Result.failure(IllegalAccessException("Verified developer account required"))
        }
        val cleanId = docIdOrReportId.trim()
        if (cleanId.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Empty report ID"))
        }
        val docRef = db.collection("bug_reports").document(cleanId)
        try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    fun observeAppUpdatePolicy(): Flow<CloudAppUpdatePolicy?> = flow {
        val docRef = updatePolicyDocRef()
        emitAll(
            docRef.snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            CloudAppUpdatePolicy::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        )
                    } else {
                        null
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser != null) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, docRef.path)
                    }
                    emit(null)
                },
        )
    }

    suspend fun fetchAppUpdatePolicy(): Result<CloudAppUpdatePolicy?> = withContext(Dispatchers.IO) {
        try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docRef = updatePolicyDocRef()
        try {
            val snapshot = docRef.get().await()
            val policy = if (snapshot.exists()) {
                snapshot.toObject(
                    CloudAppUpdatePolicy::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                )
            } else {
                null
            }
            Result.success(policy)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun saveAppUpdatePolicy(
        enabled: Boolean,
        minVersionCode: Int,
        latestVersionName: String? = null,
        message: String? = null,
        updateUrl: String? = null,
    ): Result<CloudAppUpdatePolicy> = withContext(Dispatchers.IO) {
        val actorUid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        if (!isCurrentUserVerifiedDeveloper()) {
            return@withContext Result.failure(IllegalAccessException("Verified developer account required"))
        }
        if (minVersionCode !in 1..1_000_000) {
            return@withContext Result.failure(IllegalArgumentException("Invalid minimum version code"))
        }
        val cleanVersionName = latestVersionName?.trim()?.takeIf { it.isNotEmpty() }?.take(32)
        val cleanMessage = message?.trim()?.takeIf { it.isNotEmpty() }?.take(500)
        val cleanUrl = updateUrl?.trim()?.takeIf { it.isNotEmpty() }?.take(500)
        if (cleanUrl != null && (cleanUrl.length < 10 || !cleanUrl.startsWith("https://"))) {
            return@withContext Result.failure(IllegalArgumentException("Update URL must start with https://"))
        }
        val policy = CloudAppUpdatePolicy(
            docId = "update_policy",
            enabled = enabled,
            minVersionCode = minVersionCode,
            latestVersionName = cleanVersionName,
            message = cleanMessage,
            updateUrl = cleanUrl,
            updatedByUid = actorUid,
        )
        val docRef = updatePolicyDocRef()
        try {
            docRef.set(policy.toWriteMap(actorUid)).await()
            Result.success(policy)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    fun observeOwnForcedUpdate(uid: String): Flow<CloudUserForcedUpdate?> = flow {
        val safeUid = safeFirestoreDocId(uid)
        if (safeUid.isBlank()) {
            emit(null)
            return@flow
        }
        val docRef = forcedUpdatesCollection().document(safeUid)
        emitAll(
            docRef.snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            CloudUserForcedUpdate::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        )
                    } else {
                        null
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, docRef.path)
                    }
                    emit(null)
                },
        )
    }

    suspend fun forceUpdateUser(
        targetUid: String,
        minVersionCode: Int,
        requireImmediate: Boolean,
        latestVersionName: String? = null,
        message: String? = null,
        updateUrl: String? = null,
    ): Result<CloudUserForcedUpdate> = withContext(Dispatchers.IO) {
        val actorUid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        if (!isCurrentUserVerifiedDeveloper()) {
            return@withContext Result.failure(IllegalAccessException("Verified developer account required"))
        }
        val safeTargetUid = safeFirestoreDocId(targetUid)
        if (safeTargetUid.isBlank() || safeTargetUid == actorUid) {
            return@withContext Result.failure(IllegalArgumentException("Cannot force update this user"))
        }
        if (minVersionCode !in 1..1_000_000) {
            return@withContext Result.failure(IllegalArgumentException("Invalid minimum version code"))
        }
        val cleanVersionName = latestVersionName?.trim()?.takeIf { it.isNotEmpty() }?.take(32)
        val cleanMessage = message?.trim()?.takeIf { it.isNotEmpty() }?.take(500)
        val cleanUrl = updateUrl?.trim()?.takeIf { it.isNotEmpty() }?.take(500)
        if (cleanUrl != null && (cleanUrl.length < 10 || !cleanUrl.startsWith("https://"))) {
            return@withContext Result.failure(IllegalArgumentException("Update URL must start with https://"))
        }
        val record = CloudUserForcedUpdate(
            docId = safeTargetUid,
            userId = safeTargetUid,
            minVersionCode = minVersionCode,
            requireImmediate = requireImmediate,
            latestVersionName = cleanVersionName,
            message = cleanMessage,
            updateUrl = cleanUrl,
            forcedByUid = actorUid,
            forcedAtMs = System.currentTimeMillis(),
        )
        val docRef = forcedUpdatesCollection().document(safeTargetUid)
        try {
            docRef.set(record.toWriteMap(safeTargetUid, actorUid)).await()
            Result.success(record)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun clearForcedUpdateUser(targetUid: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        if (!isCurrentUserVerifiedDeveloper()) {
            return@withContext Result.failure(IllegalAccessException("Verified developer account required"))
        }
        val safeTargetUid = safeFirestoreDocId(targetUid)
        if (safeTargetUid.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Invalid target UID"))
        }
        val docRef = forcedUpdatesCollection().document(safeTargetUid)
        try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun submitAvatarModerationRequest(
        displayName: String,
        username: String?,
        currentPhotoUrl: String?,
        proposedPhotoUrl: String,
    ): Result<CloudAvatarModerationRequest> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val cleanProposed = proposedPhotoUrl.trim().take(MAX_CLOUD_AVATAR_LEN)
        if (cleanProposed.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Empty proposed avatar"))
        }
        val cleanName = displayName.trim().ifBlank { "SoundLap User" }.take(64)
        val cleanHandle = username?.let(::normalizeUsernameHandle)?.takeIf(::isValidUsernameHandle)
        val cleanCurrent = currentPhotoUrl?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_CLOUD_AVATAR_LEN)
        val accountUid = com.example.data.local.SoundLapUidFormatter.format(uid)
        val now = System.currentTimeMillis()
        val docRef = avatarRequestsCollection().document(uid)
        val model = CloudAvatarModerationRequest(
            docId = uid,
            userId = uid,
            accountUid = accountUid,
            displayName = cleanName,
            username = cleanHandle,
            currentPhotoUrl = cleanCurrent,
            proposedPhotoUrl = cleanProposed,
            status = AvatarModerationStatus.PENDING.wireValue,
            rejectReason = null,
            reviewedByUid = null,
            reviewedByName = null,
            createdAtMs = now,
            reviewedAtMs = 0L,
        )
        try {
            val existing = docRef.get().await()
            if (existing.exists()) {
                val updateMap = buildMap<String, Any> {
                    put("accountUid", accountUid)
                    put("displayName", cleanName)
                    if (cleanHandle != null) {
                        put("username", cleanHandle)
                    } else if (existing.contains("username")) {
                        put("username", FieldValue.delete())
                    }
                    if (cleanCurrent != null) {
                        put("currentPhotoUrl", cleanCurrent)
                    } else if (existing.contains("currentPhotoUrl")) {
                        put("currentPhotoUrl", FieldValue.delete())
                    }
                    put("proposedPhotoUrl", cleanProposed)
                    put("status", AvatarModerationStatus.PENDING.wireValue)
                    put("createdAtMs", now)
                    put("updatedAt", FieldValue.serverTimestamp())
                    if (existing.contains("rejectReason")) put("rejectReason", FieldValue.delete())
                    if (existing.contains("reviewedByUid")) put("reviewedByUid", FieldValue.delete())
                    if (existing.contains("reviewedByName")) put("reviewedByName", FieldValue.delete())
                    if (existing.contains("reviewedAtMs")) put("reviewedAtMs", FieldValue.delete())
                }
                docRef.update(updateMap).await()
            } else {
                docRef.set(model.toCreateMap(uid)).await()
            }
            Result.success(model)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    fun observeOwnAvatarModerationRequest(uid: String): Flow<CloudAvatarModerationRequest?> = flow {
        val safeUid = safeFirestoreDocId(uid)
        if (safeUid.isBlank()) {
            emit(null)
            return@flow
        }
        val docRef = avatarRequestsCollection().document(safeUid)
        emitAll(
            docRef.snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            CloudAvatarModerationRequest::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        )
                    } else {
                        null
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    emit(null)
                },
        )
    }

    suspend fun cancelOwnAvatarModerationRequest(): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docRef = avatarRequestsCollection().document(uid)
        try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    fun observePendingAvatarModerationRequests(): Flow<List<CloudAvatarModerationRequest>> = flow {
        val uid = requireUserId()
        if (!isCurrentUserAvatarReviewer()) {
            emit(emptyList())
            return@flow
        }
        emitAll(
            avatarRequestsCollection()
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        CloudAvatarModerationRequest::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    ).sortedWith(
                        compareByDescending<CloudAvatarModerationRequest> {
                            it.parsedStatus() == AvatarModerationStatus.PENDING
                        }.thenByDescending { it.createdAtMs },
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, "avatar_requests")
                    }
                    emit(emptyList())
                },
        )
    }

    suspend fun fetchAllAvatarModerationRequests(): Result<List<CloudAvatarModerationRequest>> =
        withContext(Dispatchers.IO) {
            try {
                requireUserId()
            } catch (e: Exception) {
                return@withContext Result.failure(e)
            }
            if (!isCurrentUserAvatarReviewer()) {
                return@withContext Result.failure(IllegalAccessException("Moderator or developer account required"))
            }
            try {
                val snapshot = avatarRequestsCollection().get().await()
                val list = snapshot.toObjects(
                    CloudAvatarModerationRequest::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                ).sortedWith(
                    compareByDescending<CloudAvatarModerationRequest> {
                        it.parsedStatus() == AvatarModerationStatus.PENDING
                    }.thenByDescending { it.createdAtMs },
                )
                Result.success(list)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "avatar_requests")
                Result.failure(e)
            }
        }

    suspend fun approveAvatarModerationRequest(
        request: CloudAvatarModerationRequest,
        reviewerName: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val reviewerUid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        if (!isCurrentUserAvatarReviewer()) {
            return@withContext Result.failure(IllegalAccessException("Moderator or developer account required"))
        }
        val targetUid = safeFirestoreDocId(request.userId.ifBlank { request.docId })
        val cleanPhoto = request.proposedPhotoUrl.trim().take(MAX_CLOUD_AVATAR_LEN)
        if (targetUid.isBlank() || cleanPhoto.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Invalid avatar request"))
        }
        val now = System.currentTimeMillis()
        val reqRef = avatarRequestsCollection().document(targetUid)
        try {
            // 1. Apply the approved avatar to the user's profile (reviewer-only allowed patch)
            userDocRef(targetUid).update(
                mapOf(
                    "photoUrl" to cleanPhoto,
                    "avatarBlocked" to false,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()

            // 2. Patch public_profiles/{targetUid} if it exists
            runCatching {
                val pubSnap = publicProfilesCollection().document(targetUid).get().await()
                if (pubSnap.exists()) {
                    publicProfilesCollection().document(targetUid).update(
                        mapOf(
                            "photoUrl" to cleanPhoto,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    ).await()
                }
            }

            // 3. Patch usernames/{handle} if handle is present
            val handle = request.username?.let(::normalizeUsernameHandle)?.takeIf(::isValidUsernameHandle)
                ?: runCatching {
                    publicProfilesCollection().document(targetUid).get().await()
                        .getString("username")?.let(::normalizeUsernameHandle)?.takeIf(::isValidUsernameHandle)
                }.getOrNull()
            if (handle != null) {
                runCatching {
                    val handleSnap = usernamesCollection().document(handle).get().await()
                    if (handleSnap.exists() && handleSnap.getString("userId") == targetUid) {
                        usernamesCollection().document(handle).update(
                            mapOf(
                                "photoUrl" to cleanPhoto,
                                "updatedAt" to FieldValue.serverTimestamp(),
                            ),
                        ).await()
                    }
                }
            }

            // 4. Mark moderation request as approved
            reqRef.update(
                mapOf(
                    "status" to AvatarModerationStatus.APPROVED.wireValue,
                    "rejectReason" to FieldValue.delete(),
                    "reviewedByUid" to reviewerUid,
                    "reviewedByName" to reviewerName.trim().ifBlank { "Moderator" }.take(64),
                    "reviewedAtMs" to now,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, reqRef.path)
            Result.failure(e)
        }
    }

    suspend fun rejectAvatarModerationRequest(
        request: CloudAvatarModerationRequest,
        reason: String?,
        reviewerName: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val reviewerUid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        if (!isCurrentUserAvatarReviewer()) {
            return@withContext Result.failure(IllegalAccessException("Moderator or developer account required"))
        }
        val targetUid = safeFirestoreDocId(request.userId.ifBlank { request.docId })
        if (targetUid.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Invalid target UID"))
        }
        val cleanReason = reason?.trim()?.takeIf { it.isNotEmpty() }?.take(300)
        val reqRef = avatarRequestsCollection().document(targetUid)
        try {
            val updateMap = buildMap<String, Any> {
                put("status", AvatarModerationStatus.REJECTED.wireValue)
                if (cleanReason != null) {
                    put("rejectReason", cleanReason)
                } else {
                    put("rejectReason", FieldValue.delete())
                }
                put("reviewedByUid", reviewerUid)
                put("reviewedByName", reviewerName.trim().ifBlank { "Moderator" }.take(64))
                put("reviewedAtMs", System.currentTimeMillis())
                put("updatedAt", FieldValue.serverTimestamp())
            }
            reqRef.update(updateMap).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, reqRef.path)
            Result.failure(e)
        }
    }

    data class AdminPollResult(
        val newPendingAvatarRequests: List<CloudAvatarModerationRequest> = emptyList(),
        val newBugReports: List<CloudBugReport> = emptyList(),
    )

    suspend fun fetchAdminNewEventsSince(
        sinceAvatarMs: Long,
        sinceReportMs: Long,
    ): Result<AdminPollResult> = withContext(Dispatchers.IO) {
        try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val isDev = isCurrentUserVerifiedDeveloper()
        val isMod = isCurrentUserVerifiedModerator()
        if (!isDev && !isMod) {
            return@withContext Result.success(AdminPollResult())
        }
        try {
            coroutineScope {
                val avatarsDeferred = async {
                    runCatching {
                        avatarRequestsCollection().get().await()
                            .toObjects(
                                CloudAvatarModerationRequest::class.java,
                                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                            )
                            .filter {
                                it.parsedStatus() == AvatarModerationStatus.PENDING &&
                                    it.createdAtMs > sinceAvatarMs
                            }
                            .sortedByDescending { it.createdAtMs }
                    }.getOrDefault(emptyList())
                }
                val reportsDeferred = async {
                    if (!isDev) {
                        emptyList()
                    } else {
                        runCatching {
                            db.collection("bug_reports").get().await()
                                .toObjects(
                                    CloudBugReport::class.java,
                                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                                )
                                .filter { it.createdAtMs > sinceReportMs }
                                .sortedByDescending { it.createdAtMs }
                        }.getOrDefault(emptyList())
                    }
                }
                Result.success(
                    AdminPollResult(
                        newPendingAvatarRequests = avatarsDeferred.await(),
                        newBugReports = reportsDeferred.await(),
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun syncCloudMetricsSnapshot(
        storageBytes: Long,
        tracksCount: Int,
        playlistsCount: Int,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docRef = db.collection("cloud_metrics").document(uid)
        val model = CloudUserMetrics(
            docId = uid,
            userId = uid,
            storageBytes = storageBytes.coerceAtLeast(0L),
            tracksCount = tracksCount.coerceAtLeast(0),
            playlistsCount = playlistsCount.coerceAtLeast(0),
        )
        try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(model.toUpdateMap()).await()
            } else {
                docRef.set(model.toCreateMap(uid)).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun syncCloudMetricsFromLocal(
        dao: SoundLapaDao,
        profileSnapshot: CloudUserProfile? = null,
        friendsCount: Int = 0,
    ): Result<CloudUserMetrics> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        try {
            val tracks = dao.getAllTracksOnce()
            val playlists = dao.getAllPlaylistsOnce()
            val refs = dao.getAllPlaylistRefsOnce()
            val subscriptionsCount = runCatching { dao.observeArtistSubscriptions().first().size }.getOrDefault(0)
            val refTrackIds = refs.mapTo(HashSet()) { it.trackId }
            val personalTracks = tracks
                .filter { it.isLiked || it.isUserUpload || it.id in refTrackIds }
                .map { CloudSavedTrack.fromTrackEntity(uid, it) }
            val cloudPlaylists = playlists.map { CloudUserPlaylist.fromPlaylistEntity(uid, it) }
            val estimatedBytes = estimateUserCloudStorageBytes(
                profile = profileSnapshot,
                tracks = personalTracks,
                playlists = cloudPlaylists,
                playlistItemsCount = refs.size,
                friendsCount = friendsCount,
                subscriptionsCount = subscriptionsCount,
            )
            syncCloudMetricsSnapshot(
                storageBytes = estimatedBytes,
                tracksCount = personalTracks.size,
                playlistsCount = cloudPlaylists.size,
            ).getOrThrow()
            Result.success(
                CloudUserMetrics(
                    docId = uid,
                    userId = uid,
                    storageBytes = estimatedBytes,
                    tracksCount = personalTracks.size,
                    playlistsCount = cloudPlaylists.size,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchDeveloperCloudStorageStats(): Result<CloudStorageStats> =
        withContext(Dispatchers.IO) {
            val uid = try {
                requireUserId()
            } catch (e: Exception) {
                return@withContext Result.failure(e)
            }
            if (!isCurrentUserVerifiedDeveloper()) {
                return@withContext Result.failure(IllegalAccessException("Verified developer account required"))
            }
            try {
                // Measure exact live Firestore documents owned by the signed-in user
                val userSnap = userDocRef(uid).get().await()
                val tracksSnap = tracksCollection(uid).get().await()
                val playlistsSnap = playlistsCollection(uid).get().await()

                var currentUserBytes = if (userSnap.exists()) {
                    estimateFirestoreDocBytes(userSnap.reference.path, userSnap.data)
                } else {
                    0L
                }
                tracksSnap.documents.forEach { doc ->
                    currentUserBytes += estimateFirestoreDocBytes(doc.reference.path, doc.data)
                }
                playlistsSnap.documents.forEach { plDoc ->
                    currentUserBytes += estimateFirestoreDocBytes(plDoc.reference.path, plDoc.data)
                    val itemsSnap = plDoc.reference.collection("items").get().await()
                    itemsSnap.documents.forEach { itemDoc ->
                        currentUserBytes += estimateFirestoreDocBytes(itemDoc.reference.path, itemDoc.data)
                    }
                }

                val currentUserTracks = tracksSnap.size()
                val currentUserPlaylists = playlistsSnap.size()

                val metricsSnapshot = db.collection("cloud_metrics")
                    .get()
                    .await()
                val userMetrics = metricsSnapshot.toObjects(
                    CloudUserMetrics::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                )
                val selfMetric = userMetrics.find { it.userId == uid }
                val otherMetrics = userMetrics.filter { it.userId != uid }
                val effectiveUserBytes = maxOf(
                    currentUserBytes,
                    selfMetric?.storageBytes?.coerceAtLeast(0L) ?: 0L,
                )
                val effectiveUserTracks = maxOf(
                    currentUserTracks,
                    selfMetric?.tracksCount?.coerceAtLeast(0) ?: 0,
                )
                val effectiveUserPlaylists = maxOf(
                    currentUserPlaylists,
                    selfMetric?.playlistsCount?.coerceAtLeast(0) ?: 0,
                )
                val metricsDocsBytes = metricsSnapshot.documents.sumOf { doc ->
                    estimateFirestoreDocBytes(doc.reference.path, doc.data)
                }

                val reportsSnapshot = db.collection("bug_reports")
                    .get()
                    .await()
                val reportsBytes = reportsSnapshot.documents.sumOf { doc ->
                    estimateFirestoreDocBytes(doc.reference.path, doc.data)
                }

                val avatarReqsSnap = runCatching { avatarRequestsCollection().get().await() }.getOrNull()
                val avatarRequestsBytes = avatarReqsSnap?.documents?.sumOf { doc ->
                    estimateFirestoreDocBytes(doc.reference.path, doc.data)
                } ?: 0L
                val totalAvatarRequests = avatarReqsSnap?.size() ?: 0

                val usersNamesByUid = runCatching {
                    db.collection("users").get().await().documents.associate { doc ->
                        val name = doc.getString("displayName")?.takeIf { it.isNotBlank() } ?: "SoundLap User"
                        val accUid = doc.getString("accountUid")?.takeIf { it.isNotBlank() }
                            ?: com.example.data.local.SoundLapUidFormatter.format(doc.id)
                        doc.id to (name to accUid)
                    }
                }.getOrDefault(emptyMap())

                val otherUsersBytes = otherMetrics.sumOf { it.storageBytes.coerceAtLeast(0L) }
                val accountsBytes = (effectiveUserBytes + otherUsersBytes + metricsDocsBytes).coerceAtLeast(0L)
                val totalUsed = (accountsBytes + reportsBytes + avatarRequestsBytes).coerceAtLeast(0L)

                val hasCurrentUserData = userSnap.exists() || effectiveUserTracks > 0 || effectiveUserPlaylists > 0
                val distinctUsers = buildSet {
                    otherMetrics.forEach { if (it.userId.isNotBlank()) add(it.userId) }
                    if (hasCurrentUserData) add(uid)
                }

                val topUsers = buildList {
                    if (hasCurrentUserData) {
                        val (name, accUid) = usersNamesByUid[uid]
                            ?: (auth.currentUser?.displayName.orEmpty().ifBlank { "Developer" } to com.example.data.local.SoundLapUidFormatter.format(uid))
                        add(
                            CloudStorageUserSlice(
                                userId = uid,
                                displayName = name,
                                accountUid = accUid,
                                storageBytes = effectiveUserBytes,
                                tracksCount = effectiveUserTracks,
                                playlistsCount = effectiveUserPlaylists,
                            ),
                        )
                    }
                    otherMetrics.forEach { m ->
                        val targetUid = m.userId.ifBlank { m.docId }
                        if (targetUid.isNotBlank()) {
                            val (name, accUid) = usersNamesByUid[targetUid]
                                ?: ("SoundLap User" to com.example.data.local.SoundLapUidFormatter.format(targetUid))
                            add(
                                CloudStorageUserSlice(
                                    userId = targetUid,
                                    displayName = name,
                                    accountUid = accUid,
                                    storageBytes = m.storageBytes.coerceAtLeast(0L),
                                    tracksCount = m.tracksCount.coerceAtLeast(0),
                                    playlistsCount = m.playlistsCount.coerceAtLeast(0),
                                ),
                            )
                        }
                    }
                }.sortedByDescending { it.storageBytes }.take(8)

                Result.success(
                    CloudStorageStats(
                        usedBytes = totalUsed,
                        quotaBytes = DEFAULT_CLOUD_QUOTA_BYTES,
                        activeUsersCount = distinctUsers.size,
                        totalTracks = effectiveUserTracks + otherMetrics.sumOf { it.tracksCount.coerceAtLeast(0) },
                        totalPlaylists = effectiveUserPlaylists + otherMetrics.sumOf { it.playlistsCount.coerceAtLeast(0) },
                        totalBugReports = reportsSnapshot.size(),
                        totalAvatarRequests = totalAvatarRequests,
                        accountsBytes = accountsBytes,
                        reportsBytes = reportsBytes,
                        avatarRequestsBytes = avatarRequestsBytes,
                        topUsers = topUsers,
                        isCloudLive = true,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "cloud_metrics")
                Result.failure(e)
            }
        }

    suspend fun getUserProfile(): Result<CloudUserProfile?> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docRef = userDocRef(uid)
        try {
            val snap = docRef.get().await()
            val profile = snap.toObject(
                CloudUserProfile::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
            Result.success(profile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, docRef.path)
            Result.failure(e)
        }
    }

    fun observeSavedTracks(): Flow<List<CloudSavedTrack>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/tracks"
        emitAll(
            tracksCollection(uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        CloudSavedTrack::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                },
        )
    }

    fun observePlaylists(): Flow<List<CloudUserPlaylist>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/playlists"
        emitAll(
            playlistsCollection(uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        CloudUserPlaylist::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                },
        )
    }

    suspend fun upsertSavedTrack(track: TrackEntity): Result<String> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docId = safeFirestoreDocId(track.id)
        val docRef = tracksCollection(uid).document(docId)
        val model = CloudSavedTrack.fromTrackEntity(uid, track)
        try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(model.toUpdateMap()).await()
            } else {
                docRef.set(model.toCreateMap(uid)).await()
            }
            Result.success(docId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun getSavedTrack(trackId: String): Result<CloudSavedTrack?> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docRef = tracksCollection(uid).document(safeFirestoreDocId(trackId))
        try {
            val snap = docRef.get().await()
            val item = snap.toObject(
                CloudSavedTrack::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
            Result.success(item)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun getSavedTracks(): Result<List<CloudSavedTrack>> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val path = "users/$uid/tracks"
        try {
            val snapshot = tracksCollection(uid).get().await()
            val list = snapshot.toObjects(
                CloudSavedTrack::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    suspend fun deleteSavedTrack(trackId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docRef = tracksCollection(uid).document(safeFirestoreDocId(trackId))
        try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun upsertPlaylist(playlist: PlaylistEntity): Result<String> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docId = safeFirestoreDocId(playlist.id)
        val docRef = playlistsCollection(uid).document(docId)
        val model = CloudUserPlaylist.fromPlaylistEntity(uid, playlist)
        try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(model.toUpdateMap()).await()
            } else {
                docRef.set(model.toCreateMap(uid)).await()
            }
            Result.success(docId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun getPlaylists(): Result<List<CloudUserPlaylist>> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val path = "users/$uid/playlists"
        try {
            val snapshot = playlistsCollection(uid).get().await()
            val list = snapshot.toObjects(
                CloudUserPlaylist::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    suspend fun getPlaylistItems(playlistId: String): Result<List<CloudPlaylistItem>> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val safePlId = safeFirestoreDocId(playlistId)
        val path = "users/$uid/playlists/$safePlId/items"
        try {
            val snapshot = playlistItemsCollection(uid, playlistId).get().await()
            val list = snapshot.toObjects(
                CloudPlaylistItem::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            ).sortedWith(compareBy<CloudPlaylistItem> { it.position }.thenBy { it.addedAtMs })
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    suspend fun upsertPlaylistItem(
        playlist: PlaylistEntity,
        track: TrackEntity,
        position: Int,
        addedAtMs: Long,
    ): Result<String> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        // Ensure referenced track exists in user's cloud library
        val trackResult = upsertSavedTrack(track)
        if (trackResult.isFailure) {
            return@withContext Result.failure(trackResult.exceptionOrNull() ?: IllegalStateException("Track sync failed"))
        }

        val playlistDocRef = playlistsCollection(uid).document(safeFirestoreDocId(playlist.id))
        val itemDocId = playlistItemDocId(playlist.id, track.id)
        val itemDocRef = playlistItemsCollection(uid, playlist.id).document(itemDocId)
        val itemModel = CloudPlaylistItem(
            userId = uid,
            playlistId = playlist.id.take(160),
            trackId = track.id.take(200),
            position = position.coerceAtLeast(0),
            addedAtMs = addedAtMs.coerceAtLeast(0L),
        )
        try {
            val playlistSnap = playlistDocRef.get().await()
            val itemSnap = itemDocRef.get().await()
            if (!playlistSnap.exists()) {
                val batch = db.batch()
                val plModel = CloudUserPlaylist.fromPlaylistEntity(uid, playlist)
                batch.set(playlistDocRef, plModel.toCreateMap(uid))
                if (itemSnap.exists()) {
                    batch.update(itemDocRef, itemModel.toUpdateMap())
                } else {
                    batch.set(itemDocRef, itemModel.toCreateMap(uid))
                }
                batch.commit().await()
            } else if (itemSnap.exists()) {
                itemDocRef.update(itemModel.toUpdateMap()).await()
            } else {
                itemDocRef.set(itemModel.toCreateMap(uid)).await()
            }
            Result.success(itemDocId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, itemDocRef.path)
            Result.failure(e)
        }
    }

    suspend fun removePlaylistItem(playlistId: String, trackId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val itemDocRef = playlistItemsCollection(uid, playlistId)
            .document(playlistItemDocId(playlistId, trackId))
        try {
            itemDocRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, itemDocRef.path)
            Result.failure(e)
        }
    }

    suspend fun deletePlaylist(playlistId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val safePlId = safeFirestoreDocId(playlistId)
        val playlistDocRef = playlistsCollection(uid).document(safePlId)
        val itemsCol = playlistDocRef.collection("items")
        try {
            val itemSnapshots = itemsCol.get().await()
            val batches = itemSnapshots.documents.chunked(400)
            for (chunk in batches) {
                val batch = db.batch()
                chunk.forEach { batch.delete(it.reference) }
                batch.commit().await()
            }
            playlistDocRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, playlistDocRef.path)
            Result.failure(e)
        }
    }

    suspend fun pushPlaylistWithTracks(
        playlist: PlaylistEntity,
        tracks: List<TrackEntity>,
        refs: List<PlaylistTrackCrossRef>,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        try {
            upsertPlaylist(playlist).getOrThrow()
            val trackMap = tracks.associateBy { it.id }
            refs.forEach { ref ->
                val track = trackMap[ref.trackId] ?: return@forEach
                upsertPlaylistItem(
                    playlist = playlist,
                    track = track,
                    position = ref.position,
                    addedAtMs = ref.addedAt,
                ).getOrThrow()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun syncWithLocalDatabase(dao: SoundLapaDao): Result<CloudSyncSummary> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        try {
            val cloudTracks = getSavedTracks().getOrThrow()
            val cloudPlaylists = getPlaylists().getOrThrow()
            val cloudItemsByPlaylist = HashMap<String, List<CloudPlaylistItem>>()
            for (pl in cloudPlaylists) {
                val items = getPlaylistItems(pl.playlistId).getOrDefault(emptyList())
                cloudItemsByPlaylist[pl.playlistId] = items
            }

            val localTracks = dao.getAllTracksOnce()
            val localTracksById = localTracks.associateBy { it.id }
            val localPlaylists = dao.getAllPlaylistsOnce()
            val localPlaylistsById = localPlaylists.associateBy { it.id }
            val localRefs = dao.getAllPlaylistRefsOnce()
            val localRefKeys = localRefs.mapTo(HashSet()) { "${it.playlistId}::${it.trackId}" }

            // 1. Restore Cloud -> Room in FK order (tracks -> playlists -> crossRefs)
            var restoredTracksCount = 0
            val mergedRemoteTracks = mutableListOf<TrackEntity>()
            for (ct in cloudTracks) {
                val existing = localTracksById[ct.trackId]
                val merged = ct.toLocalTrackEntity(existing)
                if (existing == null ||
                    (merged.isLiked && !existing.isLiked) ||
                    (merged.isUserUpload && !existing.isUserUpload)
                ) {
                    mergedRemoteTracks += merged
                    if (existing == null) restoredTracksCount++
                }
            }
            if (mergedRemoteTracks.isNotEmpty()) {
                dao.upsertTracks(mergedRemoteTracks)
            }

            var restoredPlaylistsCount = 0
            val cloudPlaylistsById = cloudPlaylists.associateBy { it.playlistId }
            for (cpl in cloudPlaylists) {
                val existingPl = localPlaylistsById[cpl.playlistId]
                if (existingPl == null) {
                    dao.upsertPlaylist(cpl.toLocalPlaylistEntity(null))
                    restoredPlaylistsCount++
                } else if (cpl.isPinned && !existingPl.isPinned) {
                    dao.updatePlaylistPin(existingPl.id, true, cpl.pinnedAtMs)
                }
            }

            val updatedLocalTrackIds = (localTracks.map { it.id } + mergedRemoteTracks.map { it.id }).toHashSet()
            for ((playlistId, items) in cloudItemsByPlaylist) {
                for (item in items) {
                    val key = "$playlistId::${item.trackId}"
                    if (key !in localRefKeys && item.trackId in updatedLocalTrackIds) {
                        dao.addTrackToPlaylist(
                            PlaylistTrackCrossRef(
                                playlistId = playlistId,
                                trackId = item.trackId,
                                addedAt = item.addedAtMs,
                                position = item.position,
                            ),
                        )
                    }
                }
            }

            // 2. Upload local personal data (liked, user uploads, and playlist-referenced tracks) -> Cloud
            val refreshedTracks = dao.getAllTracksOnce()
            val refreshedTracksById = refreshedTracks.associateBy { it.id }
            val refreshedPlaylists = dao.getAllPlaylistsOnce()
            val refreshedRefs = dao.getAllPlaylistRefsOnce()
            val referencedTrackIds = refreshedRefs.mapTo(HashSet()) { it.trackId }
            val cloudTrackById = cloudTracks.associateBy { it.trackId }

            var uploadedTracksCount = 0
            val tracksToPush = refreshedTracks.filter { t ->
                val isPersonal = t.isLiked || t.isUserUpload || t.id in referencedTrackIds
                if (!isPersonal) return@filter false
                val cloudMatch = cloudTrackById[t.id]
                cloudMatch == null ||
                    cloudMatch.isLiked != t.isLiked ||
                    cloudMatch.title != t.title ||
                    cloudMatch.artist != t.artist
            }
            for (track in tracksToPush) {
                if (upsertSavedTrack(track).isSuccess) {
                    uploadedTracksCount++
                }
            }

            val cloudPlaylistIds = cloudPlaylists.mapTo(HashSet()) { it.playlistId }
            var uploadedPlaylistsCount = 0
            for (pl in refreshedPlaylists) {
                val cloudPl = cloudPlaylistsById[pl.id]
                val needsUpload = pl.id !in cloudPlaylistIds ||
                    (cloudPl != null && (
                        cloudPl.isPinned != pl.isPinned ||
                            cloudPl.sortMode != pl.sortMode ||
                            cloudPl.name != pl.name ||
                            cloudPl.description != pl.description
                        ))
                if (needsUpload) {
                    if (upsertPlaylist(pl).isSuccess) {
                        uploadedPlaylistsCount++
                    }
                }
            }

            val refreshedPlaylistsById = refreshedPlaylists.associateBy { it.id }
            val cloudItemKeys = HashSet<String>()
            cloudItemsByPlaylist.forEach { (plId, items) ->
                items.forEach { cloudItemKeys += "$plId::${it.trackId}" }
            }
            for (ref in refreshedRefs) {
                val key = "${ref.playlistId}::${ref.trackId}"
                if (key !in cloudItemKeys) {
                    val pl = refreshedPlaylistsById[ref.playlistId] ?: continue
                    val track = refreshedTracksById[ref.trackId] ?: continue
                    upsertPlaylistItem(
                        playlist = pl,
                        track = track,
                        position = ref.position,
                        addedAtMs = ref.addedAt,
                    )
                }
            }

            val personalCloudTracks = refreshedTracks
                .filter { it.isLiked || it.isUserUpload || it.id in referencedTrackIds }
                .map { CloudSavedTrack.fromTrackEntity(uid, it) }
            val finalTracksCount = maxOf(cloudTracks.size, personalCloudTracks.size)
            val finalPlaylistsCount = maxOf(cloudPlaylists.size, refreshedPlaylists.size)

            val metricsPlaylists = refreshedPlaylists.map { CloudUserPlaylist.fromPlaylistEntity(uid, it) }
            val profileEstimate = getUserProfile().getOrNull()
            val usedBytes = estimateUserCloudStorageBytes(
                profile = profileEstimate,
                tracks = personalCloudTracks,
                playlists = metricsPlaylists,
                playlistItemsCount = refreshedRefs.size,
            )
            runCatching {
                syncCloudMetricsSnapshot(
                    storageBytes = usedBytes,
                    tracksCount = finalTracksCount,
                    playlistsCount = finalPlaylistsCount,
                )
            }

            Result.success(
                CloudSyncSummary(
                    restoredTracks = restoredTracksCount,
                    restoredPlaylists = restoredPlaylistsCount,
                    uploadedTracks = uploadedTracksCount,
                    uploadedPlaylists = uploadedPlaylistsCount,
                    totalCloudTracks = finalTracksCount,
                    totalCloudPlaylists = finalPlaylistsCount,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun syncPublicProfileInternal(
        uid: String,
        displayName: String,
        username: String?,
        photoUrl: String?,
        bio: String?,
    ): CloudPublicProfile {
        val isDev = isCurrentUserVerifiedDeveloper()
        val isMod = isCurrentUserVerifiedModerator()
        val cleanHandle = username?.let(::normalizeUsernameHandle)?.takeIf(::isValidUsernameHandle)
        val model = CloudPublicProfile(
            docId = uid,
            userId = uid,
            displayName = displayName.trim().ifBlank { "SoundLap User" }.take(64),
            username = cleanHandle,
            photoUrl = photoUrl?.trim()?.takeIf { it.isNotEmpty() }?.take(24_000),
            bio = bio?.trim()?.takeIf { it.isNotEmpty() }?.take(180),
            isDeveloper = isDev,
            isModerator = isMod,
            isPublic = true,
        )
        publicProfilesCollection().document(uid)
            .set(model.toWriteMap(uid, allowDeveloperFlag = isDev, allowModeratorFlag = isMod))
            .await()
        if (cleanHandle != null) {
            val handleDocRef = usernamesCollection().document(cleanHandle)
            val existingHandle = runCatching { handleDocRef.get().await() }.getOrNull()
            if (existingHandle == null || !existingHandle.exists() || existingHandle.getString("userId") == uid) {
                val handleModel = CloudUsernameHandle(
                    docId = cleanHandle,
                    username = cleanHandle,
                    userId = uid,
                    displayName = model.displayName,
                    photoUrl = model.photoUrl,
                    isDeveloper = isDev,
                    isModerator = isMod,
                    isPublic = true,
                )
                handleDocRef.set(handleModel.toWriteMap(uid, allowDeveloperFlag = isDev, allowModeratorFlag = isMod)).await()
            }
        }
        return model
    }

    suspend fun syncPublicProfile(
        displayName: String,
        username: String? = null,
        photoUrl: String? = null,
        bio: String? = null,
    ): Result<CloudPublicProfile> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docRef = publicProfilesCollection().document(uid)
        try {
            val model = syncPublicProfileInternal(uid, displayName, username, photoUrl, bio)
            Result.success(model)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun claimOrUpdateUsername(
        rawHandle: String,
        displayName: String,
        photoUrl: String? = null,
        bio: String? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val handle = normalizeUsernameHandle(rawHandle)
        if (!isValidUsernameHandle(handle)) {
            return@withContext Result.failure(
                IllegalArgumentException("Handle must be 3-24 characters: a-z, 0-9, _"),
            )
        }
        val handleDocRef = usernamesCollection().document(handle)
        try {
            val existingHandleSnap = handleDocRef.get().await()
            val ownerUid = existingHandleSnap.getString("userId")
            if (existingHandleSnap.exists() && ownerUid != null && ownerUid != uid) {
                return@withContext Result.failure(IllegalStateException("Username @$handle is already taken"))
            }

            val userSnap = userDocRef(uid).get().await()
            val previousHandle = userSnap.getString("username")?.let(::normalizeUsernameHandle)
                ?.takeIf(::isValidUsernameHandle)

            val isDev = isCurrentUserVerifiedDeveloper()
            val isMod = isCurrentUserVerifiedModerator()
            val cleanName = displayName.trim().ifBlank { "SoundLap User" }.take(64)
            val cleanPhoto = photoUrl?.trim()?.takeIf { it.isNotEmpty() }?.take(24_000)

            val handleModel = CloudUsernameHandle(
                docId = handle,
                username = handle,
                userId = uid,
                displayName = cleanName,
                photoUrl = cleanPhoto,
                isDeveloper = isDev,
                isModerator = isMod,
                isPublic = true,
            )
            handleDocRef.set(handleModel.toWriteMap(uid, allowDeveloperFlag = isDev, allowModeratorFlag = isMod)).await()

            if (userSnap.exists()) {
                userDocRef(uid).update(
                    mapOf(
                        "username" to handle,
                        "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                    ),
                ).await()
            } else {
                val createdProfile = CloudUserProfile(
                    userId = uid,
                    displayName = cleanName,
                    username = handle,
                    email = auth.currentUser?.email,
                    photoUrl = cleanPhoto,
                    bio = bio,
                )
                userDocRef(uid).set(createdProfile.toCreateMap(uid)).await()
            }

            syncPublicProfileInternal(
                uid = uid,
                displayName = cleanName,
                username = handle,
                photoUrl = cleanPhoto,
                bio = bio ?: userSnap.getString("bio"),
            )

            if (previousHandle != null && previousHandle != handle) {
                runCatching {
                    val prevSnap = usernamesCollection().document(previousHandle).get().await()
                    if (prevSnap.exists() && prevSnap.getString("userId") == uid) {
                        usernamesCollection().document(previousHandle).delete().await()
                    }
                }
            }
            Result.success(handle)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, handleDocRef.path)
            Result.failure(e)
        }
    }

    suspend fun getPublicProfile(userId: String): Result<CloudPublicProfile?> = withContext(Dispatchers.IO) {
        try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docId = safeFirestoreDocId(userId)
        val docRef = publicProfilesCollection().document(docId)
        try {
            val snap = docRef.get().await()
            val profile = snap.toObject(
                CloudPublicProfile::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
            Result.success(profile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun getDeveloperPublicProfile(): Result<CloudPublicProfile?> = withContext(Dispatchers.IO) {
        try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        try {
            val devSnap = publicProfilesCollection()
                .whereEqualTo("isDeveloper", true)
                .limit(1)
                .get()
                .await()
            val found = devSnap.toObjects(
                CloudPublicProfile::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            ).firstOrNull()
            if (found != null) {
                return@withContext Result.success(found)
            }
            val handleSnap = usernamesCollection().document(DEVELOPER_DEFAULT_HANDLE).get().await()
            if (handleSnap.exists()) {
                val handleObj = handleSnap.toObject(
                    CloudUsernameHandle::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                )
                if (handleObj != null && handleObj.userId.isNotBlank()) {
                    val pub = getPublicProfile(handleObj.userId).getOrNull()
                    if (pub != null) return@withContext Result.success(pub)
                    return@withContext Result.success(
                        CloudPublicProfile(
                            docId = handleObj.userId,
                            userId = handleObj.userId,
                            displayName = handleObj.displayName.ifBlank { "TylerW1nston" },
                            username = handleObj.username,
                            photoUrl = handleObj.photoUrl,
                            isDeveloper = handleObj.isDeveloper,
                            isPublic = true,
                        ),
                    )
                }
            }
            Result.success(null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "public_profiles")
            Result.failure(e)
        }
    }

    suspend fun searchUsersByUsername(query: String): Result<List<CloudPublicProfile>> =
        withContext(Dispatchers.IO) {
            val myUid = try {
                requireUserId()
            } catch (e: Exception) {
                return@withContext Result.failure(e)
            }
            val cleanQuery = normalizeUsernameHandle(query)
            try {
                val resultsByUid = LinkedHashMap<String, CloudPublicProfile>()
                if (isValidUsernameHandle(cleanQuery)) {
                    val exactSnap = runCatching { usernamesCollection().document(cleanQuery).get().await() }.getOrNull()
                    if (exactSnap != null && exactSnap.exists()) {
                        val handleObj = exactSnap.toObject(
                            CloudUsernameHandle::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        )
                        if (handleObj != null && handleObj.userId.isNotBlank()) {
                            val pub = getPublicProfile(handleObj.userId).getOrNull()
                            val profile = pub ?: CloudPublicProfile(
                                docId = handleObj.userId,
                                userId = handleObj.userId,
                                displayName = handleObj.displayName,
                                username = handleObj.username,
                                photoUrl = handleObj.photoUrl,
                                isDeveloper = handleObj.isDeveloper,
                                isPublic = true,
                            )
                            resultsByUid[profile.userId] = profile
                        }
                    }
                }

                val listSnap = publicProfilesCollection()
                    .whereEqualTo("isPublic", true)
                    .limit(100)
                    .get()
                    .await()
                val publicUsers = listSnap.toObjects(
                    CloudPublicProfile::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                )
                for (profile in publicUsers) {
                    val matches = cleanQuery.isBlank() ||
                        (profile.username?.contains(cleanQuery, ignoreCase = true) == true) ||
                        profile.displayName.contains(cleanQuery, ignoreCase = true)
                    if (matches && profile.userId.isNotBlank()) {
                        resultsByUid.putIfAbsent(profile.userId, profile)
                    }
                }

                val sorted = resultsByUid.values
                    .filter { cleanQuery.isNotBlank() || it.userId != myUid }
                    .sortedWith(
                        compareByDescending<CloudPublicProfile> { it.isDeveloper }
                            .thenByDescending { it.username?.equals(cleanQuery, ignoreCase = true) == true }
                            .thenBy { it.displayName.lowercase() },
                    )
                Result.success(sorted)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "public_profiles")
                Result.failure(e)
            }
        }

    suspend fun addFriend(friend: CloudPublicProfile): Result<CloudFriend> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val safeFriendUid = safeFirestoreDocId(friend.userId)
        if (safeFriendUid == uid || friend.userId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Cannot add yourself as friend"))
        }
        val docRef = friendsCollection(uid).document(safeFriendUid)
        val model = CloudFriend(
            docId = safeFriendUid,
            userId = uid,
            friendUid = safeFriendUid,
            username = friend.username?.let(::normalizeUsernameHandle)?.takeIf(::isValidUsernameHandle),
            displayName = friend.displayName.ifBlank { "SoundLap User" },
            photoUrl = friend.photoUrl,
            isDeveloper = friend.isDeveloper,
            isModerator = friend.isModerator || isVerifiedModeratorUid(safeFriendUid),
            addedAtMs = System.currentTimeMillis(),
        )
        try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(model.toUpdateMap()).await()
            } else {
                docRef.set(model.toCreateMap(uid)).await()
            }
            Result.success(model)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun removeFriend(friendUid: String): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docRef = friendsCollection(uid).document(safeFirestoreDocId(friendUid))
        try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun getFriends(): Result<List<CloudFriend>> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val path = "users/$uid/friends"
        try {
            val snap = friendsCollection(uid).get().await()
            val list = snap.toObjects(
                CloudFriend::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            ).sortedWith(compareByDescending<CloudFriend> { it.isDeveloper }.thenBy { it.displayName.lowercase() })
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    suspend fun upsertArtistSubscription(
        artistName: String,
        avatarUrl: String? = null,
        soundCloudUrl: String? = null,
        spotifyArtistId: String? = null,
        subscribedAtMs: Long = System.currentTimeMillis(),
    ): Result<String> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val cleanName = artistName.trim().take(120)
        if (cleanName.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Blank artist name"))
        }
        val artistKey = artistSubscriptionDocId(cleanName)
        val docRef = artistSubscriptionsCollection(uid).document(artistKey)
        val model = CloudArtistSubscription(
            docId = artistKey,
            userId = uid,
            artistKey = artistKey,
            artistName = cleanName,
            avatarUrl = avatarUrl,
            soundCloudUrl = soundCloudUrl,
            spotifyArtistId = spotifyArtistId,
            subscribedAtMs = subscribedAtMs,
        )
        try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(model.toUpdateMap()).await()
            } else {
                docRef.set(model.toCreateMap(uid)).await()
            }
            Result.success(artistKey)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun removeArtistSubscription(artistKeyOrName: String): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val key = if (artistKeyOrName.startsWith("art_")) {
            safeFirestoreDocId(artistKeyOrName)
        } else {
            artistSubscriptionDocId(artistKeyOrName)
        }
        val docRef = artistSubscriptionsCollection(uid).document(key)
        try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun getArtistSubscriptions(): Result<List<CloudArtistSubscription>> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val path = "users/$uid/artist_subscriptions"
        try {
            val snap = artistSubscriptionsCollection(uid).get().await()
            val list = snap.toObjects(
                CloudArtistSubscription::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            ).sortedByDescending { it.subscribedAtMs }
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    suspend fun updateUserPresenceAndNowPlaying(
        isOnline: Boolean,
        trackId: String?,
        trackTitle: String?,
        trackArtist: String?,
        trackCoverUrl: String?,
        isPlaying: Boolean,
        appVersion: String? = com.example.BuildConfig.VERSION_NAME,
        listeningEvents: List<com.example.data.local.ListeningPlayEvent>? = null,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        val docRef = userDocRef(uid)
        val now = System.currentTimeMillis()
        val cleanTrackId = trackId?.trim()?.takeIf { it.isNotEmpty() }?.take(180)
        val cleanTitle = trackTitle?.trim()?.takeIf { it.isNotEmpty() }?.take(180)
        val cleanArtist = trackArtist?.trim()?.takeIf { it.isNotEmpty() }?.take(180)
        val cleanCover = compactCloudUrl(trackCoverUrl, 320)
        val cleanVersion = appVersion?.trim()?.takeIf { it.isNotEmpty() }?.take(32)
        val encodedStats = listeningEvents
            ?.takeIf { it.isNotEmpty() }
            ?.let { CloudUserProfile.encodeListeningEventsForCloud(it) }
        try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                val updateMap = buildMap<String, Any> {
                    put("isOnline", isOnline)
                    put("lastActiveAtMs", now)
                    put("currentTrackIsPlaying", isPlaying && cleanTrackId != null)
                    put("currentTrackUpdatedAtMs", now)
                    if (cleanVersion != null) {
                        put("appVersion", cleanVersion)
                    }
                    if (encodedStats != null) {
                        put("listeningStatsJson", encodedStats)
                    }
                    if (cleanTrackId != null) {
                        put("currentTrackId", cleanTrackId)
                        put("currentTrackTitle", cleanTitle ?: "Track")
                        put("currentTrackArtist", cleanArtist ?: "Artist")
                        if (cleanCover != null) {
                            put("currentTrackCoverUrl", cleanCover)
                        } else {
                            put("currentTrackCoverUrl", FieldValue.delete())
                        }
                    } else {
                        put("currentTrackId", FieldValue.delete())
                        put("currentTrackTitle", FieldValue.delete())
                        put("currentTrackArtist", FieldValue.delete())
                        put("currentTrackCoverUrl", FieldValue.delete())
                    }
                    put("updatedAt", FieldValue.serverTimestamp())
                }
                docRef.update(updateMap).await()
            } else {
                val fallbackName = auth.currentUser?.displayName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: auth.currentUser?.email?.substringBefore('@')?.takeIf { it.isNotBlank() }
                    ?: "SoundLap User"
                val baseProfile = CloudUserProfile(
                    docId = uid,
                    userId = uid,
                    displayName = fallbackName,
                    email = auth.currentUser?.email,
                    photoUrl = auth.currentUser?.photoUrl?.toString(),
                    appVersion = cleanVersion,
                    listeningStatsJson = encodedStats,
                )
                val createMap = baseProfile.toCreateMap(uid).toMutableMap()
                createMap["isOnline"] = isOnline
                createMap["lastActiveAtMs"] = now
                createMap["currentTrackIsPlaying"] = isPlaying && cleanTrackId != null
                createMap["currentTrackUpdatedAtMs"] = now
                if (cleanTrackId != null) {
                    createMap["currentTrackId"] = cleanTrackId
                    createMap["currentTrackTitle"] = cleanTitle ?: "Track"
                    createMap["currentTrackArtist"] = cleanArtist ?: "Artist"
                    if (cleanCover != null) {
                        createMap["currentTrackCoverUrl"] = cleanCover
                    }
                }
                docRef.set(createMap).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    private fun bannedUsersCollection() = db.collection("banned_users")

    fun observeOwnBanStatus(uid: String): Flow<CloudBanRecord?> = flow {
        val safeUid = safeFirestoreDocId(uid)
        if (safeUid.isBlank()) {
            emit(null)
            return@flow
        }
        val docRef = bannedUsersCollection().document(safeUid)
        emitAll(
            docRef.snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            CloudBanRecord::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        )
                    } else {
                        null
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, docRef.path)
                    }
                    emit(null)
                },
        )
    }

    suspend fun banUser(
        targetUid: String,
        reason: String? = null,
    ): Result<CloudBanRecord> = withContext(Dispatchers.IO) {
        val actorUid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        if (!isCurrentUserVerifiedDeveloper()) {
            return@withContext Result.failure(IllegalAccessException("Verified developer account required"))
        }
        val safeTargetUid = safeFirestoreDocId(targetUid)
        if (safeTargetUid.isBlank() || safeTargetUid == actorUid) {
            return@withContext Result.failure(IllegalArgumentException("Cannot ban this user"))
        }
        val cleanReason = reason?.trim()?.takeIf { it.isNotEmpty() }?.take(300)
        val record = CloudBanRecord(
            docId = safeTargetUid,
            userId = safeTargetUid,
            reason = cleanReason,
            bannedByUid = actorUid,
            bannedAtMs = System.currentTimeMillis(),
        )
        val docRef = bannedUsersCollection().document(safeTargetUid)
        try {
            docRef.set(record.toWriteMap(safeTargetUid, actorUid)).await()
            Result.success(record)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun unbanUser(targetUid: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        if (!isCurrentUserVerifiedDeveloper()) {
            return@withContext Result.failure(IllegalAccessException("Verified developer account required"))
        }
        val safeTargetUid = safeFirestoreDocId(targetUid)
        if (safeTargetUid.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Invalid target UID"))
        }
        val docRef = bannedUsersCollection().document(safeTargetUid)
        try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    private suspend fun deleteDocRefsInBatches(refs: List<com.google.firebase.firestore.DocumentReference>) {
        if (refs.isEmpty()) return
        for (chunk in refs.chunked(400)) {
            val batch = db.batch()
            chunk.forEach { batch.delete(it) }
            batch.commit().await()
        }
    }

    suspend fun deleteDeveloperUserFromServer(targetUid: String): Result<Unit> = withContext(Dispatchers.IO) {
        val actorUid = try {
            requireUserId()
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        if (!isCurrentUserVerifiedDeveloper()) {
            return@withContext Result.failure(IllegalAccessException("Verified developer account required"))
        }
        val safeUid = safeFirestoreDocId(targetUid)
        if (safeUid.isBlank() || safeUid == actorUid) {
            return@withContext Result.failure(IllegalArgumentException("Cannot delete this user"))
        }
        try {
            val userRef = userDocRef(safeUid)
            val userSnap = runCatching { userRef.get().await() }.getOrNull()
            val storedHandle = userSnap?.getString("username")?.let(::normalizeUsernameHandle)
                ?.takeIf(::isValidUsernameHandle)

            val playlistsSnap = playlistsCollection(safeUid).get().await()
            val allRefsToDelete = ArrayList<com.google.firebase.firestore.DocumentReference>()

            for (plDoc in playlistsSnap.documents) {
                val itemsSnap = plDoc.reference.collection("items").get().await()
                itemsSnap.documents.forEach { allRefsToDelete += it.reference }
                allRefsToDelete += plDoc.reference
            }
            tracksCollection(safeUid).get().await().documents.forEach { allRefsToDelete += it.reference }
            friendsCollection(safeUid).get().await().documents.forEach { allRefsToDelete += it.reference }
            artistSubscriptionsCollection(safeUid).get().await().documents.forEach { allRefsToDelete += it.reference }

            val handleRefs = linkedSetOf<String>()
            runCatching {
                usernamesCollection().whereEqualTo("userId", safeUid).get().await()
            }.getOrNull()?.documents?.forEach { handleRefs += it.id }
            if (storedHandle != null) {
                val directHandleSnap = runCatching { usernamesCollection().document(storedHandle).get().await() }.getOrNull()
                if (directHandleSnap?.exists() == true && directHandleSnap.getString("userId") == safeUid) {
                    handleRefs += directHandleSnap.id
                }
            }
            handleRefs.forEach { handleId -> allRefsToDelete += usernamesCollection().document(handleId) }

            runCatching {
                db.collection("bug_reports").whereEqualTo("userId", safeUid).get().await()
            }.getOrNull()?.documents?.forEach { allRefsToDelete += it.reference }

            allRefsToDelete += publicProfilesCollection().document(safeUid)
            allRefsToDelete += db.collection("cloud_metrics").document(safeUid)
            allRefsToDelete += userRef

            deleteDocRefsInBatches(allRefsToDelete)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, "users/$safeUid")
            Result.failure(e)
        }
    }

    private fun buildDeveloperUserOverview(
        profile: CloudUserProfile,
        metrics: CloudUserMetrics?,
        banRecord: CloudBanRecord?,
        forcedUpdateRecord: CloudUserForcedUpdate? = null,
        fallbackUid: String,
        minProfileBytes: Long = 0L,
    ): DeveloperUserOverview {
        val uid = profile.userId.ifBlank { fallbackUid }
        val nowMs = System.currentTimeMillis()
        val (effectiveIsOnline, effectiveTrackIsPlaying) = resolveDeveloperPresenceStatus(
            profile = profile,
            nowMs = nowMs,
        )
        val metricBytes = metrics?.storageBytes?.coerceAtLeast(0L) ?: 0L
        val resolvedStorageBytes = maxOf(metricBytes, minProfileBytes.coerceAtLeast(0L))
        return DeveloperUserOverview(
            userId = uid,
            accountUid = profile.accountUid?.takeIf { it.isNotBlank() }
                ?: com.example.data.local.SoundLapUidFormatter.format(uid),
            displayName = profile.displayName.ifBlank { "SoundLap User" },
            username = profile.username?.takeIf { it.isNotBlank() },
            email = profile.email?.takeIf { it.isNotBlank() },
            photoUrl = if (profile.avatarBlocked) null else profile.photoUrl,
            bio = profile.bio?.takeIf { it.isNotBlank() },
            isOnline = effectiveIsOnline,
            lastActiveAtMs = profile.lastActiveAtMs,
            currentTrackId = profile.currentTrackId?.takeIf { it.isNotBlank() },
            currentTrackTitle = profile.currentTrackTitle?.takeIf { it.isNotBlank() },
            currentTrackArtist = profile.currentTrackArtist?.takeIf { it.isNotBlank() },
            currentTrackCoverUrl = profile.currentTrackCoverUrl?.takeIf { it.isNotBlank() },
            currentTrackIsPlaying = effectiveTrackIsPlaying,
            currentTrackUpdatedAtMs = profile.currentTrackUpdatedAtMs,
            storageBytes = resolvedStorageBytes,
            tracksCount = metrics?.tracksCount?.coerceAtLeast(0) ?: 0,
            playlistsCount = metrics?.playlistsCount?.coerceAtLeast(0) ?: 0,
            listeningEvents = profile.parsedListeningEvents(),
            searchHistory = profile.searchHistory.orEmpty(),
            settings = profile.parsedSettings(),
            profileUpdatedAtMs = profile.updatedAt?.toDate()?.time ?: profile.lastActiveAtMs,
            appVersion = profile.appVersion?.trim()?.takeIf { it.isNotEmpty() },
            isBanned = banRecord != null,
            banReason = banRecord?.reason,
            bannedAtMs = banRecord?.bannedAtMs ?: 0L,
            isModerator = isVerifiedModeratorUid(uid),
            forcedUpdateRecord = forcedUpdateRecord,
        )
    }

    suspend fun fetchDeveloperAllUsersOverview(): Result<List<DeveloperUserOverview>> =
        withContext(Dispatchers.IO) {
            try {
                requireUserId()
            } catch (e: Exception) {
                return@withContext Result.failure(e)
            }
            if (!isCurrentUserVerifiedDeveloper()) {
                return@withContext Result.failure(IllegalAccessException("Verified developer account required"))
            }
            try {
                coroutineScope {
                    val usersDeferred = async { db.collection("users").get().await() }
                    val metricsDeferred = async {
                        runCatching { db.collection("cloud_metrics").get().await() }.getOrNull()
                    }
                    val bansDeferred = async {
                        runCatching { bannedUsersCollection().get().await() }.getOrNull()
                    }
                    val forcedUpdatesDeferred = async {
                        runCatching { forcedUpdatesCollection().get().await() }.getOrNull()
                    }
                    val usersSnap = usersDeferred.await()
                    val metricsSnap = metricsDeferred.await()
                    val bansSnap = bansDeferred.await()
                    val forcedUpdatesSnap = forcedUpdatesDeferred.await()

                    val metricsByUid = metricsSnap
                        ?.toObjects(CloudUserMetrics::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        ?.associateBy { it.userId.ifBlank { it.docId } }
                        .orEmpty()

                    val bansByUid = bansSnap
                        ?.toObjects(CloudBanRecord::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        ?.associateBy { it.userId.ifBlank { it.docId } }
                        .orEmpty()

                    val forcedUpdatesByUid = forcedUpdatesSnap
                        ?.toObjects(CloudUserForcedUpdate::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        ?.associateBy { it.userId.ifBlank { it.docId } }
                        .orEmpty()

                    val overviews = usersSnap.documents.mapNotNull { doc ->
                        val profile = doc.toObject(
                            CloudUserProfile::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        ) ?: return@mapNotNull null
                        val uid = profile.userId.ifBlank { doc.id }
                        val profileDocBytes = estimateFirestoreDocBytes(doc.reference.path, doc.data)
                        buildDeveloperUserOverview(
                            profile = profile,
                            metrics = metricsByUid[uid],
                            banRecord = bansByUid[uid],
                            forcedUpdateRecord = forcedUpdatesByUid[uid],
                            fallbackUid = doc.id,
                            minProfileBytes = profileDocBytes,
                        )
                    }.sortedWith(
                        compareByDescending<DeveloperUserOverview> { it.isOnline }
                            .thenByDescending { it.currentTrackIsPlaying }
                            .thenByDescending { it.lastActiveAtMs }
                            .thenBy { it.displayName.lowercase() },
                    )
                    Result.success(overviews)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "users")
                Result.failure(e)
            }
        }

    suspend fun fetchDeveloperUserDetails(targetUid: String): Result<DeveloperUserFullDetails> =
        withContext(Dispatchers.IO) {
            try {
                requireUserId()
            } catch (e: Exception) {
                return@withContext Result.failure(e)
            }
            if (!isCurrentUserVerifiedDeveloper()) {
                return@withContext Result.failure(IllegalAccessException("Verified developer account required"))
            }
            val safeUid = safeFirestoreDocId(targetUid)
            if (safeUid.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Invalid target UID"))
            }
            try {
                coroutineScope {
                    val userDeferred = async { userDocRef(safeUid).get().await() }
                    val metricsDeferred = async {
                        runCatching { db.collection("cloud_metrics").document(safeUid).get().await() }.getOrNull()
                    }
                    val banDeferred = async {
                        runCatching { bannedUsersCollection().document(safeUid).get().await() }.getOrNull()
                    }
                    val forcedUpdateDeferred = async {
                        runCatching { forcedUpdatesCollection().document(safeUid).get().await() }.getOrNull()
                    }
                    val tracksDeferred = async { tracksCollection(safeUid).get().await() }
                    val playlistsDeferred = async { playlistsCollection(safeUid).get().await() }
                    val friendsDeferred = async { friendsCollection(safeUid).get().await() }
                    val subsDeferred = async { artistSubscriptionsCollection(safeUid).get().await() }

                    val userSnap = userDeferred.await()
                    val metricsSnap = metricsDeferred.await()
                    val banSnap = banDeferred.await()
                    val forcedUpdateSnap = forcedUpdateDeferred.await()
                    val tracksSnap = tracksDeferred.await()
                    val playlistsSnap = playlistsDeferred.await()
                    val friendsSnap = friendsDeferred.await()
                    val subsSnap = subsDeferred.await()

                    val profile = userSnap.toObject(
                        CloudUserProfile::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    ) ?: CloudUserProfile(docId = safeUid, userId = safeUid)
                    val metric = metricsSnap?.toObject(
                        CloudUserMetrics::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    )
                    val banRecord = if (banSnap?.exists() == true) {
                        banSnap.toObject(
                            CloudBanRecord::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        )
                    } else {
                        null
                    }
                    val forcedUpdateRecord = if (forcedUpdateSnap?.exists() == true) {
                        forcedUpdateSnap.toObject(
                            CloudUserForcedUpdate::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        )
                    } else {
                        null
                    }
                    val savedTracks = tracksSnap.toObjects(
                        CloudSavedTrack::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    ).sortedWith(
                        compareByDescending<CloudSavedTrack> { it.isLiked }
                            .thenByDescending { it.playCount }
                            .thenBy { it.title.lowercase() },
                    )
                    val tracksById = savedTracks.associateBy { it.trackId }

                    val playlistDetails = playlistsSnap.documents.map { plDoc ->
                        async {
                            val playlist = plDoc.toObject(
                                CloudUserPlaylist::class.java,
                                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                            ) ?: return@async null
                            val itemsSnap = runCatching { plDoc.reference.collection("items").get().await() }.getOrNull()
                            val items = itemsSnap?.toObjects(
                                CloudPlaylistItem::class.java,
                                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                            ).orEmpty().sortedWith(
                                compareBy<CloudPlaylistItem> { it.position }.thenBy { it.addedAtMs },
                            )
                            val resolvedTracks = items.map { item ->
                                tracksById[item.trackId] ?: CloudSavedTrack(
                                    userId = safeUid,
                                    trackId = item.trackId,
                                    title = item.trackId,
                                    artist = "",
                                )
                            }
                            DeveloperUserPlaylistDetails(playlist = playlist, tracks = resolvedTracks)
                        }
                    }.awaitAll().filterNotNull().sortedWith(
                        compareByDescending<DeveloperUserPlaylistDetails> { it.playlist.isPinned }
                            .thenByDescending { it.playlist.playlistCreatedAtMs },
                    )

                    val friends = friendsSnap.toObjects(
                        CloudFriend::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    ).sortedWith(
                        compareByDescending<CloudFriend> { it.isDeveloper }.thenBy { it.displayName.lowercase() },
                    )
                    val subscriptions = subsSnap.toObjects(
                        CloudArtistSubscription::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    ).sortedByDescending { it.subscribedAtMs }

                    val profileDocBytes = if (userSnap.exists()) {
                        estimateFirestoreDocBytes(userSnap.reference.path, userSnap.data)
                    } else {
                        0L
                    }
                    val totalPlaylistItemsCount = playlistDetails.sumOf { it.tracks.size }
                    val exactAccountBytes = estimateUserCloudStorageBytes(
                        profile = profile,
                        tracks = savedTracks,
                        playlists = playlistDetails.map { it.playlist },
                        playlistItemsCount = totalPlaylistItemsCount,
                        friendsCount = friends.size,
                        subscriptionsCount = subscriptions.size,
                    )
                    val baseOverview = buildDeveloperUserOverview(
                        profile = profile,
                        metrics = metric,
                        banRecord = banRecord,
                        forcedUpdateRecord = forcedUpdateRecord,
                        fallbackUid = safeUid,
                        minProfileBytes = profileDocBytes,
                    )
                    val enrichedOverview = baseOverview.copy(
                        storageBytes = maxOf(baseOverview.storageBytes, exactAccountBytes, profileDocBytes),
                        tracksCount = maxOf(baseOverview.tracksCount, savedTracks.size),
                        playlistsCount = maxOf(baseOverview.playlistsCount, playlistDetails.size),
                    )
                    Result.success(
                        DeveloperUserFullDetails(
                            overview = enrichedOverview,
                            tracks = savedTracks,
                            playlists = playlistDetails,
                            friends = friends,
                            subscriptions = subscriptions,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.GET, "users/$safeUid")
                Result.failure(e)
            }
        }

    companion object {
        private const val ONLINE_FRESHNESS_MS = 4L * 60_000L
        private const val ACTIVE_PLAYBACK_FRESHNESS_MS = 5L * 60_000L

        fun lazyForDatabase(
            databaseId: String,
            auth: FirebaseAuth = Firebase.auth,
        ): CloudLibraryRepository = CloudLibraryRepository(
            dbProvider = { FirebaseFirestore.getInstance(databaseId) },
            auth = auth,
        )

        /**
         * Resolves effective (isOnline, currentTrackIsPlaying) for the Developer Users Inspector.
         * Active background playback with a fresh heartbeat keeps currentTrackIsPlaying = true
         * even when the app window is minimized, while an explicit pause immediately sets
         * profile.currentTrackIsPlaying = false.
         */
        fun resolveDeveloperPresenceStatus(
            profile: CloudUserProfile,
            nowMs: Long = System.currentTimeMillis(),
        ): Pair<Boolean, Boolean> {
            val hasTrackMeta = !profile.currentTrackTitle.isNullOrBlank() ||
                !profile.currentTrackId.isNullOrBlank()
            val playbackTimestampMs = profile.currentTrackUpdatedAtMs
                .takeIf { it > 0L }
                ?: profile.lastActiveAtMs
            val activePlaybackFresh = profile.currentTrackIsPlaying &&
                hasTrackMeta &&
                playbackTimestampMs > 0L &&
                (nowMs - playbackTimestampMs) <= ACTIVE_PLAYBACK_FRESHNESS_MS

            val foregroundOnlineFresh = profile.isOnline &&
                profile.lastActiveAtMs > 0L &&
                (nowMs - profile.lastActiveAtMs) <= ONLINE_FRESHNESS_MS

            val effectiveIsOnline = foregroundOnlineFresh || activePlaybackFresh
            return effectiveIsOnline to activePlaybackFresh
        }
    }
}
