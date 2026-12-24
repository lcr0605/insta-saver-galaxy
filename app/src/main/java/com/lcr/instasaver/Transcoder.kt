package com.lcr.instasaver

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

/**
 * AV1/VP9 영상 → H.264(하드웨어 인코더) mp4. 해상도·프레임 타이밍 그대로, 소리는 원본 복사.
 * 갤럭시 갤러리가 AV1 을 재생하지 못하고, MediaMuxer 는 VP9 를 mp4 에 담지 못해서 필요.
 */
object Transcoder {
    private const val TAG = "InstaSaver"
    private const val TIMEOUT_US = 10_000L

    /** 그대로 mp4 에 담아도 되는 코덱 (H.264/HEVC) 이 아니면 변환 */
    fun needsTranscode(video: File): Boolean {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(video.path)
            (0 until ex.trackCount).map { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty() }
                .any { it.startsWith("video/") && it != MediaFormat.MIMETYPE_VIDEO_AVC && it != MediaFormat.MIMETYPE_VIDEO_HEVC }
        } catch (_: Exception) { false } finally { ex.release() }
    }

    fun transcode(video: File, audio: File?, out: File, onProgress: (Float) -> Unit = {}) {
        val t0 = System.currentTimeMillis()
        val vEx = MediaExtractor().apply { setDataSource(video.path) }
        val vTrack = (0 until vEx.trackCount).first {
            vEx.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
        }
        vEx.selectTrack(vTrack)
        val inFmt = vEx.getTrackFormat(vTrack)
        val w = inFmt.getInteger(MediaFormat.KEY_WIDTH)
        val h = inFmt.getInteger(MediaFormat.KEY_HEIGHT)
        val fps = if (inFmt.containsKey(MediaFormat.KEY_FRAME_RATE)) inFmt.getInteger(MediaFormat.KEY_FRAME_RATE) else 30
        val durUs = if (inFmt.containsKey(MediaFormat.KEY_DURATION)) inFmt.getLong(MediaFormat.KEY_DURATION) else 0L

        // 원본 비트레이트 (파일 크기 / 길이) → 2.5배, 12~40 Mbps
        val srcBps = if (durUs > 0) video.length() * 8 * 1_000_000 / durUs else 8_000_000
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)

        val encFmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val encName = list.findEncoderForFormat(encFmt) ?: throw IllegalStateException("H.264 인코더가 ${w}x$h 를 지원하지 않음")
        val caps = list.codecInfos.first { it.name == encName }.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val maxBps = caps.videoCapabilities.bitrateRange.upper
        val bitrate = (srcBps * 5 / 2).coerceIn(12_000_000, 40_000_000).coerceAtMost(maxBps.toLong()).toInt()
        encFmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        if (caps.encoderCapabilities.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)) {
            encFmt.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        }
        caps.profileLevels.firstOrNull { it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh }?.let {
            encFmt.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
        }
        Log.i(TAG, "transcode ${w}x$h ${fps}fps src=${srcBps / 1000}kbps → H.264 ${bitrate / 1000}kbps ($encName)")

        val enc = MediaCodec.createByCodecName(encName)
        enc.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = enc.createInputSurface()
        enc.start()

        val inMime = inFmt.getString(MediaFormat.KEY_MIME)!!
        val decoders = list.codecInfos.filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(inMime, true) } }.map { it.name }
        val decName = decoders.firstOrNull { it.contains("dav1d") } ?: decoders.firstOrNull { !it.contains("secure") }
            ?: throw IllegalStateException("$inMime 디코더 없음")
        Log.i(TAG, "decoder $decName (후보 $decoders)")
        val dec = MediaCodec.createByCodecName(decName)
        // 인코더가 밀려도 프레임을 버리지 않게
        if (android.os.Build.VERSION.SDK_INT >= 31) inFmt.setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 0)
        dec.configure(inFmt, surface, null, 0)
        dec.start()

        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var aEx: MediaExtractor? = null
        var aTrackSrc = -1
        if (audio != null) {
            aEx = MediaExtractor().apply { setDataSource(audio.path) }
            aTrackSrc = (0 until aEx.trackCount).firstOrNull {
                aEx.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: -1
            if (aTrackSrc >= 0) aEx.selectTrack(aTrackSrc)
        }
        var vOut = -1
        var aOut = -1
        var muxing = false
        var frames = 0
        var inFrames = 0

        try {
            val info = MediaCodec.BufferInfo()
            val eInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decDone = false
            var encDone = false
            while (!encDone) {
                // 1) 압축된 원본 샘플 → 디코더
                if (!inputDone) {
                    val i = dec.dequeueInputBuffer(TIMEOUT_US)
                    if (i >= 0) {
                        val buf = dec.getInputBuffer(i)!!
                        val n = vEx.readSampleData(buf, 0)
                        if (n < 0) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(i, 0, n, vEx.sampleTime, 0)
                            inFrames++
                            vEx.advance()
                        }
                    }
                }
                // 2) 디코더 출력 → 인코더 입력 Surface (타임스탬프 유지)
                if (!decDone) {
                    val o = dec.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (o >= 0) {
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (info.size > 0) {
                            dec.releaseOutputBuffer(o, info.presentationTimeUs * 1000)
                        } else {
                            dec.releaseOutputBuffer(o, false)
                        }
                        if (eos) { enc.signalEndOfInputStream(); decDone = true }
                    }
                }
                // 3) 인코더 출력 → 먹서
                while (true) {
                    val e = enc.dequeueOutputBuffer(eInfo, if (decDone) TIMEOUT_US else 0)
                    if (e == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (e == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        vOut = muxer.addTrack(enc.outputFormat)
                        if (aEx != null && aTrackSrc >= 0) aOut = muxer.addTrack(aEx.getTrackFormat(aTrackSrc))
                        muxer.start(); muxing = true
                        continue
                    }
                    if (e < 0) continue
                    val data = enc.getOutputBuffer(e)!!
                    if (eInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) eInfo.size = 0
                    if (eInfo.size > 0 && muxing) {
                        data.position(eInfo.offset); data.limit(eInfo.offset + eInfo.size)
                        muxer.writeSampleData(vOut, data, eInfo)
                        frames++
                        if (durUs > 0) onProgress(eInfo.presentationTimeUs.toFloat() / durUs)
                    }
                    enc.releaseOutputBuffer(e, false)
                    if (eInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { encDone = true; break }
                }
            }

            // 4) 소리 그대로 복사
            if (aEx != null && aOut >= 0) {
                val buf = ByteBuffer.allocateDirect(1 shl 20)
                val ai = MediaCodec.BufferInfo()
                while (true) {
                    buf.clear()
                    val n = aEx.readSampleData(buf, 0)
                    if (n < 0) break
                    ai.set(0, n, aEx.sampleTime, if (aEx.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(aOut, buf, ai)
                    aEx.advance()
                }
            }
            muxer.stop()
            Log.i(TAG, "transcoded $frames/$inFrames frames in ${(System.currentTimeMillis() - t0) / 1000}s → ${out.length()} bytes")
        } finally {
            try { dec.stop() } catch (_: Exception) {}; dec.release()
            try { enc.stop() } catch (_: Exception) {}; enc.release()
            surface.release()
            try { muxer.release() } catch (_: Exception) {}
            vEx.release(); aEx?.release()
        }
    }
}
