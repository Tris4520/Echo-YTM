package dev.brahmkshatriya.echo.extension.ytm

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

internal data class YtmClientProfile(
    val clientName: String,
    val clientVersion: String,
    val clientId: String,
    val userAgent: String,
    val osName: String? = null,
    val osVersion: String? = null,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val androidSdkVersion: String? = null,
    val platform: String? = null,
    val includeUserAgentInContext: Boolean = false,
    val loginSupported: Boolean = false,
)

internal object YtmClients {
    const val ORIGIN = "https://music.youtube.com"
    const val REFERER = "https://music.youtube.com/"
    const val USER_AGENT_WEB =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

    // Matched to MetrolistGroup/innertubex
    val WEB_REMIX = YtmClientProfile(
        clientName = "WEB_REMIX",
        clientVersion = "1.20260707.12.00",
        clientId = "67",
        userAgent = USER_AGENT_WEB,
        loginSupported = true,
    )

    // Only the iOS Music client receives time-synced lyrics (timedLyricsModel)
    val IOS_MUSIC = YtmClientProfile(
        clientName = "IOS_MUSIC",
        clientVersion = "7.27.0",
        clientId = "26",
        userAgent = "com.google.ios.youtubemusic/7.27.0 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)",
        osName = "iPhone",
        osVersion = "18.1.0.22B83",
        deviceMake = "Apple",
        deviceModel = "iPhone16,2",
        platform = "MOBILE",
    )

    val VISIONOS = YtmClientProfile(
        clientName = "VISIONOS",
        clientVersion = "1.02",
        clientId = "101",
        userAgent =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 " +
                "(KHTML, like Gecko) Version/26.0 Safari/605.1.15",
        osName = "visionOS",
        osVersion = "26.5.23O471",
        deviceMake = "Apple",
        deviceModel = "RealityDevice17,1",
    )

    val ANDROID_VR_1_65_10 = YtmClientProfile(
        clientName = "ANDROID_VR",
        clientVersion = "1.65.10",
        clientId = "28",
        userAgent =
            "com.google.android.apps.youtube.vr.oculus/1.65.10 " +
                "(Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
        osName = "Android",
        osVersion = "12L",
        deviceMake = "Oculus",
        deviceModel = "Quest 3",
        androidSdkVersion = "32",
        includeUserAgentInContext = true,
    )

    val ANDROID_VR_1_61_48 = YtmClientProfile(
        clientName = "ANDROID_VR",
        clientVersion = "1.61.48",
        clientId = "28",
        userAgent =
            "com.google.android.apps.youtube.vr.oculus/1.61.48 " +
                "(Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1; Cronet/132.0.6808.3)",
        osName = "Android",
        osVersion = "12",
        deviceMake = "Oculus",
        deviceModel = "Quest 3",
        androidSdkVersion = "32",
        includeUserAgentInContext = true,
    )

    val PLAYER_FALLBACKS: List<YtmClientProfile> = listOf(
        VISIONOS,
        ANDROID_VR_1_65_10,
        ANDROID_VR_1_61_48,
    )
}

internal class InnerTubeClient(
    private val http: HttpClient,
) {
    private val json = Json { ignoreUnknownKeys = true }
    var visitorData: String? = null
    var cookie: String? = null
        set(value) {
            field = value?.trim()?.takeIf { it.isNotBlank() }
            sapisid = resolveSapisid(field)
        }
    private var sapisid: String? = null
    var authUser: String = "0"
    var gl: String = "US"
    var hl: String = "en"

    val isAuthenticated: Boolean
        get() = !cookie.isNullOrBlank() && !sapisid.isNullOrBlank()

    private fun resolveSapisid(rawCookie: String?): String? {
        if (rawCookie.isNullOrBlank()) return null
        val map = linkedMapOf<String, String>()
        for (part in rawCookie.split(";")) {
            val idx = part.indexOf('=')
            if (idx <= 0) continue
            val k = part.substring(0, idx).trim()
            val v = part.substring(idx + 1).trim()
            if (k.isNotEmpty() && v.isNotEmpty()) map[k] = v
        }
        return map["SAPISID"]?.takeIf { it.isNotBlank() }
            ?: map["__Secure-3PAPISID"]?.takeIf { it.isNotBlank() }
            ?: map["__Secure-1PAPISID"]?.takeIf { it.isNotBlank() }
    }

    @OptIn(ExperimentalTime::class)
    private fun sapisidAuthHeader(origin: String): String? {
        val sap = sapisid ?: return null
        val ts = Clock.System.now().epochSeconds
        val hash = Sha1.hex("$ts $sap $origin")
        return "SAPISIDHASH ${ts}_$hash"
    }

    private fun buildContext(profile: YtmClientProfile): JsonObject = buildJsonObject {
        putJsonObject("client") {
            put("clientName", profile.clientName)
            put("clientVersion", profile.clientVersion)
            put("gl", gl)
            put("hl", hl)
            if (profile.includeUserAgentInContext) put("userAgent", profile.userAgent)
            profile.osName?.let { put("osName", it) }
            profile.osVersion?.let { put("osVersion", it) }
            profile.deviceMake?.let { put("deviceMake", it) }
            profile.deviceModel?.let { put("deviceModel", it) }
            profile.androidSdkVersion?.let { put("androidSdkVersion", it) }
            profile.platform?.let { put("platform", it) }
            visitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
        }
    }

    private suspend fun post(
        endpoint: String,
        body: JsonObject,
        profile: YtmClientProfile = YtmClients.WEB_REMIX,
        ctoken: String? = null,
    ): JsonObject {
        val url = buildString {
            append("https://music.youtube.com/youtubei/v1/")
            append(endpoint)
            append("?prettyPrint=false")
            if (!ctoken.isNullOrBlank()) {
                append("&ctoken=")
                append(encodeQueryComponent(ctoken))
                append("&continuation=")
                append(encodeQueryComponent(ctoken))
                append("&type=next")
            }
        }
        val responseText = http.post(url) {
            contentType(ContentType.Application.Json)
            header("User-Agent", profile.userAgent)
            header("Origin", YtmClients.ORIGIN)
            header("Referer", YtmClients.REFERER)
            header("X-YouTube-Client-Name", profile.clientId)
            header("X-YouTube-Client-Version", profile.clientVersion)
            if (profile.loginSupported && !cookie.isNullOrBlank()) {
                header("Cookie", cookie!!)
                header("X-Origin", YtmClients.ORIGIN)
                header("X-Goog-AuthUser", authUser)
                sapisidAuthHeader(YtmClients.ORIGIN)?.let {
                    header("Authorization", it)
                }
            }
            visitorData?.takeIf { it.isNotBlank() }?.let {
                header("X-Goog-Visitor-Id", it)
            }
            setBody(json.encodeToString(JsonObject.serializer(), body))
        }.bodyAsText()

        val root = json.parseToJsonElement(responseText).jsonObject
        if (visitorData.isNullOrBlank()) {
            root.obj("responseContext")?.str("visitorData")?.takeIf { it.isNotBlank() }?.let {
                visitorData = it
            }
        }
        return root
    }

    suspend fun browse(
        browseId: String? = null,
        params: String? = null,
        continuation: String? = null,
        profile: YtmClientProfile = YtmClients.WEB_REMIX,
    ): JsonObject {
        val body = buildJsonObject {
            put("context", buildContext(profile))
            if (!browseId.isNullOrBlank()) put("browseId", browseId)
            if (!params.isNullOrBlank()) put("params", params)
            if (!continuation.isNullOrBlank()) put("continuation", continuation)
        }
        return post("browse", body, profile = profile, ctoken = continuation)
    }

    suspend fun accountMenu(): JsonObject {
        val body = buildJsonObject {
            put("context", buildContext(YtmClients.WEB_REMIX))
            put("deviceTheme", "DEVICE_THEME_SELECTED")
            put("userInterfaceTheme", "USER_INTERFACE_THEME_DARK")
        }
        return post("account/account_menu", body, profile = YtmClients.WEB_REMIX)
    }

    suspend fun search(
        query: String? = null,
        params: String? = null,
        continuation: String? = null,
    ): JsonObject {
        val body = buildJsonObject {
            put("context", buildContext(YtmClients.WEB_REMIX))
            if (!query.isNullOrBlank()) put("query", query)
            if (!params.isNullOrBlank()) put("params", params)
            if (!continuation.isNullOrBlank()) put("continuation", continuation)
        }
        return post("search", body, ctoken = continuation)
    }

    suspend fun searchSuggestions(input: String): JsonObject {
        val body = buildJsonObject {
            put("context", buildContext(YtmClients.WEB_REMIX))
            put("input", input)
        }
        return post("music/get_search_suggestions", body)
    }

    suspend fun next(
        videoId: String? = null,
        playlistId: String? = null,
        params: String? = null,
        continuation: String? = null,
    ): JsonObject {
        val body = buildJsonObject {
            put("context", buildContext(YtmClients.WEB_REMIX))
            if (!videoId.isNullOrBlank()) put("videoId", videoId)
            if (!playlistId.isNullOrBlank()) put("playlistId", playlistId)
            if (!params.isNullOrBlank()) put("params", params)
            if (!continuation.isNullOrBlank()) put("continuation", continuation)
            put("isAudioOnly", true)
        }
        return post("next", body, ctoken = continuation)
    }

    suspend fun player(
        videoId: String,
        profile: YtmClientProfile,
    ): JsonObject {
        val body = buildJsonObject {
            put("context", buildContext(profile))
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }
        return post("player", body, profile = profile)
    }

    suspend fun resolveMediaFormats(videoId: String): YtmResolvedMedia? {
        var lastResponse: JsonObject? = null
        for (profile in YtmClients.PLAYER_FALLBACKS) {
            val res = runCatching { player(videoId, profile) }.getOrNull() ?: continue
            lastResponse = res
            val status = res.obj("playabilityStatus")?.str("status")
            if (status != "OK") continue
            val audio = YtmParsers.extractAudioFormats(res, profile.userAgent)
            val video = YtmParsers.extractVideoFormats(res, profile.userAgent)
            if (audio.isNotEmpty() || video.isNotEmpty()) {
                return YtmResolvedMedia(res, audio, video)
            }
        }
        return lastResponse?.let { YtmResolvedMedia(it, emptyList(), emptyList()) }
    }

    private fun encodeQueryComponent(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val c = byte.toInt() and 0xFF
            if (c in 'A'.code..'Z'.code ||
                c in 'a'.code..'z'.code ||
                c in '0'.code..'9'.code ||
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            ) {
                append(c.toChar())
            } else {
                append('%')
                append("0123456789ABCDEF"[c ushr 4])
                append("0123456789ABCDEF"[c and 0x0F])
            }
        }
    }
}

internal data class YtmAudioFormat(
    val itag: Int,
    val url: String,
    val mimeType: String,
    val bitrate: Int,
    val sampleRate: Int?,
    val contentLength: Long?,
    val userAgent: String,
)

internal data class YtmVideoFormat(
    val itag: Int,
    val url: String,
    val mimeType: String,
    val bitrate: Int,
    val width: Int,
    val height: Int,
    val qualityLabel: String?,
    val isMuxed: Boolean,
    val userAgent: String,
)

internal data class YtmResolvedMedia(
    val playerRoot: JsonObject,
    val audioFormats: List<YtmAudioFormat>,
    val videoFormats: List<YtmVideoFormat>,
)

// Safe JsonElement navigation helpers
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.int(key: String): Int? = str(key)?.toIntOrNull()
internal fun JsonObject.lng(key: String): Long? = str(key)?.toLongOrNull()
internal fun JsonElement.asObj(): JsonObject? = this as? JsonObject
internal fun JsonElement.asArr(): JsonArray? = this as? JsonArray
