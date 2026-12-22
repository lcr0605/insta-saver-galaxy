package com.lcr.instasaver

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.RandomAccessFile

/** 파일 → 갤러리 등록 (촬영일 = 지금). 영상은 mp4 헤더 시각도 지금으로. */
object Gallery {
    private const val TAG = "InstaSaver"

    fun publish(ctx: Context, file: File, name: String, mime: String, isVideo: Boolean) {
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

}
