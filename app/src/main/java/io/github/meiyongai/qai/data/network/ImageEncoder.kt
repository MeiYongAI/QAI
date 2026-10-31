package io.github.meiyongai.qai.data.network

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File

object ImageEncoder {
    fun encode(path: String): String {
        require(File(path).isFile) { "图片缓存已失效，请重新打开图片" }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, options)
        require(options.outWidth > 0 && options.outHeight > 0) { "无法解码图片" }
        var sample = 1
        while (options.outWidth / sample > 1024 || options.outHeight / sample > 1024) sample *= 2
        options.inJustDecodeBounds = false; options.inSampleSize = sample
        val bitmap = checkNotNull(BitmapFactory.decodeFile(path, options)) { "图片解码失败" }
        try {
            val output = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 75, output)) { "图片编码失败" }
            return "data:image/jpeg;base64," + Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
        } finally { bitmap.recycle() }
    }
}
