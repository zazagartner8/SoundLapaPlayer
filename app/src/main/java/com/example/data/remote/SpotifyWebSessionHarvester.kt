package com.example.data.remote

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicReference

data class SpotifyHarvestedPathfinderQuery(
    val endpointUrl: String,
    val method: String,
    val operationName: String,
    val sha256Hash: String,
    val templateVariablesJson: String? = null,
)

data class SpotifyHarvestedSession(
    val accessToken: String,
    val clientToken: String?,
    val pathfinderQuery: SpotifyHarvestedPathfinderQuery? = null,
    val capturedAtMs: Long = System.currentTimeMillis(),
)

data class PathfinderPlaylistPage(
    val playlistTitle: String?,
    val playlistCover: String?,
    val totalCount: Int?,
    val rawItemCount: Int,
    val tracks: List<ImportedTrackQuery>,
)

/**
 * Headless offscreen WebView harvester that lets Spotify's own live Web Player bundle solve
 * current TOTP challenges and issue an authenticated Pathfinder GraphQL request.
 *
 * Captures the live Bearer token, Client-Token, and persisted query hash (v2/v1), then tears down
 * the WebView immediately so [PlaylistImporter] can paginate all tracks (>100) via OkHttp.
 */
object SpotifyWebSessionHarvester {

    private const val SESSION_CACHE_TTL_MS = 15L * 60L * 1000L
    private val jsonParser = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Volatile
    private var cachedSession: SpotifyHarvestedSession? = null
    private val cacheLock = Any()

    fun peekCachedSession(): SpotifyHarvestedSession? {
        val now = System.currentTimeMillis()
        synchronized(cacheLock) {
            val existing = cachedSession ?: return null
            return if (now - existing.capturedAtMs < SESSION_CACHE_TTL_MS) existing else null
        }
    }

    fun invalidateCache() {
        synchronized(cacheLock) {
            cachedSession = null
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun harvestSession(
        context: Context,
        playlistUrl: String,
        forceRefresh: Boolean = false,
        timeoutMs: Long = 16_000L,
    ): SpotifyHarvestedSession? {
        if (!forceRefresh) {
            peekCachedSession()?.let { existing ->
                if (existing.pathfinderQuery != null && !existing.clientToken.isNullOrBlank()) {
                    return existing
                }
            }
        }

        val tokenRef = AtomicReference<String?>(null)
        val clientTokenRef = AtomicReference<String?>(null)
        val queryRef = AtomicReference<SpotifyHarvestedPathfinderQuery?>(null)
        val completion = CompletableDeferred<SpotifyHarvestedSession?>()

        fun buildCurrentSession(): SpotifyHarvestedSession? {
            val tok = tokenRef.get()?.takeIf { it.isNotBlank() } ?: return null
            return SpotifyHarvestedSession(
                accessToken = tok,
                clientToken = clientTokenRef.get()?.takeIf { it.isNotBlank() },
                pathfinderQuery = queryRef.get(),
            )
        }

        fun checkReady() {
            val session = buildCurrentSession() ?: return
            if (session.pathfinderQuery != null && !session.clientToken.isNullOrBlank()) {
                if (!completion.isCompleted) {
                    completion.complete(session)
                }
            }
        }

        var webView: WebView? = null
        return try {
            withTimeoutOrNull(timeoutMs) {
                withContext(Dispatchers.Main) {
                    val wv = WebView(context.applicationContext)
                    webView = wv
                    runCatching {
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
                    }
                    wv.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        databaseEnabled = true
                        loadsImagesAutomatically = false
                        blockNetworkImage = true
                        mediaPlaybackRequiresUserGesture = true
                        cacheMode = WebSettings.LOAD_DEFAULT
                        userAgentString = FullStreamResolver.DEFAULT_BROWSER_USER_AGENT
                    }

                    val jsBridge = object {
                        @JavascriptInterface
                        fun onToken(accessToken: String?, clientToken: String?) {
                            accessToken?.trim()?.takeIf { it.length > 20 }?.let {
                                tokenRef.set(it)
                            }
                            clientToken?.trim()?.takeIf { it.length > 10 }?.let {
                                clientTokenRef.set(it)
                            }
                            checkReady()
                        }

                        @JavascriptInterface
                        fun onPathfinder(
                            endpointUrl: String?,
                            method: String?,
                            accessToken: String?,
                            clientToken: String?,
                            operationName: String?,
                            sha256Hash: String?,
                            variablesJson: String?,
                        ) {
                            accessToken?.trim()?.takeIf { it.length > 20 }?.let {
                                tokenRef.set(it)
                            }
                            clientToken?.trim()?.takeIf { it.length > 10 }?.let {
                                clientTokenRef.set(it)
                            }
                            val cleanEndpoint = endpointUrl?.substringBefore('?')?.trim()
                            val cleanOp = operationName?.trim()
                            val cleanHash = sha256Hash?.trim()
                            if (!cleanEndpoint.isNullOrBlank() &&
                                !cleanOp.isNullOrBlank() &&
                                !cleanHash.isNullOrBlank() &&
                                isPlaylistPathfinderOperation(cleanOp, variablesJson)
                            ) {
                                queryRef.set(
                                    SpotifyHarvestedPathfinderQuery(
                                        endpointUrl = cleanEndpoint,
                                        method = method?.uppercase()?.ifBlank { "POST" } ?: "POST",
                                        operationName = cleanOp,
                                        sha256Hash = cleanHash,
                                        templateVariablesJson = variablesJson?.takeIf { it.isNotBlank() },
                                    ),
                                )
                            }
                            checkReady()
                        }
                    }

                    wv.addJavascriptInterface(jsBridge, "SoundLapSpotifyBridge")
                    wv.webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            super.onPageStarted(view, url, favicon)
                            view?.evaluateJavascript(INJECTED_HOOK_JS, null)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            view?.evaluateJavascript(INJECTED_HOOK_JS, null)
                        }

                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): WebResourceResponse? {
                            val reqUrl = request?.url?.toString().orEmpty()
                            val lowerUrl = reqUrl.lowercase()

                            // Skip heavy media/fonts/images to keep headless session capture fast & low-bandwidth
                            if (lowerUrl.contains("i.scdn.co/") ||
                                lowerUrl.contains("mosaic.scdn.co/") ||
                                lowerUrl.contains("image-cdn") ||
                                lowerUrl.endsWith(".woff2") ||
                                lowerUrl.endsWith(".woff") ||
                                lowerUrl.endsWith(".png") ||
                                lowerUrl.endsWith(".jpg") ||
                                lowerUrl.endsWith(".webp") ||
                                lowerUrl.endsWith(".mp4")
                            ) {
                                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                            }

                            val headers = request?.requestHeaders
                            if (headers != null &&
                                (lowerUrl.contains("api-partner.spotify.com/pathfinder") ||
                                    lowerUrl.contains("api.spotify.com/v1/"))
                            ) {
                                var bearer: String? = null
                                var cToken: String? = null
                                for ((k, v) in headers) {
                                    when {
                                        k.equals("authorization", ignoreCase = true) &&
                                            v.startsWith("Bearer ", ignoreCase = true) -> {
                                            bearer = v.substring(7).trim()
                                        }
                                        k.equals("client-token", ignoreCase = true) && v.isNotBlank() -> {
                                            cToken = v.trim()
                                        }
                                    }
                                }
                                if (!bearer.isNullOrBlank()) tokenRef.set(bearer)
                                if (!cToken.isNullOrBlank()) clientTokenRef.set(cToken)

                                if (lowerUrl.contains("api-partner.spotify.com/pathfinder") &&
                                    request.method.equals("GET", ignoreCase = true)
                                ) {
                                    extractPathfinderQueryFromUrl(reqUrl)?.let { extracted ->
                                        if (isPlaylistPathfinderOperation(
                                                extracted.operationName,
                                                extracted.templateVariablesJson,
                                            )
                                        ) {
                                            queryRef.set(extracted)
                                        }
                                    }
                                }
                                checkReady()
                            }
                            return null
                        }
                    }

                    wv.loadUrl(playlistUrl)
                }

                // Grace fallback: if we captured Bearer + Client-Token (even before Pathfinder query fired),
                // give Spotify's SPA up to 2.5s more to emit its playlist GraphQL query, then return what we have.
                val graceWatcher = kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch {
                    val deadline = System.currentTimeMillis() + (timeoutMs - 1_200L).coerceAtLeast(3_000L)
                    var tokenSeenAt = 0L
                    while (!completion.isCompleted && System.currentTimeMillis() < deadline) {
                        val hasToken = !tokenRef.get().isNullOrBlank()
                        if (hasToken) {
                            if (tokenSeenAt == 0L) tokenSeenAt = System.currentTimeMillis()
                            val hasQuery = queryRef.get() != null
                            val hasClient = !clientTokenRef.get().isNullOrBlank()
                            if (hasQuery && hasClient) {
                                completion.complete(buildCurrentSession())
                                break
                            }
                            if (System.currentTimeMillis() - tokenSeenAt >= 4_500L) {
                                completion.complete(buildCurrentSession())
                                break
                            }
                        }
                        delay(200L)
                    }
                    if (!completion.isCompleted) {
                        completion.complete(buildCurrentSession())
                    }
                }
                try {
                    completion.await()
                } finally {
                    graceWatcher.cancel()
                }
            }?.also { harvested ->
                synchronized(cacheLock) {
                    cachedSession = harvested
                }
            }
        } catch (_: Throwable) {
            buildCurrentSession()
        } finally {
            withContext(Dispatchers.Main) {
                runCatching {
                    webView?.apply {
                        stopLoading()
                        removeJavascriptInterface("SoundLapSpotifyBridge")
                        webViewClient = WebViewClient()
                        loadUrl("about:blank")
                        clearHistory()
                        removeAllViews()
                        destroy()
                    }
                }
                webView = null
            }
        }
    }

    internal fun isPlaylistPathfinderOperation(operationName: String, variablesJson: String?): Boolean {
        val opLower = operationName.lowercase()
        if (opLower.contains("playlist")) return true
        val varsLower = variablesJson?.lowercase().orEmpty()
        return varsLower.contains("spotify:playlist:")
    }

    internal fun extractPathfinderQueryFromUrl(rawUrl: String): SpotifyHarvestedPathfinderQuery? {
        return runCatching {
            val uri = Uri.parse(rawUrl)
            val opName = uri.getQueryParameter("operationName")?.trim()?.takeIf { it.isNotBlank() }
                ?: return@runCatching null
            val vars = uri.getQueryParameter("variables")
            val extRaw = uri.getQueryParameter("extensions") ?: return@runCatching null
            val extObj = jsonParser.parseToJsonElement(extRaw).jsonObject
            val hash = (extObj["persistedQuery"] as? JsonObject)
                ?.get("sha256Hash")?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotBlank() } ?: return@runCatching null
            SpotifyHarvestedPathfinderQuery(
                endpointUrl = rawUrl.substringBefore('?'),
                method = "GET",
                operationName = opName,
                sha256Hash = hash,
                templateVariablesJson = vars,
            )
        }.getOrNull()
    }

    /**
     * Builds the JSON body for a `POST https://api-partner.spotify.com/pathfinder/v2/query` page request,
     * preserving any live template variables captured from Spotify's Web Player while overriding
     * `uri`, `offset`, and `limit`.
     */
    internal fun buildPathfinderPostBody(
        playlistId: String,
        operationName: String,
        sha256Hash: String,
        offset: Int,
        limit: Int,
        templateVariablesJson: String? = null,
    ): String {
        val templateObj = templateVariablesJson?.let { raw ->
            runCatching { jsonParser.parseToJsonElement(raw).jsonObject }.getOrNull()
        }
        val variablesObj = buildJsonObject {
            if (templateObj != null) {
                for ((k, v) in templateObj) {
                    if (k != "uri" && k != "offset" && k != "limit") {
                        put(k, v)
                    }
                }
            } else if (operationName == "fetchPlaylist") {
                put("enableWatchFeedEntrypoint", JsonPrimitive(false))
            }
            put("uri", JsonPrimitive("spotify:playlist:$playlistId"))
            put("offset", JsonPrimitive(offset))
            put("limit", JsonPrimitive(limit))
        }
        val rootObj = buildJsonObject {
            put("operationName", JsonPrimitive(operationName))
            put("variables", variablesObj)
            put(
                "extensions",
                buildJsonObject {
                    put(
                        "persistedQuery",
                        buildJsonObject {
                            put("version", JsonPrimitive(1))
                            put("sha256Hash", JsonPrimitive(sha256Hash))
                        },
                    )
                },
            )
        }
        return rootObj.toString()
    }

    /**
     * Parses a single Spotify Pathfinder v1/v2 GraphQL playlist page response into tracks and
     * pagination metadata (`totalCount`, `rawItemCount`).
     */
    internal fun parsePathfinderPlaylistPage(responseJson: String): PathfinderPlaylistPage? {
        val root = runCatching { jsonParser.parseToJsonElement(responseJson).jsonObject }.getOrNull()
            ?: return null
        val playlistV2 = (root["data"] as? JsonObject)?.get("playlistV2") as? JsonObject ?: return null
        val content = playlistV2["content"] as? JsonObject ?: return null
        val items = content["items"] as? JsonArray ?: return null

        val playlistTitle = playlistV2["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
        val imagesArr = (playlistV2["images"] as? JsonObject)?.get("items") as? JsonArray
        val playlistCover = (imagesArr?.firstOrNull() as? JsonObject)
            ?.get("sources")?.let { it as? JsonArray }
            ?.firstOrNull()?.let { (it as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull }
            ?.takeIf { it.startsWith("http") }
        val totalCount = content["totalCount"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()

        val tracks = ArrayList<ImportedTrackQuery>(items.size)
        for (el in items) {
            val itemObj = el as? JsonObject ?: continue
            val itemV2 = itemObj["itemV2"] as? JsonObject ?: continue
            val data = itemV2["data"] as? JsonObject ?: continue
            val trackTitle = data["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (trackTitle.isBlank()) continue

            val artistsItems = (data["artists"] as? JsonObject)?.get("items") as? JsonArray
            val artist = artistsItems?.mapNotNull { artistEl ->
                ((artistEl as? JsonObject)?.get("profile") as? JsonObject)
                    ?.get("name")?.jsonPrimitive?.contentOrNull?.trim()
            }?.joinToString(", ").orEmpty()

            val durMs = (data["trackDuration"] as? JsonObject)
                ?.get("totalMilliseconds")?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                ?: (data["duration"] as? JsonObject)
                    ?.get("totalMilliseconds")?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                ?: 180_000L

            val albumOfTrack = data["albumOfTrack"] as? JsonObject
            val albumTitle = albumOfTrack?.get("name")?.jsonPrimitive?.contentOrNull?.trim()
            val trackCover = ((albumOfTrack?.get("coverArt") as? JsonObject)?.get("sources") as? JsonArray)
                ?.firstOrNull()?.let { (it as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull }
                ?.takeIf { it.startsWith("http") }

            val contentRating = (data["contentRating"] as? JsonObject)
                ?.get("label")?.jsonPrimitive?.contentOrNull
            val explicitBool = data["explicit"]?.jsonPrimitive?.booleanOrNull == true
            val isExplicit = explicitBool || contentRating.equals("EXPLICIT", ignoreCase = true)

            tracks += ImportedTrackQuery(
                title = trackTitle,
                artist = artist,
                durationMs = durMs,
                albumTitle = albumTitle,
                coverArtUrl = trackCover,
                isExplicit = isExplicit,
            )
        }

        return PathfinderPlaylistPage(
            playlistTitle = playlistTitle,
            playlistCover = playlistCover,
            totalCount = totalCount,
            rawItemCount = items.size,
            tracks = tracks,
        )
    }

    private const val INJECTED_HOOK_JS = """
        (function() {
            if (window.__soundlapHookInstalled) return;
            window.__soundlapHookInstalled = true;

            function readHeader(headers, targetName) {
                if (!headers) return '';
                var lowerTarget = targetName.toLowerCase();
                try {
                    if (typeof headers.get === 'function') {
                        return headers.get(targetName) || headers.get(lowerTarget) || '';
                    }
                    if (Array.isArray(headers)) {
                        for (var i = 0; i < headers.length; i++) {
                            var pair = headers[i];
                            if (pair && pair.length >= 2 && String(pair[0]).toLowerCase() === lowerTarget) {
                                return String(pair[1]);
                            }
                        }
                        return '';
                    }
                    var keys = Object.keys(headers);
                    for (var k = 0; k < keys.length; k++) {
                        if (keys[k].toLowerCase() === lowerTarget) {
                            return String(headers[keys[k]]);
                        }
                    }
                } catch (e) {}
                return '';
            }

            function inspectCall(url, method, headers, bodyText) {
                try {
                    var u = String(url || '');
                    var auth = readHeader(headers, 'authorization');
                    var bearer = '';
                    if (auth && auth.toLowerCase().indexOf('bearer ') === 0) {
                        bearer = auth.substring(7).trim();
                    }
                    var clientToken = readHeader(headers, 'client-token');
                    if ((bearer || clientToken) && window.SoundLapSpotifyBridge) {
                        window.SoundLapSpotifyBridge.onToken(bearer, clientToken);
                    }
                    if (u.indexOf('api-partner.spotify.com/pathfinder') !== -1 && window.SoundLapSpotifyBridge) {
                        var opName = '';
                        var hash = '';
                        var varsJson = '';
                        if (bodyText && typeof bodyText === 'string') {
                            try {
                                var parsed = JSON.parse(bodyText);
                                opName = parsed.operationName || '';
                                if (parsed.extensions && parsed.extensions.persistedQuery && parsed.extensions.persistedQuery.sha256Hash) {
                                    hash = parsed.extensions.persistedQuery.sha256Hash;
                                }
                                if (parsed.variables) {
                                    varsJson = JSON.stringify(parsed.variables);
                                }
                            } catch (e) {}
                        } else if (u.indexOf('?') !== -1) {
                            try {
                                var parsedUrl = new URL(u);
                                opName = parsedUrl.searchParams.get('operationName') || '';
                                varsJson = parsedUrl.searchParams.get('variables') || '';
                                var extStr = parsedUrl.searchParams.get('extensions') || '';
                                if (extStr) {
                                    var extObj = JSON.parse(extStr);
                                    if (extObj && extObj.persistedQuery && extObj.persistedQuery.sha256Hash) {
                                        hash = extObj.persistedQuery.sha256Hash;
                                    }
                                }
                            } catch (e) {}
                        }
                        window.SoundLapSpotifyBridge.onPathfinder(u, method || 'POST', bearer, clientToken, opName, hash, varsJson);
                    }
                } catch (e) {}
            }

            if (typeof window.fetch === 'function') {
                var origFetch = window.fetch;
                window.fetch = function(input, init) {
                    try {
                        var reqUrl = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                        var reqMethod = (init && init.method) ? init.method : (input && input.method ? input.method : 'GET');
                        var reqHeaders = (init && init.headers) ? init.headers : (input && input.headers ? input.headers : null);
                        var reqBody = (init && typeof init.body === 'string') ? init.body : '';
                        inspectCall(reqUrl, reqMethod, reqHeaders, reqBody);
                    } catch (e) {}
                    var p = origFetch.apply(this, arguments);
                    try {
                        var urlStr = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                        if (urlStr.indexOf('/get_access_token') !== -1 || urlStr.indexOf('/api/token') !== -1) {
                            p.then(function(resp) {
                                try {
                                    resp.clone().text().then(function(txt) {
                                        try {
                                            var j = JSON.parse(txt);
                                            if (j && j.accessToken && window.SoundLapSpotifyBridge) {
                                                window.SoundLapSpotifyBridge.onToken(j.accessToken, '');
                                            }
                                        } catch (e) {}
                                    });
                                } catch (e) {}
                            });
                        }
                    } catch (e) {}
                    return p;
                };
            }

            if (window.XMLHttpRequest && window.XMLHttpRequest.prototype) {
                var origOpen = window.XMLHttpRequest.prototype.open;
                var origSetHeader = window.XMLHttpRequest.prototype.setRequestHeader;
                var origSend = window.XMLHttpRequest.prototype.send;
                window.XMLHttpRequest.prototype.open = function(method, url) {
                    this.__slMethod = method;
                    this.__slUrl = url;
                    this.__slHeaders = {};
                    return origOpen.apply(this, arguments);
                };
                window.XMLHttpRequest.prototype.setRequestHeader = function(name, value) {
                    if (this.__slHeaders) {
                        this.__slHeaders[String(name).toLowerCase()] = String(value);
                    }
                    return origSetHeader.apply(this, arguments);
                };
                window.XMLHttpRequest.prototype.send = function(body) {
                    try {
                        inspectCall(this.__slUrl, this.__slMethod, this.__slHeaders, typeof body === 'string' ? body : '');
                    } catch (e) {}
                    return origSend.apply(this, arguments);
                };
            }
        })();
    """
}
