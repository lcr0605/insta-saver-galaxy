package com.lcr.instasaver

import android.app.DownloadManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.Log
import android.widget.Toast
import java.io.File

/**
 * 고화질 영상 후처리 (알림 없는 백그라운드 작업):
 *  - AV1/VP9 이면 H.264 로 변환 (갤러리 재생·mp4 저장용), 아니면 그대로 합치기
 *  - 갤러리 등록 후 임시 파일 정리
 */
class MediaJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val x = params.extras
        Thread {
            var ok = false
            try { synchronized(LOCK) { run(x) }; ok = true; Progress.done(x.getLong("id1")) }
            catch (e: Exception) {
                Log.w(TAG, "media job failed", e)
                Progress.failed(x.getLong("id1"), "영상 처리 실패: ${e.message}")
                Handler(Looper.getMainLooper()).post { Toast.makeText(applicationContext, "영상 처리 실패: ${e.message}", Toast.LENGTH_LONG).show() }
            }
            jobFinished(params, false)
            if (!ok) cleanup(x)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters) = true // 중단되면 다시 실행

    private fun run(x: PersistableBundle) {
        val video = File(x.getString("video")!!)
        val audio = x.getString("audio")?.takeIf { it.isNotEmpty() }?.let { File(it) }
        val name = x.getString("name")!!
        val out = File(getExternalFilesDir("parts"), name)
        out.delete()
        if (Transcoder.needsTranscode(video)) Transcoder.transcode(video, audio, out) { Progress.processed(x.getLong("id1"), it) }
        else Muxer.mux(video, audio, out)
        Log.i(TAG, "processed $name (${out.length()} bytes)")
        Gallery.publish(this, out, name, "video/mp4", true)
        out.delete()
        cleanup(x)
    }

    private fun cleanup(x: PersistableBundle) {
        x.getString("video")?.let { File(it).delete() }
        x.getString("audio")?.let { if (it.isNotEmpty()) File(it).delete() }
        val dm = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
        val a = x.getLong("id1"); val b = x.getLong("id2")
        if (a >= 0) dm.remove(a); if (b >= 0) dm.remove(b)
        Jobs.clear(this, a, b)
    }

    companion object {
        private const val TAG = "InstaSaver"
        /** 여러 영상을 한꺼번에 변환하면 하드웨어 코덱이 모자라 실패할 수 있어 하나씩 처리 */
        private val LOCK = Any()

        fun schedule(ctx: Context, video: String, audio: String, name: String, id1: Long, id2: Long) {
            val extras = PersistableBundle().apply {
                putString("video", video); putString("audio", audio); putString("name", name)
                putLong("id1", id1); putLong("id2", id2)
            }
            val info = JobInfo.Builder((id1 and 0x7fffffff).toInt(), ComponentName(ctx, MediaJob::class.java))
                .setExtras(extras)
                .setMinimumLatency(0)
                .setOverrideDeadline(0)
                .build()
            val r = (ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).schedule(info)
            Log.i(TAG, "media job scheduled ($name) result=$r")
        }
    }
}
