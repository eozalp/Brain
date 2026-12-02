package com.example.brain.storage

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import com.example.brain.core.model.AttachmentKind
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

data class OptimizedBlobResult(
    val storedBytesData: ByteArray,
    val storedMimeType: String,
    val compressionCodec: String,
    val originalBytes: Long,
    val storedBytes: Long,
    val sha256: String,
    val width: Int? = null,
    val height: Int? = null,
    val extractedText: String = "",
    val deduplicated: Boolean = false
)

/**
 * Storage-Optimized, Content-Addressed Attachment Store.
 *
 * Optimizes pictures, diagrams, and relevant files to drastically reduce device & backup footprint:
 * - Raster pictures/screenshots: safe two-pass downscale (<=1600px) + WebP lossy (q78) + EXIF strip
 * - Raster diagrams: crisp downscale (<=2048px) + smallest of WebP lossless vs high-quality WebP (q86)
 * - SVG diagrams: comment/metadata stripping + whitespace minification + <text> extraction + GZIP
 * - Text / Mermaid / Draw.io / JSON / YAML / CSV / code / logs: searchable text extraction + max GZIP
 * - Binary files (PDF/Office/etc.): GZIP only when >=5% smaller (never inflates compressed formats)
 * - Content-addressed SHA-256 blob storage: identical optimized blobs are stored ONCE on disk.
 */
class AttachmentBlobStore(
    private val blobDir: File
) {
    companion object {
        const val MAX_INPUT_BYTES = 20 * 1024 * 1024 // 20 MB safety ceiling
        private const val MAX_PICTURE_EDGE = 1600
        private const val MAX_DIAGRAM_EDGE = 2048
        private const val MAX_EXTRACTED_TEXT_CHARS = 16_000

        private val TEXT_EXTENSIONS = setOf(
            "txt", "md", "markdown", "json", "yaml", "yml", "csv", "tsv", "log",
            "xml", "html", "htm", "css", "js", "ts", "tsx", "jsx", "kt", "kts",
            "java", "py", "rs", "go", "c", "cpp", "h", "sh", "sql", "toml", "ini",
            "mmd", "mermaid", "drawio", "excalidraw", "puml", "plantuml", "dot", "gv"
        )

        private val SVG_COMMENT_REGEX = Regex("<!--[\\s\\S]*?-->")
        private val SVG_METADATA_REGEX = Regex("<metadata[\\s\\S]*?</metadata>", RegexOption.IGNORE_CASE)
        private val SVG_TEXT_NODE_REGEX = Regex("<text[^>]*>([\\s\\S]*?)</text>", RegexOption.IGNORE_CASE)
        private val XML_TAG_REGEX = Regex("<[^>]+>")
        private val MULTI_SPACE_REGEX = Regex("[ \\t\\r\\n]+")

        fun inferKind(fileName: String, mimeType: String, hint: AttachmentKind? = null): AttachmentKind {
            if (hint != null) return hint
            val ext = fileName.substringAfterLast('.', "").lowercase()
            val lowerMime = mimeType.lowercase()
            return when {
                ext in setOf("svg", "mmd", "mermaid", "drawio", "excalidraw", "puml", "plantuml", "dot", "gv") ||
                    lowerMime == "image/svg+xml" -> AttachmentKind.DIAGRAM
                lowerMime.startsWith("image/") -> AttachmentKind.PICTURE
                else -> AttachmentKind.DOCUMENT_FILE
            }
        }

        fun formatBytes(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return "${kb.roundToInt()} KB"
            val mb = kb / 1024.0
            return String.format(java.util.Locale.US, "%.2f MB", mb)
        }
    }

    init {
        if (!blobDir.exists()) blobDir.mkdirs()
    }

    fun optimizeAndStore(
        rawBytes: ByteArray,
        fileName: String,
        originalMimeType: String,
        kind: AttachmentKind
    ): OptimizedBlobResult {
        require(rawBytes.isNotEmpty()) { "Attachment file is empty" }
        require(rawBytes.size <= MAX_INPUT_BYTES) {
            "Attachment exceeds 20 MB safety limit (${formatBytes(rawBytes.size.toLong())})"
        }

        val normalizedMime = originalMimeType.lowercase().ifBlank { guessMimeFromName(fileName) }
        val ext = fileName.substringAfterLast('.', "").lowercase()

        val optimized = when {
            normalizedMime == "image/svg+xml" || ext == "svg" -> optimizeSvg(rawBytes)
            normalizedMime.startsWith("image/") && ext != "gif" -> optimizeRasterImage(rawBytes, normalizedMime, kind)
            isTextLike(normalizedMime, ext) -> optimizeTextFile(rawBytes, normalizedMime)
            else -> optimizeGenericBinary(rawBytes, normalizedMime)
        }

        val sha256 = sha256BytesHex(optimized.storedBytesData)
        val blobFile = blobFileFor(sha256)
        val deduplicated = blobFile.exists() && blobFile.length() == optimized.storedBytesData.size.toLong()
        if (!deduplicated) {
            if (!blobDir.exists()) blobDir.mkdirs()
            val tmp = File(blobDir, "$sha256.tmp")
            tmp.writeBytes(optimized.storedBytesData)
            if (!tmp.renameTo(blobFile)) {
                blobFile.writeBytes(optimized.storedBytesData)
                tmp.delete()
            }
        }

        return optimized.copy(
            sha256 = sha256,
            deduplicated = deduplicated
        )
    }

    fun readRawStoredBytes(sha256: String): ByteArray? {
        val f = blobFileFor(sha256)
        return if (f.exists() && f.isFile) runCatching { f.readBytes() }.getOrNull() else null
    }

    fun readDecompressedBytes(sha256: String, compressionCodec: String): ByteArray? {
        val raw = readRawStoredBytes(sha256) ?: return null
        return if (compressionCodec.contains("gzip", ignoreCase = true)) {
            runCatching { gunzipBytes(raw) }.getOrDefault(raw)
        } else {
            raw
        }
    }

    fun writeRawStoredBytes(expectedSha256: String, bytes: ByteArray): Boolean {
        val actualSha = sha256BytesHex(bytes)
        if (!actualSha.equals(expectedSha256, ignoreCase = true)) return false
        if (!blobDir.exists()) blobDir.mkdirs()
        val dest = blobFileFor(actualSha)
        if (!dest.exists() || dest.length() != bytes.size.toLong()) {
            dest.writeBytes(bytes)
        }
        return true
    }

    fun deleteBlob(sha256: String): Boolean {
        val f = blobFileFor(sha256)
        return if (f.exists()) f.delete() else false
    }

    fun getBlobFile(sha256: String): File = blobFileFor(sha256)

    private fun blobFileFor(sha256: String): File {
        val safeHex = sha256.lowercase().filter { it in '0'..'9' || it in 'a'..'f' }
        require(safeHex.length == 64) { "Invalid SHA-256 blob key" }
        return File(blobDir, "$safeHex.blob")
    }

    private fun optimizeSvg(rawBytes: ByteArray): OptimizedBlobResult {
        val originalText = rawBytes.toString(Charsets.UTF_8)
        val extractedLabels = SVG_TEXT_NODE_REGEX.findAll(originalText)
            .map { XML_TAG_REGEX.replace(it.groupValues[1], " ").trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" | ")
            .take(MAX_EXTRACTED_TEXT_CHARS)

        val minified = originalText
            .replace(SVG_COMMENT_REGEX, "")
            .replace(SVG_METADATA_REGEX, "")
            .replace(Regex(">\\s+<"), "><")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        val minifiedBytes = minified.toByteArray(Charsets.UTF_8)
        val candidateMin = if (minifiedBytes.size < rawBytes.size) minifiedBytes else rawBytes
        val gzipped = gzipBytes(candidateMin)

        return if (gzipped.size < (candidateMin.size * 0.92).toInt()) {
            OptimizedBlobResult(
                storedBytesData = gzipped,
                storedMimeType = "image/svg+xml",
                compressionCodec = "svg-minified+gzip",
                originalBytes = rawBytes.size.toLong(),
                storedBytes = gzipped.size.toLong(),
                sha256 = "",
                extractedText = extractedLabels
            )
        } else {
            OptimizedBlobResult(
                storedBytesData = candidateMin,
                storedMimeType = "image/svg+xml",
                compressionCodec = if (candidateMin.size < rawBytes.size) "svg-minified" else "raw",
                originalBytes = rawBytes.size.toLong(),
                storedBytes = candidateMin.size.toLong(),
                sha256 = "",
                extractedText = extractedLabels
            )
        }
    }

    private fun optimizeRasterImage(
        rawBytes: ByteArray,
        originalMime: String,
        kind: AttachmentKind
    ): OptimizedBlobResult {
        // Safe Android Bitmap optimization (gracefully falls back in pure-JVM unit test environments)
        val androidOptimized = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return@runCatching null

            val maxEdge = if (kind == AttachmentKind.DIAGRAM) MAX_DIAGRAM_EDGE else MAX_PICTURE_EDGE
            var sampleSize = 1
            while ((srcW / sampleSize) > maxEdge * 2 || (srcH / sampleSize) > maxEdge * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
                ?: return@runCatching null

            val longest = max(decoded.width, decoded.height)
            val scaled = if (longest > maxEdge) {
                val ratio = maxEdge.toFloat() / longest.toFloat()
                val dstW = (decoded.width * ratio).roundToInt().coerceAtLeast(1)
                val dstH = (decoded.height * ratio).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, dstW, dstH, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            val finalW = scaled.width
            val finalH = scaled.height
            val quality = if (kind == AttachmentKind.DIAGRAM) 86 else 78
            val lossyOut = ByteArrayOutputStream()
            val lossyFormat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            scaled.compress(lossyFormat, quality, lossyOut)
            var bestBytes = lossyOut.toByteArray()
            var bestCodec = "webp-lossy-$quality"

            // For diagrams, also check lossless WebP on API 30+ and pick whichever is smaller
            if (kind == AttachmentKind.DIAGRAM && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val losslessOut = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, losslessOut)
                val losslessBytes = losslessOut.toByteArray()
                if (losslessBytes.isNotEmpty() && losslessBytes.size < bestBytes.size) {
                    bestBytes = losslessBytes
                    bestCodec = "webp-lossless"
                }
            }
            scaled.recycle()

            // Never inflate already-tiny images
            if (bestBytes.isNotEmpty() && bestBytes.size < rawBytes.size) {
                OptimizedBlobResult(
                    storedBytesData = bestBytes,
                    storedMimeType = "image/webp",
                    compressionCodec = bestCodec,
                    originalBytes = rawBytes.size.toLong(),
                    storedBytes = bestBytes.size.toLong(),
                    sha256 = "",
                    width = finalW,
                    height = finalH
                )
            } else {
                OptimizedBlobResult(
                    storedBytesData = rawBytes,
                    storedMimeType = originalMime,
                    compressionCodec = "raw",
                    originalBytes = rawBytes.size.toLong(),
                    storedBytes = rawBytes.size.toLong(),
                    sha256 = "",
                    width = srcW,
                    height = srcH
                )
            }
        }.getOrNull()

        if (androidOptimized != null) return androidOptimized
        return optimizeGenericBinary(rawBytes, originalMime)
    }

    private fun optimizeTextFile(rawBytes: ByteArray, mimeType: String): OptimizedBlobResult {
        val text = runCatching { rawBytes.toString(Charsets.UTF_8) }.getOrDefault("")
        val preview = text.trim().take(MAX_EXTRACTED_TEXT_CHARS)
        val gzipped = gzipBytes(rawBytes)
        return if (gzipped.size < (rawBytes.size * 0.92).toInt()) {
            OptimizedBlobResult(
                storedBytesData = gzipped,
                storedMimeType = mimeType,
                compressionCodec = "gzip",
                originalBytes = rawBytes.size.toLong(),
                storedBytes = gzipped.size.toLong(),
                sha256 = "",
                extractedText = preview
            )
        } else {
            OptimizedBlobResult(
                storedBytesData = rawBytes,
                storedMimeType = mimeType,
                compressionCodec = "raw",
                originalBytes = rawBytes.size.toLong(),
                storedBytes = rawBytes.size.toLong(),
                sha256 = "",
                extractedText = preview
            )
        }
    }

    private fun optimizeGenericBinary(rawBytes: ByteArray, mimeType: String): OptimizedBlobResult {
        val gzipped = gzipBytes(rawBytes)
        return if (gzipped.size < (rawBytes.size * 0.95).toInt()) {
            OptimizedBlobResult(
                storedBytesData = gzipped,
                storedMimeType = mimeType,
                compressionCodec = "gzip",
                originalBytes = rawBytes.size.toLong(),
                storedBytes = gzipped.size.toLong(),
                sha256 = ""
            )
        } else {
            OptimizedBlobResult(
                storedBytesData = rawBytes,
                storedMimeType = mimeType,
                compressionCodec = "raw",
                originalBytes = rawBytes.size.toLong(),
                storedBytes = rawBytes.size.toLong(),
                sha256 = ""
            )
        }
    }

    private fun isTextLike(mime: String, ext: String): Boolean =
        mime.startsWith("text/") ||
            mime in setOf("application/json", "application/xml", "application/yaml", "application/x-yaml", "application/javascript") ||
            ext in TEXT_EXTENSIONS

    private fun guessMimeFromName(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "svg" -> "image/svg+xml"
        "pdf" -> "application/pdf"
        "json" -> "application/json"
        "md", "markdown" -> "text/markdown"
        "csv" -> "text/csv"
        "mmd", "mermaid", "txt", "log", "yaml", "yml", "xml", "drawio", "excalidraw" -> "text/plain"
        else -> "application/octet-stream"
    }

    private fun gzipBytes(input: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        object : GZIPOutputStream(baos) {
            init {
                def.setLevel(Deflater.BEST_COMPRESSION)
            }
        }.use { gz ->
            gz.write(input)
        }
        return baos.toByteArray()
    }

    private fun gunzipBytes(input: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(input)).use { it.readBytes() }

    private fun sha256BytesHex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }
}
