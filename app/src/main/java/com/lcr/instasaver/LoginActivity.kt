package com.lcr.instasaver

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast

class LoginActivity : Activity() {
    private var done = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val web = WebView(this)
        web.fitsSystemWindows = true
        setContentView(web)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.userAgentString = Session.userAgent(this)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) = check()
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) = check()
        }
        web.loadUrl("https://www.instagram.com/accounts/login/")
    }

    private fun check() {
        if (done || !Session.isLoggedIn()) return
        done = true
        CookieManager.getInstance().flush()
        Session.init(this); Session.backup()
        Toast.makeText(this, "로그인 완료", Toast.LENGTH_SHORT).show()
        setResult(RESULT_OK)
        finish()
    }
}
