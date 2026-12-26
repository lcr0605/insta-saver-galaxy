package com.lcr.instasaver

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment

/**
 * 시스템 DownloadManager 로 앱 전용 임시 폴더에 받는다 (알림 없음).
 * 완료 처리(합치기·갤러리 등록)는 DownloadReceiver 가 Jobs 기록을 보고 한다.
 */
object Downloader {
    const val FOLDER = "InstaSaver"

    fun enqueue(ctx: Context, post: Post, items: List<Pair<Int, MediaItem>>): List<Progress.Item> {
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val started = mutableListOf<Progress.Item>()
        val multi = post.media.size > 1
        for ((index, item) in items) {
            val isVideo = item.type == MediaItem.Type.VIDEO
            val ext = InstaApi.extOf(item.url, isVideo)
            val base = if (item.name != null) "${post.user}_${item.name}" else if (multi) "${post.user}_${post.id}_${index + 1}" else "${post.user}_${post.id}"
            val name = "$base.$ext"
            val dash = item.dash?.let { d -> if (preferDash(ctx, item, d)) d else null }
            if (isVideo && dash != null) {
                // 고화질: 영상 / 소리 따로 받아서 합침
                val v = dm.enqueue(req(ctx, dash.videoUrl, "parts", "$base.video.mp4", "video/mp4"))
                val a = dash.audioUrl?.let { dm.enqueue(req(ctx, it, "parts", "$base.audio.mp4", "audio/mp4")) }
                Jobs.putDash(ctx, v, a, name)
                started += Progress.add(listOfNotNull(v, a), dash.converts)
            } else {
                val dir = if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
                val mime = when {
                    isVideo -> "video/mp4"; ext == "png" -> "image/png"; ext == "webp" -> "image/webp"
                    ext == "heic" -> "image/heic"; else -> "image/jpeg"
                }
                val id = dm.enqueue(req(ctx, InstaApi.bestStoryPhoto(ctx, item), dir, name, mime))
                Jobs.putSingle(ctx, id, name, isVideo, mime)
                started += Progress.add(listOf(id), false)
            }
        }
        return started
    }

    /** DASH 가 해상도가 더 높으면 무조건, 같으면 (영상+소리) 크기가 일반 mp4 보다 클 때만 */
    private fun preferDash(ctx: Context, item: MediaItem, d: Dash): Boolean {
        if (d.width.toLong() * d.height > item.width.toLong() * item.height) return true
        val prog = InstaApi.contentLength(ctx, item.url)
        val dv = InstaApi.contentLength(ctx, d.videoUrl)
        val da = d.audioUrl?.let { InstaApi.contentLength(ctx, it) } ?: 0
        val use = prog > 0 && dv > 0 && dv + da > prog * 1.05
        android.util.Log.i("InstaSaver", "same res: progressive=$prog dash=${dv}+$da → ${if (use) "DASH" else "progressive"}")
        return use
    }

    private fun req(ctx: Context, url: String, dir: String, name: String, mime: String) =
        DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setMimeType(mime)
            .addRequestHeader("User-Agent", Session.userAgent(ctx))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_HIDDEN)
            .setDestinationInExternalFilesDir(ctx, dir, name)
}

/** 다운로드 ID ↔ 할 일 기록 (앱이 꺼져도 유지되도록 SharedPreferences) */
object Jobs {
    data class Job(val kind: Char, val name: String, val partner: Long, val isVideo: Boolean, val mime: String)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("jobs", Context.MODE_PRIVATE)

    fun putSingle(ctx: Context, id: Long, name: String, isVideo: Boolean, mime: String) =
        prefs(ctx).edit().putString("j$id", "S|$name|-1|$isVideo|$mime").apply()

    fun putDash(ctx: Context, video: Long, audio: Long?, name: String) {
        val e = prefs(ctx).edit()
        e.putString("j$video", "V|$name|${audio ?: -1}|true|video/mp4")
        if (audio != null) e.putString("j$audio", "A|$name|$video|true|video/mp4")
        e.apply()
    }

    fun get(ctx: Context, id: Long): Job? {
        val s = prefs(ctx).getString("j$id", null) ?: return null
        val p = s.split('|')
        return Job(p[0][0], p[1], p[2].toLong(), p[3].toBoolean(), p[4])
    }

    fun markDone(ctx: Context, id: Long, path: String) = prefs(ctx).edit().putString("d$id", path).commit()
    fun donePath(ctx: Context, id: Long): String? = prefs(ctx).getString("d$id", null)

    fun clear(ctx: Context, vararg ids: Long) {
        val e = prefs(ctx).edit()
        ids.forEach { e.remove("j$it"); e.remove("d$it") }
        e.commit()
    }
}
