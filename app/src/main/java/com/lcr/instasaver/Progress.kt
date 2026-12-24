package com.lcr.instasaver

import android.app.DownloadManager
import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/** 받는 중인 파일의 진행 상황 (하단 시트 표시용, 메모리에만 있음) */
object Progress {
    enum class State { DOWNLOADING, PROCESSING, DONE, FAILED }

    /** ids = 이 파일에 쓰이는 DownloadManager ID (영상, 소리) / converts = 받은 뒤 H.264 변환이 필요한지 */
    class Item(val ids: List<Long>, private val converts: Boolean) {
        @Volatile var state = State.DOWNLOADING
        @Volatile var error: String? = null
        @Volatile var processed = 0f
        private var downloaded = 0f

        /** 0~1. 변환이 있으면 다운로드 40% + 변환 60% 로 합산 */
        fun fraction(dm: DownloadManager): Float {
            val share = if (converts) 0.4f else 1f
            return when (state) {
                State.DOWNLOADING -> { downloaded = maxOf(downloaded, query(dm)); downloaded * share }
                State.PROCESSING -> share + processed * (1 - share)
                State.DONE, State.FAILED -> 1f
            }
        }

        private fun query(dm: DownloadManager): Float {
            var got = 0L
            var total = 0L
            var rows = 0
            dm.query(DownloadManager.Query().setFilterById(*ids.toLongArray()))?.use { c ->
                val g = c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val t = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                while (c.moveToNext()) {
                    val size = c.getLong(t)
                    if (size <= 0) return 0f // 아직 크기를 모름
                    got += c.getLong(g); total += size; rows++
                }
            }
            return if (rows < ids.size || total <= 0) 0f else (got.toFloat() / total).coerceIn(0f, 1f)
        }
    }

    private val items = ConcurrentHashMap<Long, Item>()

    fun add(ids: List<Long>, converts: Boolean) = Item(ids, converts).also { item -> ids.forEach { items[it] = item } }

    fun processing(id: Long) { items[id]?.state = State.PROCESSING }
    fun processed(id: Long, f: Float) { items[id]?.processed = f.coerceIn(0f, 1f) }
    fun done(id: Long) = end(id, State.DONE, null)
    fun failed(id: Long, msg: String) = end(id, State.FAILED, msg)

    private fun end(id: Long, s: State, msg: String?) {
        val item = items[id] ?: return
        item.error = msg
        item.state = s
        item.ids.forEach { items.remove(it) }
    }

    fun manager(ctx: Context) = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
}
