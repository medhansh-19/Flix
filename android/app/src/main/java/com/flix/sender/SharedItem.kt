package com.flix.sender

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class ItemKind(val wire: String, val label: String) {
    Image("screenshot", "Image"), Link("link", "Link"), Video("video", "Video"),
    Document("document", "Document"), Text("text", "Text")
}

internal data class SharedItem(
    val id: UUID,
    val file: File,
    val name: String,
    val bytes: Long,
    val sha256: String,
    val mime: String,
    val previewBytes: ByteArray,
    val kind: ItemKind = ItemKind.Image,
    val link: String? = null,
    val note: String? = null,
    val openInSafari: Boolean = false,
) {
    val path get() = "/v1/transfers/$id"

    companion object {
        const val MAX_BYTES = 2L * 1024 * 1024 * 1024
        const val MAX_SHARE_BYTES = 2 * MAX_BYTES
        const val MAX_TEXT_BYTES = 256 * 1024

        internal suspend fun prepare(context: Context, uri: Uri, remainingShareBytes: Long = MAX_SHARE_BYTES): SharedItem {
            if (uri.scheme != "content") throw IOException("Choose an item from Photos or Files.")
            val resolver = context.contentResolver
            val title = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            val mimeHint = resolver.getType(uri).orEmpty().lowercase()
            val directory = outbox(context).apply { mkdirs() }
            val id = UUID.randomUUID()
            val file = File(directory, id.toString())
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            try {
                (resolver.openInputStream(uri) ?: throw IOException("This item is no longer available.")).use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            bytes += count
                            if (bytes > MAX_BYTES) throw IOException("Choose a file up to 2 GiB.")
                            if (bytes > remainingShareBytes) throw IOException("Keep one share to 4 GiB total.")
                            digest.update(buffer, 0, count)
                            try {
                                output.write(buffer, 0, count)
                            } catch (failure: IOException) {
                                if (directory.usableSpace < count) {
                                    throw IOException("Your phone is out of space for the temporary copy.", failure)
                                }
                                throw failure
                            }
                        }
                    }
                }
                if (bytes == 0L) throw IOException("This item is empty.")
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                val header = file.inputStream().use { it.readHeader(12) }
                val (kind, mime) = when {
                    bounds.outMimeType in listOf("image/png", "image/jpeg") -> ItemKind.Image to bounds.outMimeType
                    header.take(5).toByteArray().contentEquals("%PDF-".toByteArray()) -> ItemKind.Document to "application/pdf"
                    mimeHint.startsWith("image/") -> throw IOException("Choose a PNG or JPEG image.")
                    header.size >= 12 && header.copyOfRange(4, 8).contentEquals("ftyp".toByteArray()) ->
                        ItemKind.Video to "video/mp4"
                    mimeHint == "text/plain" || title?.endsWith(".txt", ignoreCase = true) == true ->
                        ItemKind.Document to "text/plain"
                    else -> throw IOException("Choose a PNG/JPEG image, MP4 video, PDF or TXT document.")
                }
                val thumbnail = when (kind) {
                    ItemKind.Image -> imagePreview(file, bounds)
                    ItemKind.Video -> runCatching {
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(file.path)
                            if (Build.VERSION.SDK_INT >= 27) retriever.getScaledFrameAtTime(
                                0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 640)
                            else retriever.getFrameAtTime(0)?.let { frame ->
                                val scale = minOf(1.0, 640.0 / maxOf(frame.width, frame.height))
                                Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1),
                                    (frame.height * scale).toInt().coerceAtLeast(1), true).also { if (it !== frame) frame.recycle() }
                            }
                        } finally { retriever.release() }
                    }.getOrNull()
                    else -> null
                }
                val preview = thumbnail?.let { bitmap -> try { compress(bitmap) } finally { bitmap.recycle() } } ?: byteArrayOf()
                currentCoroutineContext().ensureActive()
                return SharedItem(id, file, fileName(title, mime), bytes, digest.digest().hex(), mime, preview, kind)
            } catch (failure: Throwable) {
                file.delete()
                throw failure
            }
        }

        internal fun prepareLink(context: Context, raw: String, openInSafari: Boolean = false): SharedItem {
            val link = raw
            if (!validLink(link)) throw IOException("Share one HTTP or HTTPS link without extra text.")
            val bytes = link.toByteArray(Charsets.UTF_8)
            val id = UUID.randomUUID()
            val file = File(outbox(context).apply { mkdirs() }, id.toString())
            file.writeBytes(bytes)
            return SharedItem(id, file, URI(link).host?.take(200) ?: "Web Link", bytes.size.toLong(),
                MessageDigest.getInstance("SHA-256").digest(bytes).hex(), "text/plain", byteArrayOf(), ItemKind.Link,
                link, openInSafari = openInSafari)
        }

        internal fun prepareText(context: Context, text: String): SharedItem {
            if (text.isEmpty()) throw IOException("There’s no text to share.")
            if (text.length > MAX_TEXT_BYTES) throw IOException("Share up to 256 KiB of text.")
            val bytes = text.encodeToByteArray(throwOnInvalidSequence = true)
            if (bytes.size > MAX_TEXT_BYTES) throw IOException("Share up to 256 KiB of text.")
            val id = UUID.randomUUID()
            val file = File(outbox(context).apply { mkdirs() }, id.toString())
            try {
                file.writeBytes(bytes)
                return SharedItem(id, file, "Shared Text.txt", bytes.size.toLong(),
                    MessageDigest.getInstance("SHA-256").digest(bytes).hex(), "text/plain",
                    byteArrayOf(), ItemKind.Text, note = text)
            } catch (failure: IOException) {
                file.delete()
                throw failure
            }
        }

        internal fun validLink(link: String): Boolean = link.length in 1..4096 && runCatching {
            val uri = URI(link)
            link.toByteArray(Charsets.UTF_8).size in 1..4096 &&
                link.none { it.isWhitespace() || it.isISOControl() } &&
                uri.scheme?.lowercase() in listOf("https", "http") && !uri.host.isNullOrBlank() && uri.rawUserInfo == null
        }.getOrDefault(false)

        internal fun outbox(context: Context) = File(context.filesDir, "outbox")

        private fun imagePreview(file: File, bounds: BitmapFactory.Options): Bitmap {
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (width !in 1..12_000 || height !in 1..12_000 || width.toLong() * height > 50_000_000) {
                throw IOException("This image is too large to open.")
            }
            return if (Build.VERSION.SDK_INT >= 28) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val scale = minOf(1.0, 960.0 / maxOf(info.size.width, info.size.height))
                    decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } else {
                val options = BitmapFactory.Options().apply { inSampleSize = 1 }
                while (maxOf(width, height) / options.inSampleSize > 960) options.inSampleSize *= 2
                BitmapFactory.decodeFile(file.path, options) ?: throw IOException("Couldn't open this image.")
            }
        }

        private fun compress(bitmap: Bitmap): ByteArray {
            val preview = ByteArrayOutputStream()
            for (quality in listOf(82, 65, 45, 25, 10)) {
                preview.reset()
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, preview)
                if (preview.size() in 1..512 * 1024) return preview.toByteArray()
            }
            throw IOException("Couldn't make a small preview.")
        }

        internal fun fileName(raw: String?, mime: String): String {
            val extension = when (mime) {
                "image/png" -> ".png"
                "image/jpeg" -> ".jpg"
                "video/mp4" -> ".mp4"
                "application/pdf" -> ".pdf"
                else -> ".txt"
            }
            var clean = raw.orEmpty().filterNot(Char::isISOControl).replace('/', '_').replace('\\', '_').trim()
            if (clean.isBlank() || clean in listOf(".", "..")) clean = "Flix item"
            if (!clean.endsWith(extension, ignoreCase = true) &&
                !(mime == "image/jpeg" && clean.endsWith(".jpeg", ignoreCase = true))) {
                clean = clean.substringBeforeLast('.', clean) + extension
            }
            if (clean.toByteArray().size <= 230) return clean
            val prefix = StringBuilder()
            clean.substringBeforeLast('.').codePoints().iterator().let { points ->
                var size = 0
                while (points.hasNext()) {
                    val next = points.nextInt()
                    val pointSize = when { next <= 0x7f -> 1; next <= 0x7ff -> 2; next <= 0xffff -> 3; else -> 4 }
                    if (size + pointSize > 230 - extension.length) break
                    prefix.appendCodePoint(next)
                    size += pointSize
                }
            }
            return "${prefix.toString().trimEnd()}$extension"
        }
    }
}

private fun java.io.InputStream.readHeader(maximum: Int): ByteArray {
    val buffer = ByteArray(maximum)
    var size = 0
    while (size < maximum) {
        val count = read(buffer, size, maximum - size)
        if (count < 0) break
        size += count
    }
    return buffer.copyOf(size)
}
