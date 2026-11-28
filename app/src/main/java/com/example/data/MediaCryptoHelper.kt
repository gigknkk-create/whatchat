package com.example.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

data class PreparedMedia(
    val bytes: ByteArray,
    val fileName: String,
    val mimeType: String
)

/**
 * Handles zero-permission media reading (Photo Picker / SAF OpenDocument),
 * image compression before client-side AES-256-GCM encryption, and saving
 * decrypted files back to device Downloads via MediaStore.
 */
object MediaCryptoHelper {

    const val MAX_ENCRYPTABLE_BYTES = 450_000 // Leaves headroom for Base64 + AES-GCM tag inside 1MB doc limit
    private const val MAX_IMAGE_DIMENSION = 1080
    private const val MAX_AVATAR_DIMENSION = 256

    private val avatarBitmapCache = LruCache<String, Bitmap>(64)
    private val mediaBitmapCache = LruCache<String, Bitmap>(24)

    suspend fun prepareImageFromUri(context: Context, uri: Uri): Result<PreparedMedia> =
        withContext(Dispatchers.IO) {
            try {
                val resolver = context.contentResolver
                val fileName = resolveFileName(context, uri) ?: "photo_${System.currentTimeMillis()}.jpg"
                val rawBytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: return@withContext Result.failure(IllegalArgumentException("Unable to open image"))

                val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                    ?: return@withContext Result.failure(IllegalArgumentException("Unsupported image format"))

                val scaled = scaleDownBitmap(bitmap, MAX_IMAGE_DIMENSION)
                var quality = 80
                var compressed: ByteArray
                do {
                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    compressed = out.toByteArray()
                    quality -= 12
                } while (compressed.size > MAX_ENCRYPTABLE_BYTES && quality >= 24)

                if (scaled !== bitmap) scaled.recycle()
                bitmap.recycle()

                if (compressed.size > MAX_ENCRYPTABLE_BYTES) {
                    return@withContext Result.failure(IllegalArgumentException("Image is too large even after compression"))
                }

                Result.success(
                    PreparedMedia(
                        bytes = compressed,
                        fileName = if (fileName.endsWith(".jpg", true) || fileName.endsWith(".jpeg", true)) fileName else "$fileName.jpg",
                        mimeType = "image/jpeg"
                    )
                )
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun prepareAvatarBase64(context: Context, uri: Uri): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: return@withContext Result.failure(IllegalArgumentException("Unable to read selected image"))
                val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                    ?: return@withContext Result.failure(IllegalArgumentException("Invalid image format"))
                val scaled = scaleDownBitmap(bitmap, MAX_AVATAR_DIMENSION)
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 76, out)
                if (scaled !== bitmap) scaled.recycle()
                bitmap.recycle()
                val encoded = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                if (encoded.length > 155_000) {
                    return@withContext Result.failure(IllegalArgumentException("Avatar image is too large"))
                }
                Result.success(encoded)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun prepareDocumentFromUri(context: Context, uri: Uri): Result<PreparedMedia> =
        withContext(Dispatchers.IO) {
            try {
                val resolver = context.contentResolver
                val fileName = resolveFileName(context, uri) ?: "document_${System.currentTimeMillis()}"
                val mimeType = resolver.getType(uri) ?: "application/octet-stream"
                val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: return@withContext Result.failure(IllegalArgumentException("Unable to read selected file"))

                if (bytes.isEmpty()) {
                    return@withContext Result.failure(IllegalArgumentException("Selected file is empty"))
                }
                if (bytes.size > MAX_ENCRYPTABLE_BYTES) {
                    return@withContext Result.failure(
                        IllegalArgumentException("Encrypted files up to 440 KB are supported for zero-knowledge transfer.")
                    )
                }
                Result.success(PreparedMedia(bytes = bytes, fileName = fileName, mimeType = mimeType))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun saveDecryptedFileToDownloads(
        context: Context,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val safeName = fileName.replace(Regex("[^a-zA-Z0-9._\\-]"), "_").ifBlank { "securechat_file" }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SecureChat")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext Result.failure(IllegalStateException("Could not create download entry"))
                resolver.openOutputStream(uri)?.use { it.write(bytes) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                Result.success("Saved to Downloads/SecureChat/$safeName")
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "SecureChat")
                if (!dir.exists()) dir.mkdirs()
                val outFile = File(dir, safeName)
                FileOutputStream(outFile).use { it.write(bytes) }
                Result.success("Saved to ${outFile.name}")
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun getCachedBitmap(cacheKey: String): Bitmap? = mediaBitmapCache.get(cacheKey)

    suspend fun decodeBitmapCached(cacheKey: String, bytes: ByteArray?): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        mediaBitmapCache.get(cacheKey)?.let { return it }
        return withContext(Dispatchers.Default) {
            decodeBitmapOrNull(bytes)?.also { bmp ->
                mediaBitmapCache.put(cacheKey, bmp)
            }
        }
    }

    fun decodeBitmapOrNull(bytes: ByteArray?): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
    }

    fun getCachedBase64Bitmap(base64: String?): Bitmap? {
        if (base64.isNullOrBlank()) return null
        return avatarBitmapCache.get(base64)
    }

    suspend fun decodeBase64BitmapCached(base64: String?): Bitmap? {
        if (base64.isNullOrBlank()) return null
        avatarBitmapCache.get(base64)?.let { return it }
        return withContext(Dispatchers.Default) {
            decodeBase64BitmapOrNull(base64)?.also { bmp ->
                avatarBitmapCache.put(base64, bmp)
            }
        }
    }

    fun decodeBase64BitmapOrNull(base64: String?): Bitmap? {
        if (base64.isNullOrBlank()) return null
        return try {
            val bytes = Base64.decode(base64, Base64.NO_WRAP)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
    }

    private fun scaleDownBitmap(bitmap: Bitmap, maxDim: Int): Bitmap {
        val largest = max(bitmap.width, bitmap.height)
        if (largest <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / largest.toFloat()
        val w = max(1, (bitmap.width * ratio).toInt())
        val h = max(1, (bitmap.height * ratio).toInt())
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    private fun resolveFileName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        } catch (_: Exception) {
            null
        }
    }
}
