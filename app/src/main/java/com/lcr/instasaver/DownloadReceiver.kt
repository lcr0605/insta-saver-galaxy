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
            catch (e: Exception) { Log.w(TAG, "failed", e); Progress.failed(id, "저장 실패: ${e.message}"); toast(app, "저장 실패: ${e.message}") }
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
            Progress.failed(id, "다운로드 실패: ${job.name}")
            toast(ctx, "다운로드 실패: ${job.name}")
            return
        }
        val file = local!!

        when (job.kind) {
            'S' -> {
                Gallery.publish(ctx, file, job.name, job.mime, job.isVideo)
                dm.remove(id); file.delete(); Jobs.clear(ctx, id)
                Progress.done(id)
            }
            'V', 'A' -> {
                Jobs.markDone(ctx, id, file.path)
                val partnerPath = if (job.partner < 0) "" else Jobs.donePath(ctx, job.partner) ?: return // 짝 기다림
                val video = if (job.kind == 'V') file.path else partnerPath
                val audio = if (job.kind == 'A') file.path else partnerPath
                // 합치기/변환은 시간이 걸릴 수 있어서 백그라운드 작업(JobService, 알림 없음)으로
                Progress.processing(id)
                MediaJob.schedule(ctx, video, audio, job.name, id, job.partner)
            }
        }
    }

    private fun toast(ctx: Context, msg: String) =
        Handler(Looper.getMainLooper()).post { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }

    companion object {
        private const val TAG = "InstaSaver"
        private val LOCK = Any()
    }
}
