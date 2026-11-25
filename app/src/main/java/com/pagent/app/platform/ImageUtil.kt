package com.pagent.app.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File

object ImageUtil {
    fun loadAndEncode(context: Context, uri: Uri, maxSide: Int = 768): Pair<String, String>? {
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            val bytes = input.readBytes()
            input.close()
            var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
            if (scale < 1f) {
                bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
            }
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
            val file = File(context.filesDir, "images").apply { mkdirs() }
                .resolve("img_${System.currentTimeMillis()}.jpg")
            file.writeBytes(out.toByteArray())
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            file.absolutePath to "data:image/jpeg;base64,$b64"
        } catch (e: Exception) {
            null
        }
    }
}
