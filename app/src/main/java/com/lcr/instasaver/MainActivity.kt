package com.lcr.instasaver

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Session.init(this)
        val input = findViewById<EditText>(R.id.urlInput)
        val error = findViewById<TextView>(R.id.urlError)
        val go = findViewById<Button>(R.id.goBtn)
        input.setOnEditorActionListener { _, _, _ -> go.performClick(); true }
        go.setOnClickListener {
            val text = input.text.toString()
            if (InstaApi.parse(text) == null) {
                error.text = if (text.isBlank()) "링크를 먼저 붙여넣어 주세요" else "인스타그램 링크가 아니에요"
                error.visibility = View.VISIBLE
                return@setOnClickListener
            }
            error.visibility = View.GONE
            startActivity(Intent(this, ShareActivity::class.java)
                .setAction(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text))
        }
        findViewById<Button>(R.id.loginBtn).setOnClickListener { startActivity(Intent(this, LoginActivity::class.java)) }
        findViewById<View>(R.id.logoutBtn).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("로그아웃할까요?")
                .setMessage("다시 저장하려면 인스타그램에 로그인해야 해요.")
                .setNegativeButton("취소", null)
                .setPositiveButton("로그아웃") { _, _ -> Session.logout(); refresh() }
                .show()
                .window?.setBackgroundDrawableResource(R.drawable.dialog_bg)
        }
    }

    override fun onResume() {
        super.onResume()
        Session.init(this)
        refresh()
    }

    private fun refresh() {
        val on = Session.isLoggedIn()
        findViewById<View>(R.id.accountRow).visibility = if (on) View.VISIBLE else View.GONE
        findViewById<View>(R.id.loginBox).visibility = if (on) View.GONE else View.VISIBLE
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
