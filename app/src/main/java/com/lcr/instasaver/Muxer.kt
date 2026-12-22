package com.lcr.instasaver

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/** 영상 파일 + 소리 파일 → 하나의 mp4 (재인코딩 없이 그대로 복사 → 화질 손실 없음) */
object Muxer {
    fun mux(video: File, audio: File?, out: File) {
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val sources = mutableListOf<Pair<MediaExtractor, Int>>()
        try {
            for ((file, prefix) in listOfNotNull(video to "video/", audio?.let { it to "audio/" })) {
                val ex = MediaExtractor().apply { setDataSource(file.path) }
                val track = (0 until ex.trackCount).firstOrNull {
                    ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith(prefix)
                }
                if (track == null) { ex.release(); continue }
                ex.selectTrack(track)
                val fmt = ex.getTrackFormat(track)
                if (prefix == "video/" && fmt.containsKey(MediaFormat.KEY_ROTATION)) {
                    muxer.setOrientationHint(fmt.getInteger(MediaFormat.KEY_ROTATION))
                }
                sources += ex to muxer.addTrack(fmt)
            }
            require(sources.isNotEmpty()) { "트랙 없음" }
            muxer.start()
            val buf = ByteBuffer.allocateDirect(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            for ((ex, dst) in sources) {
                while (true) {
                    buf.clear()
                    val size = ex.readSampleData(buf, 0)
                    if (size < 0) break
                    info.set(0, size, ex.sampleTime,
                        if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(dst, buf, info)
                    ex.advance()
                }
            }
            muxer.stop()
        } finally {
            sources.forEach { it.first.release() }
            try { muxer.release() } catch (_: Exception) {}
        }
    }
}
