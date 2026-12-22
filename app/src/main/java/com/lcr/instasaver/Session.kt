package com.lcr.instasaver

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings

/**
 * 로그인 상태 = 인스타 쿠키 (sessionid 등). 비밀번호는 저장하지 않는다.
 * 쿠키는 이 폰에만 있고 인스타그램 외 다른 서버로 보내지 않는다.
 *
 * 로그인 유지 대책:
 *  - 응답의 Set-Cookie(갱신된 쿠키)를 계속 반영
 *  - 중요 쿠키를 앱 저장소에 백업 → WebView 데이터가 지워져도 자동 복구
 *  - 직접 로그아웃하기 전엔 지우지 않음
 */
object Session {
    private const val HOST = "https://www.instagram.com"
    private const val PREFS = "session"
    private val KEEP = listOf("sessionid", "ds_user_id", "csrftoken", "mid", "ig_did", "datr", "rur", "shbid", "shbts")

    private lateinit var app: Context
    fun init(ctx: Context) {
        if (!::app.isInitialized) app = ctx.applicationContext
        restoreIfNeeded()
    }

    fun cookies(): String = CookieManager.getInstance().getCookie(HOST).orEmpty()

    private fun parse(all: String) = all.split(';').map { it.trim() }.filter { it.contains('=') }
        .associate { it.substringBefore('=') to it.substringAfter('=') }

    private fun cookie(name: String): String? = parse(cookies())[name]

    fun dsUserId() = cookie("ds_user_id").orEmpty()

    /** 인스타 앱 API 인증 헤더: Bearer IGT:2:base64({"ds_user_id","sessionid"}) */
    fun appAuthorization(): String? {
        val sid = cookie("sessionid") ?: return null
        val uid = dsUserId().ifEmpty { java.net.URLDecoder.decode(sid, "UTF-8").substringBefore(':') }
        val json = org.json.JSONObject().put("ds_user_id", uid).put("sessionid", java.net.URLDecoder.decode(sid, "UTF-8")).toString()
        return "Bearer IGT:2:" + android.util.Base64.encodeToString(json.toByteArray(), android.util.Base64.NO_WRAP)
    }

    /** 기기 고정 ID (앱 API 헤더용, 한 번 만들고 유지) */
    fun deviceIds(): Pair<String, String> {
        val p = app.getSharedPreferences("device", Context.MODE_PRIVATE)
        var uuid = p.getString("uuid", null)
        var android = p.getString("android", null)
        if (uuid == null || android == null) {
            uuid = java.util.UUID.randomUUID().toString()
            android = "android-" + java.util.UUID.randomUUID().toString().replace("-", "").take(16)
            p.edit().putString("uuid", uuid).putString("android", android).apply()
        }
        return uuid to android
    }

    fun isLoggedIn() = !cookie("sessionid").isNullOrEmpty()
    fun csrf() = cookie("csrftoken").orEmpty()

    /** 현재 쿠키를 백업 */
    fun backup() {
        if (!::app.isInitialized || !isLoggedIn()) return
        val map = parse(cookies()).filterKeys { it in KEEP }
        val e = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear()
        map.forEach { (k, v) -> e.putString(k, v) }
        e.apply()
    }

    /** WebView 쿠키가 사라졌으면 백업에서 복구 */
    private fun restoreIfNeeded() {
        if (isLoggedIn()) { backup(); return }
        val saved = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
        if (saved["sessionid"] == null) return
        val cm = CookieManager.getInstance()
        saved.forEach { (k, v) -> cm.setCookie(HOST, "$k=$v; Domain=.instagram.com; Path=/; Secure; Max-Age=31536000") }
        cm.flush()
    }

    /** 서버 응답의 Set-Cookie 반영 (쿠키 갱신) */
    fun applySetCookies(headers: List<String>?) {
        if (headers.isNullOrEmpty()) return
        val cm = CookieManager.getInstance()
        var changed = false
        for (h in headers) {
            val name = h.substringBefore('=').trim()
            val value = h.substringAfter('=').substringBefore(';')
            // 서버가 sessionid 를 비우라고 해도(일시 오류일 수 있음) 무시 → 직접 로그아웃만 지움
            if (name == "sessionid" && (value.isEmpty() || value == "\"\"")) continue
            cm.setCookie(HOST, h); changed = true
        }
        if (changed) { cm.flush(); backup() }
    }

    /** WebView 기본 UA 에서 'wv' 표시를 빼서 일반 크롬처럼 */
    fun userAgent(ctx: Context): String =
        WebSettings.getDefaultUserAgent(ctx).replace("; wv", "").replace(Regex("""Version/\d+\.\d+ """), "")

    fun logout() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        if (::app.isInitialized) app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
