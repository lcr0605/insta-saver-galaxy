package com.lcr.instasaver

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import java.io.File
import java.io.RandomAccessFile

/**
 * 다운로드 완료 시:
 *  - 단일 파일: 그대로
 *  - 고화질 영상(DASH): 영상·소리 둘 다 끝나면 하나로 합침
 *  → 영상은 mp4 헤더 시각을 지금으로 → 갤러리(MediaStore)에 등록 (촬영일 = 다운로드 시점) → 임시 파일 삭제
 */
class DownloadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
        if (id < 0) return
        val pending = goAsync()
        val app = context.applicationContext
        Thread {
            try { synchronized(LOCK) { handle(app, id) } }
            catch (e: Exception) { Log.w(TAG, "failed", e); toast(app, "저장 실패: ${e.message}") }
            finally { pending.finish() }
        }.start()
    }

    private fun handle(ctx: Context, id: Long) {
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val job = Jobs.get(ctx, id) ?: return
        var local: File? = null
        var ok = false
        dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
            if (c.moveToFirst()) {
                ok = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
                c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))?.let { local = File(Uri.parse(it).path!!) }
            }
        }
        if (!ok || local == null) {
            dm.remove(id); if (job.partner >= 0) dm.remove(job.partner)
            Jobs.clear(ctx, id, job.partner)
            toast(ctx, "다운로드 실패: ${job.name}")
            return
        }
        val file = local!!

        when (job.kind) {
            'S' -> {
                publish(ctx, file, job.name, job.mime, job.isVideo)
                dm.remove(id); file.delete(); Jobs.clear(ctx, id)
            }
            'V', 'A' -> {
                Jobs.markDone(ctx, id, file.path)
                val partnerPath = if (job.partner < 0) "" else Jobs.donePath(ctx, job.partner) ?: return // 짝 기다림
                val video = if (job.kind == 'V') file else File(partnerPath)
                val audio = if (job.kind == 'A') file else partnerPath.takeIf { it.isNotEmpty() }?.let { File(it) }
                val out = File(ctx.getExternalFilesDir("parts"), job.name)
                Muxer.mux(video, audio, out)
                Log.i(TAG, "muxed ${out.name} (${out.length()} bytes)")
                publish(ctx, out, job.name, "video/mp4", true)
                out.delete(); video.delete(); audio?.delete()
                dm.remove(id); if (job.partner >= 0) dm.remove(job.partner)
                Jobs.clear(ctx, id, job.partner)
            }
        }
    }

    private fun publish(ctx: Context, file: File, name: String, mime: String, isVideo: Boolean) {
        val now = System.currentTimeMillis()
        if (isVideo) RandomAccessFile(file, "rw").use { raf ->
            Log.i(TAG, "mp4 time patched in ${Mp4Time.patch(raf.channel, raf.channel, now / 1000)} boxes")
        }
        val uri = if (Build.VERSION.SDK_INT >= 29) insertQ(ctx, file, name, mime, isVideo, now) else copyLegacy(ctx, file, name, mime, isVideo)
        Log.i(TAG, "published $name -> $uri")
    }

    private fun insertQ(ctx: Context, file: File, name: String, mime: String, isVideo: Boolean, now: Long): Uri? {
        val cr = ctx.contentResolver
        val collection = if (isVideo) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                         else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val dir = if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/${Downloader.FOLDER}")
            put(MediaStore.MediaColumns.DATE_TAKEN, now)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(collection, cv) ?: return null
        try {
            cr.openOutputStream(uri, "w")!!.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 16) } }
            cr.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
                put(MediaStore.MediaColumns.DATE_TAKEN, now)
            }, null, null)
        } catch (e: Exception) {
            cr.delete(uri, null, null); throw e
        }
        return uri
    }

    @Suppress("DEPRECATION")
    private fun copyLegacy(ctx: Context, file: File, name: String, mime: String, isVideo: Boolean): String {
        val dir = File(Environment.getExternalStoragePublicDirectory(
            if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES), Downloader.FOLDER)
        dir.mkdirs()
        var dst = File(dir, name)
        var i = 1
        while (dst.exists()) dst = File(dir, "${name.substringBeforeLast('.')}($i).${name.substringAfterLast('.')}").also { i++ }
        file.copyTo(dst)
        MediaScannerConnection.scanFile(ctx, arrayOf(dst.path), arrayOf(mime), null)
        return dst.path
    }

    private fun toast(ctx: Context, msg: String) =
        Handler(Looper.getMainLooper()).post { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }

    companion object {
        private const val TAG = "InstaSaver"
        private val LOCK = Any()
    }
}
