package com.lcr.instasaver

import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Session.init(this)
        val input = findViewById<EditText>(R.id.urlInput)
        findViewById<Button>(R.id.goBtn).setOnClickListener {
            val text = input.text.toString()
            if (InstaApi.parse(text) == null) {
                Toast.makeText(this, "인스타그램 링크가 아니에요", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startActivity(Intent(this, ShareActivity::class.java)
                .setAction(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text))
        }
        findViewById<Button>(R.id.loginBtn).setOnClickListener {
            if (Session.isLoggedIn()) {
                Session.logout(); refresh()
                Toast.makeText(this, "로그아웃했어요", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(Intent(this, LoginActivity::class.java))
            }
        }
    }

    override fun onResume() {
        super.onResume()
        Session.init(this)
        refresh()
    }

    private fun refresh() {
        val on = Session.isLoggedIn()
        findViewById<TextView>(R.id.loginState).text = if (on) "✅ 인스타그램 로그인됨" else "⚠️ 로그인이 필요해요"
        findViewById<Button>(R.id.loginBtn).text = if (on) "로그아웃" else "인스타그램 로그인"
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val input = findViewById<EditText>(R.id.urlInput)
        if (input.text.isNotEmpty()) return
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: return
        if (InstaApi.parse(clip) != null) input.setText(clip)
    }
}
