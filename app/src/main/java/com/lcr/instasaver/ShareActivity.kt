package com.lcr.instasaver

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.GridView
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import kotlin.math.min

class ShareActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(4)
    private val thumbs = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private lateinit var tweet: Post
    private var pendingText: String? = null
    private lateinit var loginBtn: Button
    private val selected = mutableSetOf<Int>()

    private lateinit var topBar: View
    private lateinit var title: TextView
    private lateinit var selectAll: TextView
    private lateinit var downloadBtn: Button
    private lateinit var grid: GridView
    private lateinit var status: View
    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var dlBox: View
    private var resumed = false
    private lateinit var dlLabel: TextView
    private lateinit var dlPercent: TextView
    private lateinit var dlBar: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_share)
        // 시트 내용이 하단 내비게이션 바에 가려지지 않게
        findViewById<View>(R.id.sheet).let { sheet ->
            val base = sheet.paddingBottom
            sheet.setOnApplyWindowInsetsListener { v, insets ->
                @Suppress("DEPRECATION")
                v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, base + insets.systemWindowInsetBottom)
                insets
            }
        }
        Session.init(this)
        topBar = findViewById(R.id.topBar)
        title = findViewById(R.id.title)
        selectAll = findViewById(R.id.selectAll)
        downloadBtn = findViewById(R.id.downloadBtn)
        grid = findViewById(R.id.grid)
        status = findViewById(R.id.status)
        statusText = findViewById(R.id.statusText)
        progress = findViewById(R.id.progress)
        dlBox = findViewById(R.id.dlBox)
        dlLabel = findViewById(R.id.dlLabel)
        dlPercent = findViewById(R.id.dlPercent)
        dlBar = findViewById(R.id.dlBar)
        loginBtn = findViewById(R.id.loginBtn)
        loginBtn.setOnClickListener { startActivityForResult(Intent(this, LoginActivity::class.java).putExtra("verify", verifying), REQ_LOGIN) }

        // 시트 바깥 탭하면 닫기
        findViewById<View>(R.id.root).setOnClickListener { finish() }

        handle(intent)
    }

    override fun onResume() { super.onResume(); resumed = true }
    override fun onPause() { resumed = false; super.onPause() }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        load(text)
    }

    private fun load(text: String) {
        pendingText = text
        val target = InstaApi.parse(text)
        if (target == null) {
            showMessage("인스타그램 링크를 찾지 못했어요")
            return
        }
        loginBtn.visibility = View.GONE
        status.visibility = View.VISIBLE
        progress.visibility = View.VISIBLE
        statusText.text = "불러오는 중…"
        val app = applicationContext
        io.execute {
            try {
                val t = InstaApi.fetch(app, target)
                main.post { onLoaded(t) }
            } catch (e: LoginRequiredException) {
                main.post { showLogin(if (Session.isLoggedIn()) "로그인이 만료됐어요. 다시 로그인해 주세요" else "계정 없이는 볼 수 없는 게시물이에요. 로그인이 필요해요") }
            } catch (e: BlockedException) {
                main.post { showLogin(e.message.orEmpty(), e.verify) }
            } catch (e: Exception) {
                main.post { showMessage("불러오기 실패\n${e.message ?: ""}".trim()) }
            }
        }
    }

    private var verifying = false
    private fun showLogin(msg: String, verify: Boolean = false) {
        showMessage(msg)
        verifying = verify
        loginBtn.text = if (verify) "인스타그램에서 본인 확인" else "인스타그램 로그인"
        loginBtn.visibility = View.VISIBLE
    }

    @Deprecated("Activity API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_GALLERY) finish() // 자동으로 닫히기 전에 직접 뒤로가기 한 경우
        if (requestCode == REQ_LOGIN && Session.isLoggedIn()) pendingText?.let { load(it) }
    }

    private fun onLoaded(t: Post) {
        tweet = t
        if (t.media.isEmpty()) {
            Toast.makeText(this, "이 게시물에는 사진/영상이 없어요", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        // 영상만 있으면 → 바로 최고화질 다운로드 (스토리가 여러 개면 목록에서 고르기)
        if (!(t.choose && t.media.size > 1) && t.media.all { it.type == MediaItem.Type.VIDEO }) {
            val items = t.media.withIndex().map { it.index to it.value }
            startDownload(items, "영상 ${qualityLabel(t.media.first())}")
            return
        }
        // 사진(또는 사진+영상) → 선택 목록
        selected.clear()
        selected.addAll(t.media.indices)
        showGrid()
    }

    private fun showGrid() {
        status.visibility = View.GONE
        topBar.visibility = View.VISIBLE
        grid.visibility = View.VISIBLE

        val count = tweet.media.size
        val cols = if (count == 1) 1 else 2
        grid.numColumns = cols

        // GridView는 wrap_content가 안 먹으니 높이를 직접 계산 (화면 65%까지)
        val dm = resources.displayMetrics
        val pad = (12 * dm.density).toInt() * 2
        val gap = (4 * dm.density).toInt()
        val cell = (dm.widthPixels - pad - gap * (cols - 1)) / cols
        val rows = (count + cols - 1) / cols
        val h = rows * cell + (rows - 1) * gap
        grid.layoutParams = grid.layoutParams.apply { height = min(h, (dm.heightPixels * 0.65).toInt()) }

        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, pos, _ ->
            if (!selected.remove(pos)) selected.add(pos)
            adapter.notifyDataSetChanged()
            refreshBar()
        }
        selectAll.setOnClickListener {
            if (selected.size == count) selected.clear() else selected.addAll(tweet.media.indices)
            adapter.notifyDataSetChanged()
            refreshBar()
        }
        downloadBtn.setOnClickListener {
            val items = selected.sorted().map { it to tweet.media[it] }
            startDownload(items, "${items.size}개")
        }
        refreshBar()
    }

    private fun refreshBar() {
        val count = tweet.media.size
        title.text = "${count}개 중 ${selected.size}개 선택"
        selectAll.text = if (selected.size == count) "선택 해제" else "전체 선택"
        downloadBtn.isEnabled = selected.isNotEmpty()
    }

    /** 시트에 진행률(%)을 띄우고, 끝나면 시트를 닫는다. 먼저 닫아도 다운로드는 계속됨 */
    private fun startDownload(items: List<Pair<Int, MediaItem>>, what: String) {
        topBar.visibility = View.GONE
        grid.visibility = View.GONE
        status.visibility = View.GONE
        dlBox.visibility = View.VISIBLE
        showProgress("$what 다운로드 중", 0)
        val t = tweet
        val app = applicationContext
        // Activity가 닫혀도 계속되도록 별도 스레드 (DownloadManager가 실제 다운로드 담당)
        Thread {
            try {
                val started = Downloader.enqueue(app, t, items)
                main.post { track(started, what) }
            } catch (e: Exception) {
                android.util.Log.w("InstaSaver", "enqueue failed", e)
                main.post {
                    if (isDestroyed) Toast.makeText(app, "다운로드 실패: ${e.message}", Toast.LENGTH_LONG).show()
                    else showMessage("다운로드 실패\n${e.message ?: ""}".trim())
                }
            }
        }.start()
    }

    private fun track(items: List<Progress.Item>, what: String) {
        if (isDestroyed || isFinishing) return
        val ended = items.all { it.state == Progress.State.DONE || it.state == Progress.State.FAILED }
        if (ended) {
            val failed = items.filter { it.state == Progress.State.FAILED }
            if (failed.isEmpty()) {
                showProgress("저장 완료", 100)
                main.postDelayed({ peekGallery() }, 500)
            } else {
                val head = if (items.size > 1) "${items.size}개 중 ${failed.size}개 실패\n" else ""
                showMessage(head + failed.first().error.orEmpty())
            }
            return
        }
        val dm = Progress.manager(this)
        val pct = (items.map { it.fraction(dm) }.average() * 100).toInt().coerceIn(0, 99)
        val converting = items.none { it.state == Progress.State.DOWNLOADING }
        showProgress(if (converting) "$what 변환 중" else "$what 다운로드 중", pct)
        main.postDelayed({ track(items, what) }, 200)
    }

    /**
     * 갤러리 첫 화면을 잠깐 보여주고 원래 앱으로 돌아간다.
     * 갤러리를 이 화면 위에 띄웠다가 finishActivity 로 닫으면 별도 권한 없이 돌아올 수 있음.
     */
    private fun peekGallery() {
        if (isFinishing || isDestroyed) return
        if (!resumed) { finish(); return } // 다른 화면을 보는 중이면 방해하지 않음
        try {
            // NEW_TASK 플래그가 붙으면 닫을 수 없으므로 실행 화면 이름만 가져와서 직접 연다
            val home = packageManager.getLaunchIntentForPackage(GALLERY)?.component
            if (home == null) { finish(); return }
            startActivityForResult(Intent(Intent.ACTION_MAIN).setComponent(home), REQ_GALLERY)
        } catch (e: Exception) {
            android.util.Log.w("InstaSaver", "gallery open failed", e)
            finish()
            return
        }
        findViewById<View>(R.id.root).visibility = View.INVISIBLE // 돌아올 때 시트가 다시 보이지 않게
        main.postDelayed({ finishActivity(REQ_GALLERY); finish() }, PEEK_MS)
    }

    private fun showProgress(label: String, pct: Int) {
        dlLabel.text = label
        dlPercent.text = "$pct%"
        dlBar.setProgress(pct, true)
    }

    private fun showMessage(msg: String) {
        dlBox.visibility = View.GONE
        topBar.visibility = View.GONE
        grid.visibility = View.GONE
        status.visibility = View.VISIBLE
        progress.visibility = View.GONE
        statusText.text = msg
    }

    private fun qualityLabel(m: MediaItem): String {
        val w = m.bestWidth; val h = m.bestHeight
        val short = min(w, h)
        return when {
            w <= 0 || h <= 0 -> "최고화질"
            m.type == MediaItem.Type.PHOTO -> "${w}×${h}"
            short >= 2160 -> "4K"
            else -> "${short}p"
        }
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = tweet.media.size
        override fun getItem(position: Int) = tweet.media[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: layoutInflater.inflate(R.layout.item_media, parent, false)
            val m = tweet.media[position]
            val img = v.findViewById<ImageView>(R.id.thumb)
            val check = v.findViewById<ImageView>(R.id.check)
            val dim = v.findViewById<View>(R.id.dim)
            val badge = v.findViewById<TextView>(R.id.badge)

            val on = position in selected
            check.setImageResource(if (on) R.drawable.check_on else R.drawable.check_off)
            dim.visibility = if (on) View.GONE else View.VISIBLE

            badge.visibility = View.VISIBLE
            badge.text = when (m.type) {
                MediaItem.Type.PHOTO -> qualityLabel(m)
                MediaItem.Type.VIDEO -> "▶ 영상 ${qualityLabel(m)}"
            }
            loadThumb(img, m.thumbUrl)
            return v
        }
    }

    private fun loadThumb(view: ImageView, url: String) {
        view.tag = url
        thumbs.get(url)?.let { view.setImageBitmap(it); return }
        view.setImageDrawable(null)
        if (url.isEmpty()) return
        io.execute {
            val bmp = try {
                val bytes = InstaApi.httpBytes(applicationContext, url)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (_: Exception) { null } ?: return@execute
            thumbs.put(url, bmp)
            main.post { if (view.tag == url) view.setImageBitmap(bmp) }
        }
    }

    companion object {
        private const val REQ_LOGIN = 1
        private const val REQ_GALLERY = 2
        private const val GALLERY = "com.sec.android.gallery3d" // 삼성 갤러리
        private const val PEEK_MS = 1500L
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }
}
