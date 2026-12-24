package com.lcr.instasaver

import android.content.Context
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.StringReader
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL

/** DASH: 영상/소리가 분리된 고화질 스트림. converts = H.264/HEVC 가 아니라서 변환 필요 */
data class Dash(val videoUrl: String, val audioUrl: String?, val width: Int, val height: Int, val converts: Boolean)

data class MediaItem(
    val type: Type,
    /** 사진: 최대 해상도 URL / 영상: 소리 포함 mp4 중 최고 해상도 URL */
    val url: String,
    val thumbUrl: String,
    val width: Int,
    val height: Int,
    /** 영상인데 DASH 쪽이 더 고화질이면 non-null → 영상+소리 받아서 합침 */
    val dash: Dash? = null,
) {
    enum class Type { PHOTO, VIDEO }

    /** 실제로 받게 될 해상도 */
    val bestWidth get() = dash?.width ?: width
    val bestHeight get() = dash?.height ?: height
}

/** id = 파일명용 식별자(shortcode 또는 story_pk) */
data class Post(val id: String, val user: String, val media: List<MediaItem>)

class LoginRequiredException : IOException("로그인이 필요해요")

sealed class Target {
    data class PostCode(val shortcode: String) : Target()
    data class Story(val user: String, val storyPk: String) : Target()
    data class Highlight(val highlightId: String, val mediaPk: String?) : Target()
    data class ShareLink(val url: String) : Target()
}

object InstaApi {
    private const val WEB_APP_ID = "936619743392459"
    private const val BASE = "https://www.instagram.com"

    private val POST_RE = Regex("""instagr(?:am\.com|\.am)/(?:[A-Za-z0-9_.]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
    private val STORY_RE = Regex("""instagram\.com/stories/([A-Za-z0-9_.]+)/(\d+)""", RegexOption.IGNORE_CASE)
    private val HIGHLIGHT_RE = Regex("""instagram\.com/stories/highlights/(\d+)""", RegexOption.IGNORE_CASE)
    private val SHARE_RE = Regex("""https?://(?:www\.)?instagram\.com/share/[A-Za-z0-9_/-]+""", RegexOption.IGNORE_CASE)
    private val STORY_MEDIA_ID_RE = Regex("""story_media_id=(\d+)""")

    fun parse(text: String): Target? {
        HIGHLIGHT_RE.find(text)?.let { m ->
            return Target.Highlight(m.groupValues[1], STORY_MEDIA_ID_RE.find(text)?.groupValues?.get(1))
        }
        STORY_RE.find(text)?.let { return Target.Story(it.groupValues[1], it.groupValues[2]) }
        POST_RE.find(text)?.let { return Target.PostCode(it.groupValues[1]) }
        SHARE_RE.find(text)?.let { return Target.ShareLink(it.value) }
        return null
    }

    fun fetch(ctx: Context, target: Target): Post {
        if (!Session.isLoggedIn()) throw LoginRequiredException()
        return when (target) {
            is Target.PostCode -> fetchPost(ctx, target.shortcode)
            is Target.Story -> fetchStory(ctx, target)
            is Target.Highlight -> fetchHighlight(ctx, target)
            is Target.ShareLink -> {
                val real = resolveRedirect(ctx, target.url)
                val t = parse(real)
                if (t == null || t is Target.ShareLink) throw IOException("링크를 해석하지 못했어요")
                fetch(ctx, t)
            }
        }
    }

    // ---------- 게시물 / 릴스 ----------
    /**
     * 인스타는 요청 방식(앱/웹)에 따라 주는 화질이 다르다 (웹은 720 제한인 경우가 많음).
     * 앱 방식과 웹 방식 둘 다 받아서 미디어마다 더 높은 화질을 고른다.
     */
    private fun fetchPost(ctx: Context, shortcode: String): Post {
        val mediaId = shortcodeToId(shortcode)
        val url = "$BASE/api/v1/media/$mediaId/info/"
        val results = mutableListOf<Post>()
        var lastErr: Exception? = null
        for (modes in listOf(listOf(Mode.IOS), listOf(Mode.APP), listOf(Mode.WEB, Mode.WEB_DESKTOP))) {
            try {
                val root = getJson(ctx, url, modes)
                val item = root.optJSONArray("items")?.optJSONObject(0) ?: continue
                val user = item.optJSONObject("user")?.optString("username").orEmpty().ifEmpty { "instagram" }
                results += Post(shortcode, user, itemMedia(item))
            } catch (e: Exception) { lastErr = e }
        }
        if (results.isEmpty()) throw lastErr ?: IOException("게시물을 찾지 못했어요")
        return mergeBest(results)
    }

    /** 같은 게시물의 여러 응답 → 미디어별로 해상도 높은 쪽 (같으면 먼저 온 앱 방식) */
    private fun mergeBest(posts: List<Post>): Post {
        val base = posts.maxByOrNull { it.media.size }!!
        val media = base.media.indices.map { i ->
            posts.mapNotNull { it.media.getOrNull(i) }.filter { it.type == base.media[i].type }
                .maxWithOrNull(compareBy { it.bestWidth.toLong() * it.bestHeight }) ?: base.media[i]
        }
        media.forEachIndexed { i, m -> android.util.Log.i("InstaSaver", "item $i: ${m.type} ${m.bestWidth}x${m.bestHeight}${if (m.dash != null) " (DASH)" else ""}") }
        return base.copy(media = media)
    }

    /** 게시물 1개(item) → 미디어 목록 (캐러셀이면 여러 개) */
    private fun itemMedia(item: JSONObject): List<MediaItem> {
        val carousel = item.optJSONArray("carousel_media")
        if (carousel != null && carousel.length() > 0) {
            return (0 until carousel.length()).mapNotNull { single(carousel.getJSONObject(it)) }
        }
        return listOfNotNull(single(item))
    }

    private fun single(m: JSONObject): MediaItem? {
        val candidates = m.optJSONObject("image_versions2")?.optJSONArray("candidates") ?: JSONArray()
        val bestImg = maxBy(candidates)
        val thumb = thumbOf(candidates) ?: bestImg?.optString("url").orEmpty()
        val videos = m.optJSONArray("video_versions")
        if (m.optInt("media_type") == 2 || (videos != null && videos.length() > 0)) {
            (0 until (videos?.length() ?: 0)).forEach { val o = videos!!.getJSONObject(it); android.util.Log.i("InstaSaver", "  mp4 ${o.optInt("width")}x${o.optInt("height")} type=${o.optInt("type")}") }
            val bestVid = maxBy(videos ?: JSONArray()) ?: return null
            val w = bestVid.optInt("width"); val h = bestVid.optInt("height")
            val dash = m.optString("video_dash_manifest").takeIf { it.isNotBlank() }?.let { parseDash(it) }
            // DASH 해상도가 같거나 더 높으면 후보로 유지 → 같을 땐 다운로드 직전에 파일 크기(비트레이트)로 최종 결정
            val useDash = dash != null && dash.width.toLong() * dash.height >= w.toLong() * h
            android.util.Log.i("InstaSaver", "video: progressive ${w}x$h, dash=${dash?.let { "${it.width}x${it.height} audio=${it.audioUrl != null}" } ?: "none(manifest ${m.has("video_dash_manifest")})"} → ${if (useDash) "DASH 후보" else "progressive"}")
            return MediaItem(MediaItem.Type.VIDEO, bestVid.optString("url"), thumb, w, h, if (useDash) dash else null)
        }
        bestImg ?: return null
        return MediaItem(MediaItem.Type.PHOTO, bestImg.optString("url"), thumb, bestImg.optInt("width"), bestImg.optInt("height"))
    }

    /** 가장 큰 해상도(가로×세로) 항목 */
    private fun maxBy(arr: JSONArray): JSONObject? {
        var best: JSONObject? = null
        var bestPx = -1L
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val px = o.optLong("width") * o.optLong("height")
            if (px > bestPx) { bestPx = px; best = o }
        }
        return best
    }

    /** 썸네일: 가로 320 이상 중 가장 작은 것 */
    private fun thumbOf(arr: JSONArray): String? {
        var best: JSONObject? = null
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val w = o.optInt("width")
            if (w >= 320 && (best == null || w < best.optInt("width"))) best = o
        }
        return best?.optString("url")
    }

    /** DASH 매니페스트에서 최고화질 영상(H.264/H.265 우선) + 최고 음질 오디오 */
    fun parseDash(xml: String): Dash? = try {
        data class Rep(val url: String, val w: Int, val h: Int, val bw: Long, val codecs: String)
        val videos = mutableListOf<Rep>(); val audios = mutableListOf<Rep>()
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(StringReader(xml))
        var setType = ""
        var cur: Array<String>? = null // w,h,bw,codecs,mime
        var inBase = false
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "AdaptationSet" -> setType = (p.getAttributeValue(null, "contentType")
                        ?: p.getAttributeValue(null, "mimeType")?.substringBefore('/')).orEmpty()
                    "Representation" -> cur = arrayOf(
                        p.getAttributeValue(null, "width").orEmpty(),
                        p.getAttributeValue(null, "height").orEmpty(),
                        p.getAttributeValue(null, "bandwidth").orEmpty(),
                        p.getAttributeValue(null, "codecs").orEmpty(),
                        p.getAttributeValue(null, "mimeType").orEmpty())
                    "BaseURL" -> inBase = true
                }
                XmlPullParser.TEXT -> if (inBase && cur != null) {
                    val c = cur!!
                    val kind = setType.ifEmpty { c[4].substringBefore('/') }
                    val rep = Rep(p.text.trim(), c[0].toIntOrNull() ?: 0, c[1].toIntOrNull() ?: 0, c[2].toLongOrNull() ?: 0, c[3])
                    if (kind.startsWith("video")) videos += rep else if (kind.startsWith("audio")) audios += rep
                }
                XmlPullParser.END_TAG -> when (p.name) {
                    "BaseURL" -> inBase = false
                    "Representation" -> cur = null
                    "AdaptationSet" -> setType = ""
                }
            }
        }
        videos.forEach { android.util.Log.i("InstaSaver", "  dash video ${it.w}x${it.h} ${it.bw / 1000}kbps ${it.codecs}") }
        audios.forEach { android.util.Log.i("InstaSaver", "  dash audio ${it.bw / 1000}kbps ${it.codecs}") }
        // 해상도 최우선 → 같으면 H.264/HEVC(변환 불필요) 우선 → 비트레이트. AV1/VP9 는 받은 뒤 H.264 로 변환됨
        fun native(r: Rep) = r.codecs.startsWith("avc") || r.codecs.startsWith("hvc") || r.codecs.startsWith("hev")
        val v = videos.maxWithOrNull(compareBy<Rep>({ it.w.toLong() * it.h }, { if (native(it)) 1 else 0 }, { it.bw }))
        val a = audios.maxByOrNull { it.bw }
        v?.let { Dash(it.url, a?.url, it.w, it.h, !native(it)) }
    } catch (_: Exception) { null }

    // ---------- 스토리 ----------
    private fun fetchStory(ctx: Context, t: Target.Story): Post {
        val prof = getJson(ctx, "$BASE/api/v1/users/web_profile_info/?username=${t.user}")
        val userId = prof.optJSONObject("data")?.optJSONObject("user")?.optString("id")
            ?: throw IOException("계정을 찾지 못했어요")
        val items = reelItems(getJson(ctx, "$BASE/api/v1/feed/reels_media/?reel_ids=$userId"), userId)
        val item = items.firstOrNull { it.optString("pk") == t.storyPk || it.optString("id").startsWith(t.storyPk) }
            ?: throw IOException("스토리가 만료됐거나 볼 수 없어요")
        return Post("story_${t.storyPk}", t.user, listOfNotNull(single(item)))
    }

    private fun fetchHighlight(ctx: Context, t: Target.Highlight): Post {
        val reelId = "highlight:${t.highlightId}"
        val root = getJson(ctx, "$BASE/api/v1/feed/reels_media/?reel_ids=$reelId")
        val items = reelItems(root, reelId)
        val user = items.firstOrNull()?.optJSONObject("user")?.optString("username").orEmpty().ifEmpty { "instagram" }
        val chosen = t.mediaPk?.let { pk -> items.filter { it.optString("pk") == pk || it.optString("id").startsWith(pk) } }
            ?.takeIf { it.isNotEmpty() } ?: items
        val id = if (chosen.size == 1) "story_${chosen[0].optString("pk")}" else "highlight_${t.highlightId}"
        return Post(id, user, chosen.mapNotNull { single(it) })
    }

    /** reels_media 응답은 {"reels":{id:{items}}} 또는 {"reels_media":[{items}]} */
    private fun reelItems(root: JSONObject, key: String): List<JSONObject> {
        val arr = root.optJSONObject("reels")?.optJSONObject(key)?.optJSONArray("items")
            ?: root.optJSONArray("reels_media")?.optJSONObject(0)?.optJSONArray("items")
            ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    // ---------- 유틸 ----------
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    /** 게시물 shortcode → 숫자 media id (비공개 게시물 등의 긴 코드는 앞 11자) */
    fun shortcodeToId(code: String): String {
        val c = if (code.length > 11) code.take(11) else code
        var n = BigInteger.ZERO
        val b64 = BigInteger.valueOf(64)
        for (ch in c) {
            val v = ALPHABET.indexOf(ch)
            if (v < 0) throw IOException("잘못된 링크")
            n = n.multiply(b64).add(BigInteger.valueOf(v.toLong()))
        }
        return n.toString()
    }

    /** 요청 방식: 웹(모바일 UA) → 웹(PC UA) → 앱(i.instagram.com) 순서로 시도 */
    private enum class Mode { WEB, WEB_DESKTOP, APP, IOS }

    private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val APP_UA = "Instagram 361.0.0.46.88 Android (34/14; 600dpi; 1440x3088; samsung; SM-S908N; b0q; qcom; ko_KR; 674675155)"
    private const val APP_ID_ANDROID = "567067343352427"
    private const val IOS_UA = "Instagram 361.0.0.35.82 (iPhone16,2; iOS 18_2; ko_KR; ko; scale=3.00; 1290x2796; 674117118) AppleWebKit/420+"
    private const val APP_ID_IOS = "124024574287414"

    private fun open(ctx: Context, url: String, mode: Mode = Mode.WEB): HttpURLConnection {
        val u = if (mode == Mode.APP || mode == Mode.IOS) url.replace("https://www.instagram.com/api/", "https://i.instagram.com/api/") else url
        val c = URL(u).openConnection() as HttpURLConnection
        c.setRequestProperty("Cookie", Session.cookies())
        c.setRequestProperty("X-CSRFToken", Session.csrf())
        c.setRequestProperty("Accept-Language", "ko-KR,ko;q=0.9")
        when (mode) {
            Mode.WEB, Mode.WEB_DESKTOP -> {
                c.setRequestProperty("User-Agent", if (mode == Mode.WEB) Session.userAgent(ctx) else DESKTOP_UA)
                c.setRequestProperty("X-IG-App-ID", WEB_APP_ID)
                c.setRequestProperty("X-Requested-With", "XMLHttpRequest")
                c.setRequestProperty("X-ASBD-ID", "129477")
                c.setRequestProperty("Referer", "$BASE/")
                c.setRequestProperty("Origin", BASE)
                c.setRequestProperty("Accept", "application/json, text/plain, */*")
                c.setRequestProperty("Sec-Fetch-Site", "same-origin")
                c.setRequestProperty("Sec-Fetch-Mode", "cors")
                c.setRequestProperty("Sec-Fetch-Dest", "empty")
            }
            Mode.APP, Mode.IOS -> {
                val (uuid, androidId) = Session.deviceIds()
                c.setRequestProperty("User-Agent", if (mode == Mode.IOS) IOS_UA else APP_UA)
                c.setRequestProperty("X-IG-App-ID", if (mode == Mode.IOS) APP_ID_IOS else APP_ID_ANDROID)
                Session.appAuthorization()?.let { c.setRequestProperty("Authorization", it) }
                c.setRequestProperty("IG-U-DS-USER-ID", Session.dsUserId())
                c.setRequestProperty("IG-INTENDED-USER-ID", Session.dsUserId())
                c.setRequestProperty("X-IG-Device-ID", uuid)
                c.setRequestProperty("X-IG-Family-Device-ID", uuid)
                c.setRequestProperty("X-IG-Android-ID", androidId)
                c.setRequestProperty("X-IG-App-Locale", "ko_KR")
                c.setRequestProperty("X-IG-Device-Locale", "ko_KR")
                c.setRequestProperty("X-IG-Mapped-Locale", "ko_KR")
                c.setRequestProperty("X-IG-Connection-Type", "WIFI")
                c.setRequestProperty("X-IG-Capabilities", "3brTv10=")
                c.setRequestProperty("X-IG-WWW-Claim", "0")
                c.setRequestProperty("X-FB-HTTP-Engine", "Liger")
                c.setRequestProperty("Accept", "*/*")
            }
        }
        c.connectTimeout = 10000; c.readTimeout = 20000
        return c
    }

    private fun getJson(ctx: Context, url: String, modes: List<Mode> = Mode.values().toList()): JSONObject {
        var last: Exception = IOException("응답 없음")
        var loginFails = 0
        for (mode in modes) {
            try {
                return getJsonOnce(ctx, url, mode)
            } catch (e: LoginRequiredException) {
                loginFails++; last = e
            } catch (e: Exception) {
                last = e
            }
        }
        throw if (loginFails == modes.size) LoginRequiredException() else last
    }

    private fun getJsonOnce(ctx: Context, url: String, mode: Mode): JSONObject {
        val c = open(ctx, url, mode)
        c.instanceFollowRedirects = false
        try {
            val code = c.responseCode
            val loc = c.getHeaderField("Location").orEmpty()
            Session.applySetCookies(c.headerFields["Set-Cookie"] ?: c.headerFields["set-cookie"])
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            android.util.Log.i("InstaSaver", "[$mode] ${url.substringBefore('?').substringAfter("/api/v1/")} -> $code ${if (loc.isNotEmpty()) "loc=$loc " else ""}${body.take(120).replace('\n', ' ')}")
            if (code == 401 || loc.contains("accounts/login")) throw LoginRequiredException()
            if (code in 300..399) throw IOException("HTTP $code")
            val json = try { JSONObject(body) } catch (_: Exception) { throw IOException("JSON 아님 (HTTP $code)") }
            if (json.optBoolean("require_login") || json.optString("message") == "login_required") throw LoginRequiredException()
            if (code !in 200..299) throw IOException(json.optString("message").ifEmpty { "HTTP $code" })
            return json
        } finally { c.disconnect() }
    }

    private fun resolveRedirect(ctx: Context, url: String): String {
        var u = url
        repeat(5) {
            val c = open(ctx, u)
            c.instanceFollowRedirects = false
            c.requestMethod = "GET"
            val loc = try { if (c.responseCode in 300..399) c.getHeaderField("Location") else null } finally { c.disconnect() }
            if (loc.isNullOrEmpty()) return u
            u = URL(URL(u), loc).toString()
        }
        return u
    }

    fun httpBytes(ctx: Context, url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", Session.userAgent(ctx))
        c.connectTimeout = 10000; c.readTimeout = 15000
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    /** HEAD 로 파일 크기 (실패 -1) */
    fun contentLength(ctx: Context, url: String): Long = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "HEAD"
        c.setRequestProperty("User-Agent", Session.userAgent(ctx))
        c.connectTimeout = 8000; c.readTimeout = 8000
        val n = if (c.responseCode in 200..299) c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1 else -1
        c.disconnect(); n
    } catch (_: Exception) { -1 }

    /** URL 경로에서 확장자 (기본 jpg) */
    fun extOf(url: String, video: Boolean): String {
        if (video) return "mp4"
        val path = url.substringBefore('?').substringAfterLast('/')
        return when (path.substringAfterLast('.', "").lowercase()) {
            "png" -> "png"; "webp" -> "webp"; "heic" -> "heic"
            else -> "jpg"
        }
    }
}
