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
    /** 파일명용 식별자를 항목마다 따로 쓸 때 (스토리: story_번호) */
    val name: String? = null,
) {
    enum class Type { PHOTO, VIDEO }

    /** 실제로 받게 될 해상도 */
    val bestWidth get() = dash?.width ?: width
    val bestHeight get() = dash?.height ?: height
}

/** id = 파일명용 식별자(shortcode 또는 story_pk) / choose = 영상만 있어도 바로 받지 않고 목록에서 고르게 */
data class Post(val id: String, val user: String, val media: List<MediaItem>, val choose: Boolean = false)

class LoginRequiredException : IOException("로그인이 필요해요")

/** 인스타가 요청을 막음 → 더 보내지 않고 바로 멈춘다 */
class BlockedException(msg: String, val verify: Boolean = false) : IOException(msg)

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
        Guard.reset()
        if ((target is Target.Story || target is Target.Highlight) && !Session.isLoggedIn()) throw LoginRequiredException()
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
     * 영상은 안드로이드 앱 방식 한 번이면 최고화질이 온다 (iOS 방식과 같고, 웹은 720 제한).
     * 사진은 웹 방식이 압축이 적어서, 압축된 사진이 있을 때만 웹으로 한 번 더 조회한다.
     */
    private fun fetchPost(ctx: Context, shortcode: String): Post {
        // 공개 게시물은 계정 없이 받는다 (화질은 같다). 비공개 등 안 되는 것만 계정으로
        fetchPublic(shortcode)?.let { return it }
        if (!Session.isLoggedIn()) throw LoginRequiredException()
        return fetchMedia(ctx, shortcodeToId(shortcode), shortcode)
    }

    private val JSON_SCRIPT = Regex("""<script type="application/json"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)

    /** 로그인 없이 볼 수 있는 게시물 페이지에서 미디어 정보를 읽는다. 쿠키를 보내지 않는다. 못 받으면 null */
    private fun fetchPublic(shortcode: String): Post? {
        repeat(3) { n ->
            Guard.pace()
            try {
                val c = URL("$BASE/p/$shortcode/").openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false
                c.connectTimeout = 10000; c.readTimeout = 20000
                c.setRequestProperty("User-Agent", DESKTOP_UA)
                c.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                c.setRequestProperty("Accept-Language", "ko-KR,ko;q=0.9")
                c.setRequestProperty("Sec-Fetch-Mode", "navigate")
                c.setRequestProperty("Sec-Fetch-Dest", "document")
                c.setRequestProperty("Sec-Fetch-Site", "none")
                val code: Int
                val html: String
                try {
                    code = c.responseCode
                    html = if (code == 200) c.inputStream.bufferedReader().use { it.readText() } else ""
                } finally { c.disconnect() }
                val item = JSON_SCRIPT.findAll(html).map { it.groupValues[1] }.filter { "xig_polaris_media" in it }
                    .firstNotNullOfOrNull { findKey(JSONObject(it), "if_not_gated_logged_out") }
                android.util.Log.i("InstaSaver", "[PUBLIC] $shortcode -> $code ${html.length}자 ${if (item != null) "찾음" else "없음"} (${n + 1}번째)")
                if (item != null) {
                    val media = itemMedia(item)
                    if (media.isNotEmpty()) return mergeBest(listOf(Post(shortcode, item.optJSONObject("user")?.optString("username").orEmpty().ifEmpty { "instagram" }, media)))
                }
                if (code != 200) return null // 로그인 페이지로 돌리거나 막음 → 더 두드리지 않는다
            } catch (e: Exception) { android.util.Log.w("InstaSaver", "public failed: ${e.message}") }
        }
        return null
    }

    private fun findKey(o: Any?, key: String): JSONObject? {
        when (o) {
            is JSONObject -> {
                o.optJSONObject(key)?.let { return it }
                for (k in o.keys()) findKey(o.opt(k), key)?.let { return it }
            }
            is JSONArray -> for (i in 0 until o.length()) findKey(o.opt(i), key)?.let { return it }
        }
        return null
    }

    /** 숫자 media id 로 조회 (게시물·릴스·스토리 공통). name = 파일명용 식별자 */
    private fun fetchMedia(ctx: Context, mediaId: String, name: String): Post {
        val url = "$BASE/api/v1/media/$mediaId/info/"
        fun load(mode: Mode): Post? {
            val item = getJson(ctx, url, mode).optJSONArray("items")?.optJSONObject(0) ?: return null
            val user = item.optJSONObject("user")?.optString("username").orEmpty().ifEmpty { "instagram" }
            return Post(name, user, itemMedia(item))
        }
        val app = load(Mode.APP) ?: throw IOException("게시물을 찾지 못했어요")
        if (app.media.none { it.type == MediaItem.Type.PHOTO && photoQuality(it) != Int.MAX_VALUE }) return mergeBest(listOf(app))
        val web = try { load(Mode.WEB) } catch (e: Exception) { null } // 실패하면 앱 방식 사진 그대로
        return mergeBest(listOfNotNull(app, web))
    }

    /**
     * 사진 주소의 se 값 = 추가 압축 단계 (se=7 < se=8 < 없음 순으로 화질이 좋음).
     * 같은 해상도라도 앱 방식 응답은 se 가 붙어 더 압축된 파일이 온다. (HEAD 크기는 실제와 달라서 비교에 못 씀)
     */
    private fun photoQuality(m: MediaItem): Int =
        if (m.type != MediaItem.Type.PHOTO) 0
        else Regex("""[?&]se=(-?\d+)""").find(m.url)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE

    private val BEST = compareBy<MediaItem>({ it.bestWidth.toLong() * it.bestHeight }, { photoQuality(it) })

    /** 같은 게시물의 여러 응답 → 미디어별로 해상도 높은 쪽 → 사진은 압축 적은 쪽 (같으면 먼저 온 앱 방식) */
    private fun mergeBest(posts: List<Post>): Post {
        val base = posts.maxByOrNull { it.media.size }!!
        val media = base.media.indices.map { i ->
            posts.mapNotNull { it.media.getOrNull(i) }.filter { it.type == base.media[i].type }
                .maxWithOrNull(BEST) ?: base.media[i]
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
            val dash = m.optString("video_dash_manifest").takeIf { it.isNotBlank() && it != "null" }?.let { parseDash(it) }
            // 공개 페이지는 mp4 크기를 안 알려준다 → DASH 가 없을 때만 원본 크기로 표시
            val w = bestVid.optInt("width").let { if (it == 0 && dash == null) m.optInt("original_width") else it }
            val h = bestVid.optInt("height").let { if (it == 0 && dash == null) m.optInt("original_height") else it }
            // DASH 해상도가 같거나 더 높으면 후보로 유지 → 같을 땐 다운로드 직전에 파일 크기(비트레이트)로 최종 결정
            val useDash = dash != null && dash.width.toLong() * dash.height >= w.toLong() * h
            android.util.Log.i("InstaSaver", "video: progressive ${w}x$h, dash=${dash?.let { "${it.width}x${it.height} audio=${it.audioUrl != null}" } ?: "none(manifest ${m.has("video_dash_manifest")})"} → ${if (useDash) "DASH 후보" else "progressive"}")
            return MediaItem(MediaItem.Type.VIDEO, bestVid.optString("url"), thumb, w, h, if (useDash) dash else null)
        }
        bestImg ?: return null
        return MediaItem(MediaItem.Type.PHOTO, bestImg.optString("url"), thumb,
            bestImg.optInt("width").let { if (it == 0) m.optInt("original_width") else it }, bestImg.optInt("height").let { if (it == 0) m.optInt("original_height") else it })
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

    private val THUMB_SIZE = Regex("""[?&]stp=[^&]*_[ps](\d+)x\d+""")

    /** 썸네일: 가로 320 이상 중 가장 작은 것 */
    private fun thumbOf(arr: JSONArray): String? {
        var best: JSONObject? = null
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val w = o.optInt("width")
            if (w >= 320 && (best == null || w < best.optInt("width"))) best = o
        }
        // 크기를 안 알려주는 응답: 주소에 적힌 축소 크기(p640x640 등)로 고른다
        if (best == null) return (0 until arr.length()).map { arr.getJSONObject(it).optString("url") }
            .mapNotNull { u -> THUMB_SIZE.find(u)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it >= 320 }?.let { it to u } }.minByOrNull { it.first }?.second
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
    /**
     * 스토리 링크 → 그 계정의 현재 스토리 전체 (목록에서 고르도록).
     * 목록을 못 받으면 링크의 스토리 하나만 (스토리 번호 = media id).
     * (web_profile_info 는 인스타가 429 로 막는 일이 잦아서 쓰지 않음)
     */
    private fun fetchStory(ctx: Context, t: Target.Story): Post {
        try {
            // 한 번 찾은 계정 번호는 기억해 두고 다시 묻지 않는다
            val ids = ctx.getSharedPreferences("user_ids", Context.MODE_PRIVATE)
            val key = t.user.lowercase()
            val userId = ids.getString(key, null) ?: getJson(ctx, "$BASE/api/v1/users/${t.user}/usernameinfo/", Mode.APP)
                .optJSONObject("user")?.let { u -> u.optString("pk_id").ifEmpty { u.optString("pk") } }.orEmpty()
                .also { if (it.isNotEmpty()) ids.edit().putString(key, it).apply() }
            if (userId.isNotEmpty()) {
                val all = fetchReel(ctx, userId)
                if (all.isNotEmpty()) return Post("story", t.user, all.map { it.second }, choose = true)
            }
        } catch (e: BlockedException) { throw e }
        catch (e: LoginRequiredException) { throw e }
        catch (e: Exception) { android.util.Log.w("InstaSaver", "story list failed: ${e.message}") }
        val p = try { fetchMedia(ctx, t.storyPk, "story_${t.storyPk}") }
            catch (e: LoginRequiredException) { throw e }
            catch (e: BlockedException) { throw e }
            catch (e: Exception) { throw IOException("스토리가 만료됐거나 볼 수 없어요") }
        if (p.media.isEmpty()) throw IOException("스토리가 만료됐거나 볼 수 없어요")
        return p
    }

    private fun fetchHighlight(ctx: Context, t: Target.Highlight): Post {
        val all = fetchReel(ctx, "highlight:${t.highlightId}")
        val chosen = t.mediaPk?.let { pk -> all.filter { it.first == pk } }?.takeIf { it.isNotEmpty() } ?: all
        return Post("highlight_${t.highlightId}", reelUser, chosen.map { it.second }, choose = true)
    }

    /** 마지막으로 조회한 스토리 묶음의 계정 이름 (하이라이트 링크에는 아이디가 없어서) */
    @Volatile private var reelUser = "instagram"

    /**
     * 스토리 목록은 앱 방식으로만 받아져서 사진이 더 압축돼 있다 → 받기 직전에 웹 방식으로 다시 조회해 원본에 가까운 주소로.
     * 실패하면 목록에서 받은 주소 그대로.
     */
    fun bestStoryPhoto(ctx: Context, m: MediaItem): String {
        val pk = m.name?.removePrefix("story_") ?: return m.url
        if (m.type != MediaItem.Type.PHOTO || photoQuality(m) == Int.MAX_VALUE) return m.url
        return try {
            val web = getJson(ctx, "$BASE/api/v1/media/$pk/info/", Mode.WEB)
                .optJSONArray("items")?.optJSONObject(0)?.let { single(it) }
            val best = listOfNotNull(m, web).filter { it.type == m.type }.maxWithOrNull(BEST) ?: m
            android.util.Log.i("InstaSaver", "story photo $pk: ${if (best === m) "앱 방식" else "웹 방식(압축 적음)"}")
            best.url
        } catch (e: Exception) { m.url }
    }

    /** 스토리 묶음 전체 → (번호, 미디어) */
    private fun fetchReel(ctx: Context, reelId: String): List<Pair<String, MediaItem>> =
        reelItems(getJson(ctx, "$BASE/api/v1/feed/reels_media/?reel_ids=$reelId", Mode.APP), reelId).mapNotNull { it ->
            val pk = it.optString("pk").ifEmpty { it.optString("id").substringBefore('_') }
            it.optJSONObject("user")?.optString("username")?.takeIf { n -> n.isNotEmpty() }?.let { n -> reelUser = n }
            single(it)?.let { m ->
                android.util.Log.i("InstaSaver", "story $pk: ${m.type} ${m.bestWidth}x${m.bestHeight}")
                pk to m.copy(name = "story_$pk")
            }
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

    /** 요청 방식: 웹 / 안드로이드 앱(이 폰과 같은 기종) */
    private enum class Mode { WEB, APP }

    private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val APP_UA = "Instagram 361.0.0.46.88 Android (34/14; 600dpi; 1440x3088; samsung; SM-S908N; b0q; qcom; ko_KR; 674675155)"
    private const val APP_ID_ANDROID = "567067343352427"
    private fun open(ctx: Context, url: String, mode: Mode = Mode.WEB): HttpURLConnection {
        val u = if (mode == Mode.APP) url.replace("https://www.instagram.com/api/", "https://i.instagram.com/api/") else url
        val c = URL(u).openConnection() as HttpURLConnection
        c.setRequestProperty("Cookie", Session.cookies())
        c.setRequestProperty("X-CSRFToken", Session.csrf())
        c.setRequestProperty("Accept-Language", "ko-KR,ko;q=0.9")
        when (mode) {
            Mode.WEB -> {
                c.setRequestProperty("User-Agent", Session.userAgent(ctx))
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
            Mode.APP -> {
                val (uuid, androidId) = Session.deviceIds()
                c.setRequestProperty("User-Agent", APP_UA)
                c.setRequestProperty("X-IG-App-ID", APP_ID_ANDROID)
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

    /** 요청은 한 번만. 실패해도 다른 방식으로 바꿔 가며 다시 두드리지 않는다 */
    private fun getJson(ctx: Context, url: String, mode: Mode): JSONObject {
        Guard.check()
        Guard.pace()
        val c = open(ctx, url, mode)
        c.instanceFollowRedirects = false
        try {
            val code = c.responseCode
            val loc = c.getHeaderField("Location").orEmpty()
            Session.applySetCookies(c.headerFields["Set-Cookie"] ?: c.headerFields["set-cookie"])
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            android.util.Log.i("InstaSaver", "[$mode] ${url.substringBefore('?').substringAfter("/api/v1/")} -> $code ${if (loc.isNotEmpty()) "loc=$loc " else ""}${body.take(120).replace('\n', ' ')}")
            Guard.inspect(code, loc, body)
            val json = try { JSONObject(body) } catch (_: Exception) { throw IOException("JSON 아님 (HTTP $code)") }
            if (code !in 200..299) throw IOException(json.optString("message").ifEmpty { "HTTP $code" })
            return json
        } finally { c.disconnect() }
    }

    private fun resolveRedirect(ctx: Context, url: String): String {
        var u = url
        repeat(5) {
            val c = URL(u).openConnection() as HttpURLConnection // 계정 없이
            c.setRequestProperty("User-Agent", Session.userAgent(ctx))
            c.connectTimeout = 10000; c.readTimeout = 15000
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
