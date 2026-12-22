package com.lcr.instasaver

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings

/**
 * 로그인 상태 = WebView 쿠키 (sessionid). 비밀번호는 저장하지 않는다.
 * 쿠키는 이 폰의 WebView 저장소에만 있고, 인스타그램 외 다른 서버로 보내지 않는다.
 */
object Session {
    private const val HOST = "https://www.instagram.com"

    fun cookies(): String = CookieManager.getInstance().getCookie(HOST).orEmpty()

    private fun cookie(name: String): String? =
        cookies().split(';').map { it.trim() }.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')

    fun isLoggedIn() = !cookie("sessionid").isNullOrEmpty()
    fun csrf() = cookie("csrftoken").orEmpty()

    /** WebView 기본 UA 에서 'wv' 표시를 빼서 일반 크롬처럼 (로그인 화면과 API 요청에서 동일하게 사용) */
    fun userAgent(ctx: Context): String =
        WebSettings.getDefaultUserAgent(ctx).replace("; wv", "").replace(Regex("""Version/\d+\.\d+ """), "")

    fun logout() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }
}
