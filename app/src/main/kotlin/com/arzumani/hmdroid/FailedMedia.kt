package com.arzumani.hmdroid

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

internal val UploadRow.canReviewMedia: Boolean
    get() = state == "failed" && compatibleParent == null && (mime.startsWith("image/") || mime.startsWith("video/"))

internal val UploadRow.canConvertMedia: Boolean
    get() = canReviewMedia && (mime.startsWith("image/") || mime == "video/3gpp")

private const val COMPATIBLE_SOURCE = "android-compatible:"
internal val UploadRow.compatibleParent: String?
    get() = if (source.startsWith(COMPATIBLE_SOURCE)) source.removePrefix(COMPATIBLE_SOURCE).substringBefore(':') else null
internal fun compatibleSource(original: UploadRow, attempt: String) = COMPATIBLE_SOURCE + original.id + ":" + attempt

internal object FailedMedia {
    fun preview(original: File, mediaType: String): Bitmap = if (mediaType.startsWith("image/")) {
        image(original, preview = true)
    } else {
        MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(original.path)
            retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 640)
                ?: throw IOException("The video has no readable preview")
        }
    }

    fun convert(original: File, mediaType: String, output: File) {
        if (mediaType.startsWith("image/")) {
            val bitmap = image(original, preview = false)
            try {
                output.outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it))
                    it.fd.sync()
                }
            } finally { bitmap.recycle() }
        } else {
            require(mediaType == "video/3gpp")
            remux(original, output)
        }
    }

    private fun image(original: File, preview: Boolean): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(original)) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            val scale = if (preview) min(1.0, 1200.0 / max(width, height)) else 1.0
            // Do not resize a recovery copy silently. Decode in software only within the tested budget.
            if (!preview && width.toLong() * height > 32_000_000L) throw IOException("The original is too large to convert")
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            if (scale < 1.0) decoder.setTargetSize(max(1, (width * scale).toInt()), max(1, (height * scale).toInt()))
        }

    private fun remux(original: File, output: File) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(original.path)
            val formats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            require(formats.any { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true })
            val mux = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val tracks = formats.mapIndexed { index, format ->
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    require(mime.startsWith("audio/") || mime.startsWith("video/"))
                    if (mime.startsWith("video/") && format.containsKey(MediaFormat.KEY_ROTATION)) {
                        mux.setOrientationHint(format.getInteger(MediaFormat.KEY_ROTATION))
                        format.removeKey(MediaFormat.KEY_ROTATION)
                    }
                    extractor.selectTrack(index)
                    mux.addTrack(format)
                }
                mux.start()
                var buffer = ByteBuffer.allocateDirect(64 * 1024)
                val info = MediaCodec.BufferInfo()
                var written = 0
                while (extractor.sampleTrackIndex >= 0) {
                    val size = extractor.sampleSize
                    val flags = extractor.sampleFlags
                    require(size in 1..(16L * 1024 * 1024) &&
                        flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) == 0)
                    if (Thread.currentThread().isInterrupted) throw UploadStopped()
                    if (buffer.capacity() < size) buffer = ByteBuffer.allocateDirect(size.toInt())
                    buffer.clear()
                    check(extractor.readSampleData(buffer, 0).toLong() == size)
                    val keyFrame = if (flags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    info.set(0, size.toInt(), extractor.sampleTime, keyFrame)
                    mux.writeSampleData(tracks[extractor.sampleTrackIndex], buffer, info)
                    written++
                    extractor.advance()
                }
                check(written > 0)
                mux.stop()
            } finally { mux.release() }
        } finally { extractor.release() }
    }
}
