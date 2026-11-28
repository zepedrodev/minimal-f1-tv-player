package app.minimalf1.tvplayer

import android.util.Base64
import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class CatalogRow(
    val title: String,
    val id: String,
    val kind: Kind,
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val series: String? = null,
    val zone: String? = null,
    val label: String? = null,
    val airing: Boolean = false,
    val replay: Boolean = false,
    val withheld: Boolean = false,
) {
    fun onAir(now: Long = System.currentTimeMillis()): Boolean {
        if (kind == Kind.EVENT || kind == Kind.SEASON) return airing
        if (kind != Kind.SESSION && kind != Kind.CHANNEL && kind != Kind.LIVE) return false
        if (startMs > now) return false
        if (endMs > 0L && now > endMs) return false
        if (startMs > 0L && endMs > 0L) return true
        return airing
    }

    /** A replay, or a session whose live window is open. Future and unreleased rows are not. */
    fun watchable(now: Long = System.currentTimeMillis()): Boolean {
        if (kind != Kind.SESSION && kind != Kind.CHANNEL && kind != Kind.LIVE) return true
        if (replay) return true
        if (withheld) return false
        if (startMs > 0L && startMs > now) return false
        if (airing && endMs > 0L && now > endMs) return false
        return true
    }

    enum class Kind { LIVE, SEASON, EVENT, SESSION, CHANNEL, SEPARATOR, MORE, FILTER }
}

class SessionExpired(message: String) : IllegalStateException(message)

data class Playable(
    val url: String,
    val licenseUrl: String?,
    val entitlement: String?,
)

class F1Client(private val ascendon: String) {
    private val http = OkHttpClient.Builder()
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    private var entitlement: String? = null
    private var locationEntitlement: String? = null
    private var groupId: String? = null
    private var playVersion = "3.0"
    private var videoVersion = "4.0"

    fun prepare() {
        val config = getJson("$BASE/config")
        config.obj("apiConfig")?.string("playAPIVersion")?.let { playVersion = it }
        config.obj("apiConfig")?.string("videoAPIVersion")?.let { videoVersion = it }
        val ent = getJson(
            "$BASE/2.0/R/$LANG/$PLATFORM/ALL/USER/ENTITLEMENT",
            mapOf("ascendontoken" to ascendon),
            sessionCheck = true,
        )
        entitlement = ent.obj("resultObj")?.string("entitlementToken")
            ?: throw IllegalStateException("F1 did not return an entitlement")
        val location = getJson(
            "$BASE/1.0/R/$LANG/$PLATFORM/ALL/USER/LOCATION",
            mapOf("entitlementtoken" to entitlement!!),
            sessionCheck = true,
        )
        val place = location.obj("resultObj")?.arr("userLocation")?.optJSONObject(0)
            ?: throw IllegalStateException("F1 did not return a location")
        locationEntitlement = place.string("entitlement")
        groupId = place.opt("groupId")?.toString()
    }

    fun liveNow(): List<CatalogRow> {
        val loc = locationEntitlement ?: return emptyList()
        val group = groupId ?: return emptyList()
        val json = getJson("$BASE/1.0/R/$LANG/$PLATFORM/ALL/EVENTS/LIVENOW/$loc/$group", authHeaders())
        return rowsFromContainers(json, CatalogRow.Kind.SESSION)
    }

    fun meetings(season: String): List<CatalogRow> {
        val loc = locationEntitlement ?: return emptyList()
        val group = groupId ?: return emptyList()
        val url = "$BASE/2.0/R/$LANG/$PLATFORM/ALL/PAGE/SEARCH/VOD/$loc/$group" +
            "?filter_season=$season&filter_objectSubtype=Meeting&orderBy=meeting_End_Date&sortOrder=desc&maxResults=100"
        val json = getJson(url, authHeaders())
        val containers = json.obj("resultObj")?.arr("containers") ?: return emptyList()
        return (0 until containers.length()).mapNotNull { index ->
            val item = containers.optJSONObject(index) ?: return@mapNotNull null
            val page = item.arr("actions")?.let { actions ->
                (0 until actions.length()).firstNotNullOfOrNull { action ->
                    actions.optJSONObject(action)?.string("uri")?.takeIf { it.contains("/PAGE/") }
                }
            }
            val id = page ?: item.obj("metadata")?.string("contentId") ?: return@mapNotNull null
            val title = item.obj("metadata")?.string("title")
                ?: item.obj("metadata")?.string("titleBrief")
                ?: "Event"
            val props = item.arr("properties")?.optJSONObject(0)
            val start = props?.optLong("meeting_Start_Date", 0L) ?: 0L
            val end = props?.optLong("meeting_End_Date", 0L) ?: 0L
            CatalogRow(title, id, CatalogRow.Kind.EVENT, start, end)
        }
    }

    fun sessions(contentId: String): List<CatalogRow> {
        val json = if (contentId.startsWith("/")) {
            getJson("$BASE$contentId", authHeaders())
        } else {
            contentVideo(contentId)
        }
        val rows = videos(json).sortedBy { it.first }.map { it.second }
        val zone = rows.firstNotNullOfOrNull { it.zone }
        return if (zone == null) rows else rows.map { if (it.zone == null) it.copy(zone = zone) else it }
    }

    fun channels(contentId: String): List<CatalogRow> {
        val json = contentVideo(contentId)
        val container = json.obj("resultObj")?.arr("containers")?.optJSONObject(0)
        val metadata = container?.obj("metadata")
        val rows = mutableListOf(CatalogRow("Main feed", contentId, CatalogRow.Kind.CHANNEL))
        val extra = metadata?.arr("additionalStreams") ?: return rows
        for (i in 0 until extra.length()) {
            val stream = extra.optJSONObject(i) ?: continue
            val channelId = stream.string("channelId") ?: stream.string("identifier") ?: continue
            val driver = listOf(stream.string("driverFirstName"), stream.string("driverLastName"))
                .filterNotNull()
                .joinToString(" ")
            val title = stream.string("title") ?: driver.ifBlank { "Channel $channelId" }
            rows += CatalogRow(title, "$contentId|$channelId", CatalogRow.Kind.CHANNEL)
        }
        return rows
    }

    fun play(contentId: String, channelId: String?): Playable {
        val params = buildString {
            append("contentId=").append(URLEncoder.encode(contentId, Charsets.UTF_8.name()))
            append("&player=player_bm")
            if (!channelId.isNullOrBlank()) {
                append("&channelId=").append(URLEncoder.encode(channelId, Charsets.UTF_8.name()))
            }
        }
        val json = getJson(
            "$BASE/$playVersion/R/$LANG/WEB_DASH/ALL/CONTENT/PLAY?$params",
            mapOf(
                "ascendontoken" to ascendon,
                "entitlementtoken" to (entitlement ?: ""),
                "x-f1-device-info" to DEVICE_INFO,
            ),
        )
        val streamType = json.obj("resultObj")?.string("streamType").orEmpty()
        if (streamType.contains("tiled", true) || streamType.contains("multiview", true)) {
            throw IllegalStateException("This session only offers the tiled multiview feed.")
        }
        val direct = json.obj("resultObj")?.string("url")
        val urls = if (direct != null) listOf(direct) else collectUrls(json)
        val plain = urls.firstOrNull { url ->
            val lower = url.lowercase()
            !lower.contains("multiview") && !lower.contains("tiled")
        }
        val chosen = plain ?: if (urls.any { it.contains("multiview", true) || it.contains("tiled", true) }) {
            throw IllegalStateException("This session only offers the tiled multiview feed.")
        } else {
            urls.firstOrNull()
        } ?: throw IllegalStateException("F1 did not return a playable stream.")
        val manifest = inspectManifest(chosen)
        val license = findString(json, setOf("laURL", "licenseUrl", "laUrl", "licenseURL")) ?: manifest.license
        if (license.isNullOrBlank() && manifest.encrypted) {
            throw IllegalStateException("F1 did not return a license address.")
        }
        val safeLicense = license?.takeIf { isTrustedLicenseUrl(it) }
        if (!license.isNullOrBlank() && safeLicense == null) {
            throw IllegalStateException("F1 returned an untrusted license address.")
        }
        return Playable(url = chosen, licenseUrl = safeLicense, entitlement = entitlement)
    }

    private fun videos(json: JSONObject): List<Pair<Long, CatalogRow>> {
        val root = json.obj("resultObj")?.arr("containers") ?: return emptyList()
        val found = mutableListOf<Triple<Long, CatalogRow, Int?>>()
        for (index in 0 until root.length()) {
            root.optJSONObject(index)?.let { walkVideos(it, found, 0, meetingKeys(root)) }
        }
        val season = meetingSeason(root) ?: found.mapNotNull { it.third }.maxOrNull()
        val sameSeason = found.filter { entry ->
            val itemSeason = entry.third
            val titleSeason = titleYear(entry.second.title)
            when {
                season != null && itemSeason != null && itemSeason != season -> false
                season != null && titleSeason != null && titleSeason != season -> false
                else -> true
            }
        }
        return sameSeason.distinctBy { it.second.id }.map { it.first to it.second }
    }

    private fun meetingKeys(root: JSONArray): Set<String> {
        val keys = mutableSetOf<String>()
        walkMeeting(root) { meta, _ ->
            val kind = meta.string("contentSubtype")
            val type = meta.string("contentType")
            if (kind == "MEETING" || type == "BUNDLE") {
                meta.obj("emfAttributes")?.string("MeetingKey")?.let { keys += it }
            }
        }
        return keys
    }

    private fun meetingSeason(root: JSONArray): Int? {
        var season: Int? = null
        walkMeeting(root) { meta, item ->
            val kind = meta.string("contentSubtype")
            val type = meta.string("contentType")
            if (season == null && (kind == "MEETING" || type == "BUNDLE")) {
                season = seasonOf(meta, item)
            }
        }
        return season
    }

    private fun walkMeeting(root: JSONArray, visit: (JSONObject, JSONObject) -> Unit) {
        fun walk(item: JSONObject, depth: Int) {
            if (depth > 5) return
            item.obj("metadata")?.let { visit(it, item) }
            val inline = item.obj("retrieveItems")?.obj("resultObj")?.arr("containers")
            if (inline != null) {
                for (index in 0 until inline.length()) inline.optJSONObject(index)?.let { walk(it, depth + 1) }
            }
            val children = item.arr("containers")
            if (children != null) {
                for (index in 0 until children.length()) children.optJSONObject(index)?.let { walk(it, depth + 1) }
            }
        }
        for (index in 0 until root.length()) root.optJSONObject(index)?.let { walk(it, 0) }
    }

    private fun titleYear(title: String): Int? =
        Regex("""\b(20\d{2})\b""").find(title)?.groupValues?.get(1)?.toIntOrNull()

    private fun walkVideos(
        item: JSONObject,
        into: MutableList<Triple<Long, CatalogRow, Int?>>,
        depth: Int,
        meetingKeys: Set<String>,
    ) {
        if (depth > 6) return
        val meta = item.obj("metadata")
        if (meta?.string("contentType") == "VIDEO" && isSession(meta)) {
            val key = meta.obj("emfAttributes")?.string("MeetingKey")
            val sameMeeting = meetingKeys.isEmpty() || key == null || key in meetingKeys
            val id = meta.string("contentId")
            if (id != null && sameMeeting) {
                val title = meta.string("title") ?: meta.string("titleBrief") ?: "Session"
                val start = sessionStart(item, meta)
                val order = if (start > 0L) start else sessionIndex(item)
                val subtype = meta.string("contentSubtype")?.uppercase().orEmpty()
                into += Triple(
                    order,
                    CatalogRow(
                        title = title,
                        id = id,
                        kind = CatalogRow.Kind.SESSION,
                        startMs = start,
                        endMs = sessionEnd(item, meta),
                        series = seriesOf(item, meta),
                        zone = zoneOf(meta),
                        airing = subtype == "LIVE",
                        replay = subtype == "REPLAY",
                        withheld = withheld(meta, subtype),
                    ),
                    seasonOf(meta, item),
                )
            }
        }
        val retrieve = item.obj("retrieveItems")
        val inline = retrieve?.obj("resultObj")?.arr("containers")
        if (inline != null) {
            for (index in 0 until inline.length()) {
                inline.optJSONObject(index)?.let { walkVideos(it, into, depth + 1, meetingKeys) }
            }
        } else if (depth < 3) {
            val uri = retrieve?.string("uri")
            val safeUrl = resolveApiUrl(uri)
            if (safeUrl != null) {
                val fetched = getJson(safeUrl, authHeaders())
                videos(fetched).forEach { (order, row) -> into += Triple(order, row, null) }
            }
        }
        val children = item.arr("containers")
        if (children != null) {
            for (index in 0 until children.length()) {
                children.optJSONObject(index)?.let { walkVideos(it, into, depth + 1, meetingKeys) }
            }
        }
        val events = item.arr("events")
        if (events != null) {
            for (index in 0 until events.length()) {
                events.optJSONObject(index)?.let { walkVideos(it, into, depth + 1, meetingKeys) }
            }
        }
    }

    private fun seasonOf(meta: JSONObject, item: JSONObject): Int? {
        return seasonNumber(meta.opt("season"))
            ?: seasonNumber(item.arr("properties")?.optJSONObject(0)?.opt("season"))
    }

    private fun seasonNumber(raw: Any?): Int? = when (raw) {
        is Number -> raw.toInt()
        is String -> raw.toIntOrNull()
        else -> null
    }

    private fun withheld(meta: JSONObject, subtype: String): Boolean {
        if (subtype in UNAVAILABLE_SUBTYPES) return true
        val attributes = meta.obj("emfAttributes") ?: return false
        val status = listOf("SessionStatus", "Session_Status", "ContentStatus", "Content_Status", "PlaybackStatus")
            .firstNotNullOfOrNull { attributes.string(it) }
            ?.uppercase()
            .orEmpty()
        return status in UNAVAILABLE_SUBTYPES
    }

    private fun isSession(meta: JSONObject): Boolean {
        val subtype = meta.string("contentSubtype")?.uppercase().orEmpty()
        if (subtype == "HIGHLIGHTS" || subtype == "SHOW" || subtype == "DOCUMENTARY" || subtype == "FEATURE") {
            return false
        }
        val sessionKey = meta.obj("emfAttributes")?.string("MeetingSessionKey")
        return subtype == "REPLAY" || subtype == "LIVE" || !sessionKey.isNullOrBlank()
    }

    private fun sessionStart(item: JSONObject, meta: JSONObject): Long {
        val attributes = meta.obj("emfAttributes")
        val props = item.arr("properties")?.optJSONObject(0)
        val keys = listOf("sessionStartDate", "sessionStartTime", "startDate", "startTime")
        for (key in keys) {
            val value = epochMillis(attributes?.opt(key)).takeIf { it > 0L }
                ?: epochMillis(props?.opt(key)).takeIf { it > 0L }
            if (value != null) return value
        }
        return 0L
    }

    private fun sessionEnd(item: JSONObject, meta: JSONObject): Long {
        val attributes = meta.obj("emfAttributes")
        val props = item.arr("properties")?.optJSONObject(0)
        val keys = listOf("sessionEndDate", "sessionEndTime", "endDate", "endTime")
        for (key in keys) {
            val value = epochMillis(attributes?.opt(key)).takeIf { it > 0L }
                ?: epochMillis(props?.opt(key)).takeIf { it > 0L }
            if (value != null) return value
        }
        return 0L
    }

    private fun sessionIndex(item: JSONObject): Long {
        val index = item.arr("properties")?.optJSONObject(0)?.optLong("session_index", 0L) ?: 0L
        return if (index in 1..99) index else Long.MAX_VALUE
    }

    private fun epochMillis(value: Any?): Long {
        if (value is String && value.contains("-")) {
            val parsed = runCatching { java.time.Instant.parse(value).toEpochMilli() }.getOrDefault(0L)
            if (parsed > 0L) return parsed
        }
        val raw = when (value) {
            is Number -> value.toLong()
            is String -> value.toLongOrNull() ?: 0L
            else -> 0L
        }
        if (raw <= 0L) return 0L
        return if (raw < 10_000_000_000L) raw * 1000 else raw
    }

    private fun seriesOf(item: JSONObject, meta: JSONObject): String {
        val raw = meta.obj("emfAttributes")?.string("Series")
            ?: item.arr("properties")?.optJSONObject(0)?.string("series")
            ?: ""
        val title = meta.string("title").orEmpty()
        val text = (raw.ifBlank { title }).lowercase()
        return when {
            "academy" in text -> "F1 Academy"
            "formula 3" in text || text.contains(Regex("""\bf3\b""")) -> "F3"
            "formula 2" in text || text.contains(Regex("""\bf2\b""")) -> "F2"
            "porsche" in text -> "Porsche"
            "formula 1" in text || text.contains(Regex("""\bf1\b""")) -> "F1"
            raw.isNotBlank() -> raw
            else -> "Other"
        }
    }

    private fun zoneOf(meta: JSONObject): String? {
        val attributes = meta.obj("emfAttributes") ?: return null
        explicitZone(attributes)?.let { return it }
        val names = listOf(
            "Circuit_Short_Name",
            "Circuit_Official_Name",
            "Circuit_Location",
            "Meeting_Location",
            "Meeting_Country_Name",
            "Global_Meeting_Country_Name",
            "Meeting_Name",
            "Global_Meeting_Name",
        ).mapNotNull { attributes.string(it) }.joinToString(" ").lowercase()
        return RACE_ZONES.firstOrNull { (words, _) -> words.any { placeMatches(names, it) } }?.second
    }

    private fun placeMatches(names: String, word: String): Boolean {
        if (word.any { !it.isLetterOrDigit() }) return word in names
        return word in names.split(Regex("""[^a-z0-9]+"""))
    }

    private fun explicitZone(attributes: JSONObject): String? {
        val keys = attributes.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!key.contains("zone", true) && !key.contains("gmt", true) && !key.contains("offset", true)) continue
            val raw = attributes.optString(key).trim()
            if (raw.isBlank()) continue
            runCatching { java.time.ZoneId.of(raw).id }.getOrNull()?.let { return it }
            val offset = raw.removePrefix("GMT").removePrefix("UTC").trim()
            if (offset.matches(Regex("""[+-]\d{2}:\d{2}"""))) {
                return runCatching { java.time.ZoneOffset.of(offset).id }.getOrNull()
            }
        }
        return null
    }

    private data class ManifestInfo(val license: String?, val encrypted: Boolean)

    private fun inspectManifest(url: String): ManifestInfo {
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        val text = http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return ManifestInfo(null, true)
            response.body?.string().orEmpty()
        }
        val explicit = listOf(
            Regex("""(?i)(?:licenseUrl|laurl)\s*=\s*["'](https://[^"']+)["']"""),
            Regex("""(?i)<(?:[A-Za-z0-9]+:)?laurl[^>]*>(https://[^<]+)</"""),
        )
        val license = explicit.firstNotNullOfOrNull { pattern -> pattern.find(text)?.groupValues?.get(1) }
            ?: Regex("""https://[^"'\\s<>]*(?:widevine|/license)[^"'\\s<>]*""").find(text)?.value
        val encrypted = text.contains("ContentProtection") || text.contains("EXT-X-KEY") || text.contains("widevine", true)
        return ManifestInfo(license, encrypted)
    }

    private fun contentVideo(contentId: String): JSONObject {
        val loc = locationEntitlement ?: throw IllegalStateException("Location is missing")
        val group = groupId ?: throw IllegalStateException("Location is missing")
        return getJson(
            "$BASE/$videoVersion/R/$LANG/$PLATFORM/ALL/CONTENT/VIDEO/$contentId/$loc/$group",
            authHeaders(),
        )
    }

    private fun authHeaders(): Map<String, String> {
        val token = entitlement ?: return emptyMap()
        return mapOf("entitlementtoken" to token)
    }

    private fun getJson(
        url: String,
        headers: Map<String, String> = emptyMap(),
        sessionCheck: Boolean = headers.isNotEmpty(),
    ): JSONObject {
        val builder = Request.Builder().url(url).header("User-Agent", USER_AGENT)
        headers.forEach { (key, value) -> builder.header(key, value) }
        http.newCall(builder.build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = runCatching { JSONObject(body).optString("message") }.getOrDefault("").take(120)
                Log.w(TAG, "HTTP ${response.code} ${response.request.url.encodedPath}")
                if (sessionCheck && (response.code == 401 || response.code == 403)) {
                    throw SessionExpired("The F1 session expired. Sign in again.")
                }
                val reason = detail.ifBlank { "F1 HTTP ${response.code}" }
                throw IllegalStateException(reason)
            }
            return JSONObject(body)
        }
    }

    private fun rowsFromContainers(json: JSONObject, kind: CatalogRow.Kind): List<CatalogRow> {
        val containers = json.obj("resultObj")?.arr("containers") ?: return emptyList()
        return (0 until containers.length()).mapNotNull { index ->
            val item = containers.optJSONObject(index) ?: return@mapNotNull null
            val id = item.id() ?: return@mapNotNull null
            val title = item.obj("metadata")?.string("title") ?: "Item"
            CatalogRow(title, id, kind)
        }
    }

    companion object {
        private const val BASE = "https://f1tv.formula1.com"
        private const val LANG = "ENG"
        private const val PLATFORM = "BIG_SCREEN_DASH"
        private const val USER_AGENT = "F1Player/1.0 (Android TV)"
        private const val DEVICE_INFO =
            "device=web;screen=browser;os=android;browser=android;browserVersion=9;osVersion=9;appVersion=1.0;playerVersion=1.8.0;p=false"
        private const val TAG = "F1Client"
        private val UNAVAILABLE_SUBTYPES = setOf(
            "UPCOMING",
            "PRELIVE",
            "PRE-LIVE",
            "PRE_LIVE",
            "SCHEDULED",
            "DELAYED",
            "EMBARGOED",
            "UNAVAILABLE",
            "NOT_AVAILABLE",
            "NOT AVAILABLE",
        )
        private val RACE_ZONES = listOf(
            listOf("lusail", "losail", "qatar") to "Asia/Qatar",
            listOf("yas marina", "abu dhabi") to "Asia/Dubai",
            listOf("las vegas") to "America/Los_Angeles",
            listOf("interlagos", "são paulo", "sao paulo") to "America/Sao_Paulo",
            listOf("mexico", "rodríguez", "rodriguez") to "America/Mexico_City",
            listOf("cota", "austin", "americas") to "America/Chicago",
            listOf("marina bay", "singapore") to "Asia/Singapore",
            listOf("baku", "azerbaijan") to "Asia/Baku",
            listOf("monza", "imola") to "Europe/Rome",
            listOf("zandvoort") to "Europe/Amsterdam",
            listOf("hungar", "budapest") to "Europe/Budapest",
            listOf("spa-francorchamps", "spa") to "Europe/Brussels",
            listOf("silverstone") to "Europe/London",
            listOf("spielberg", "red bull ring", "austria") to "Europe/Vienna",
            listOf("catalunya", "barcelona", "madrid", "spain") to "Europe/Madrid",
            listOf("montreal", "villeneuve", "canada") to "America/Toronto",
            listOf("miami") to "America/New_York",
            listOf("jeddah", "saudi") to "Asia/Riyadh",
            listOf("sakhir", "bahrain") to "Asia/Bahrain",
            listOf("suzuka", "japan") to "Asia/Tokyo",
            listOf("shanghai", "china") to "Asia/Shanghai",
            listOf("albert park", "melbourne", "australia") to "Australia/Melbourne",
        )
        private val JWT = Regex("""eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}""")

        fun extractSubscription(blob: String): String? {
            val nowSec = System.currentTimeMillis() / 1000L
            val tokens = JWT.findAll(blob).map { it.value }.distinct()
            val subscription = tokens.mapNotNull { token ->
                val payload = jwtPayload(token) ?: return@mapNotNull null
                if (!payload.has("SubscriberId") || payload.optString("iss") == "F1TV") return@mapNotNull null
                val exp = payload.optLong("exp")
                if (exp in 1 until nowSec) return@mapNotNull null
                token to exp
            }
            return subscription.maxByOrNull { it.second }?.first
        }

        fun isTrustedLicenseUrl(url: String): Boolean {
            val parsed = url.toHttpUrlOrNull() ?: return false
            if (parsed.scheme != "https") return false
            val host = parsed.host.lowercase()
            return host == "formula1.com" ||
                host.endsWith(".formula1.com") ||
                host == "f1.com" ||
                host.endsWith(".f1.com")
        }

        private fun resolveApiUrl(uri: String?): String? {
            if (uri.isNullOrBlank()) return null
            if (uri.startsWith("/")) return "$BASE$uri"
            val parsed = uri.toHttpUrlOrNull() ?: return null
            if (parsed.scheme != "https") return null
            if (parsed.host != "f1tv.formula1.com") return null
            return parsed.toString()
        }

        private fun jwtPayload(token: String): JSONObject? {
            val encoded = token.split('.').getOrNull(1) ?: return null
            val bytes = try {
                Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            } catch (_: IllegalArgumentException) {
                return null
            }
            return runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull()
        }

        private fun collectUrls(value: Any?, into: MutableList<String> = mutableListOf()): List<String> {
            when (value) {
                is JSONObject -> value.keys().forEach { collectUrls(value.opt(it), into) }
                is JSONArray -> for (i in 0 until value.length()) collectUrls(value.opt(i), into)
                is String -> if (value.startsWith("https://") && (value.contains(".m3u8") || value.contains(".mpd") || value.contains("m3u8") || value.contains("mpd"))) {
                    into += value
                }
            }
            return into
        }

        private fun findString(value: Any?, keys: Set<String>): String? {
            when (value) {
                is JSONObject -> {
                    val names = value.keys()
                    while (names.hasNext()) {
                        val name = names.next()
                        val child = value.opt(name)
                        if (name in keys && child is String && child.isNotBlank()) return child
                        findString(child, keys)?.let { return it }
                    }
                }
                is JSONArray -> for (i in 0 until value.length()) {
                    findString(value.opt(i), keys)?.let { return it }
                }
            }
            return null
        }
    }
}

private fun JSONObject.obj(key: String): JSONObject? = optJSONObject(key)
private fun JSONObject.arr(key: String): JSONArray? = optJSONArray(key)
private fun JSONObject.string(key: String): String? = optString(key).takeIf { it.isNotBlank() && it != "null" }
private fun JSONObject.id(): String? = string("id") ?: obj("metadata")?.string("contentId") ?: string("contentId")
