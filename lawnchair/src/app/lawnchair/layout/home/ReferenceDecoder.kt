package app.lawnchair.layout.home

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Read the single content grant once. No path resolution, persisted permissions, OCR or cache. */
internal suspend fun decodeReference(resolver: ContentResolver, uri: Uri): Reference = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "Select a local image." }
    val bytes = resolver.openInputStream(uri)?.use { input ->
        val chunk = ByteArray(16 * 1024)
        val stream = ByteArrayOutputStream()
        while (true) {
            val count = input.read(chunk)
            if (count < 0) break
            require(count > 0 && stream.size() + count <= 8 * 1024 * 1024) { "Choose an image under 8 MiB." }
            stream.write(chunk, 0, count)
        }
        stream.toByteArray()
    } ?: error("Image access expired.")
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    require(
        options.outMimeType in setOf("image/jpeg", "image/png", "image/webp") &&
            options.outWidth in 32..8192 && options.outHeight in 32..8192 &&
            options.outWidth.toLong() * options.outHeight <= 32_000_000,
    ) { "Choose a PNG, JPEG or WebP screenshot up to 32 MP." }
    val exif = ExifInterface(bytes.inputStream())
    val rotation = Matrix().apply {
        if (exif.isFlipped) postScale(-1f, 1f)
        postRotate(exif.rotationDegrees.toFloat())
    }
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) > 512 * options.inSampleSize) options.inSampleSize *= 2
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: error("Unreadable image.")
    try {
        val image = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, rotation, false)
        try {
            val pixels = IntArray(image.width * image.height)
            image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            estimateReference(image.width, image.height, pixels)
        } finally {
            if (image !== decoded) image.recycle()
        }
    } finally {
        decoded.recycle()
    }
}
