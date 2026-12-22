package com.lcr.instasaver

import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** mp4 박스 헤더의 creation/modification time 을 제자리에서 덮어쓴다 (파일 크기 불변). */
object Mp4Time {
    // 동시 호출 없음 (리시버에서 1건씩) 이지만 안전하게 동기화

    private const val EPOCH_1904 = 2082844800L
    private val CONTAINERS = setOf("moov", "trak", "mdia")
    private val TIMED = setOf("mvhd", "tkhd", "mdhd")

    /** @return 수정한 박스 수 */
    @Synchronized
    fun patch(ch: FileChannel, out: FileChannel, unixSeconds: Long): Int {
        w = out
        return walk(ch, 0, ch.size(), unixSeconds + EPOCH_1904)
    }

    private lateinit var w: FileChannel

    private fun walk(ch: FileChannel, start: Long, end: Long, t: Long): Int {
        var pos = start
        var count = 0
        while (pos + 8 <= end) {
            val hdr = ByteBuffer.allocate(8)
            if (ch.read(hdr, pos) < 8) break
            hdr.flip()
            var size = hdr.int.toLong() and 0xFFFFFFFFL
            val type = String(ByteArray(4).also { hdr.get(it) }, Charsets.ISO_8859_1)
            var headerLen = 8L
            if (size == 1L) {
                val ext = ByteBuffer.allocate(8)
                if (ch.read(ext, pos + 8) < 8) break
                ext.flip(); size = ext.long; headerLen = 16
            } else if (size == 0L) {
                size = end - pos
            }
            if (size < headerLen || pos + size > end) break

            val body = pos + headerLen
            when (type) {
                in CONTAINERS -> count += walk(ch, body, pos + size, t)
                in TIMED -> if (writeTimes(ch, body, t)) count++
            }
            pos += size
        }
        return count
    }

    /** full box: version(1) flags(3) creation modification (v0: 32bit, v1: 64bit) */
    private fun writeTimes(ch: FileChannel, body: Long, t: Long): Boolean {
        val vb = ByteBuffer.allocate(1)
        if (ch.read(vb, body) < 1) return false
        val buf = when (vb.get(0).toInt()) {
            0 -> ByteBuffer.allocate(8).putInt(t.toInt()).putInt(t.toInt())
            1 -> ByteBuffer.allocate(16).putLong(t).putLong(t)
            else -> return false
        }
        buf.flip()
        w.write(buf, body + 4)
        return true
    }
}
