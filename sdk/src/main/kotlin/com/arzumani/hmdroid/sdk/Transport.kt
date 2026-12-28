package com.arzumani.hmdroid.sdk

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URI
import java.time.Duration
import java.util.concurrent.TimeUnit

/** These deliberately have no generated toString that could disclose credentials. */
class WireRequest(val method: String, val uri: URI, val bearer: String? = null,
    val body: ByteArray? = null, val contentType: String = "application/json", val timeout: Duration? = null,
    val stream: WireBody? = null, val headers: Map<String, String> = emptyMap(),
    val download: ResourceDownload? = null)
/** A private destination and the declared length; JSON responses keep their existing small bound.
 * Without a declared length the answer's own is used for [progress], and [limit] bounds it. */
class ResourceDownload(val file: java.io.File, val bytes: Long?, val limit: Long = Long.MAX_VALUE, val control: DownloadControl? = null,
    val progress: (Long, Long?) -> Unit = { _, _ -> }) { init { require(bytes == null || bytes >= 0) } }
/** Stops a transfer from another thread, also while it waits for the next byte. */
class DownloadControl {
    private var stop: (() -> Unit)? = null
    @Volatile var cancelled = false; private set
    @Synchronized fun cancel() { cancelled = true; stop?.invoke() }
    @Synchronized internal fun attach(action: () -> Unit) { stop = action; if (cancelled) action() }
}
/** Reopen the immutable source for each authorized attempt. Never retain a consumed stream. */
interface WireBody {
    val length: Long
    fun writeTo(output: java.io.OutputStream)
}
class WireResponse(val status: Int, val body: ByteArray, val headers: Map<String, String> = emptyMap()) {
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, true) }?.value
    /** The revision in a write's `ETag: "<rev>"`; null when there is no tag. Cloudflare compresses
     * answers away from home and marks the tag weak, `W/"<rev>"`: the same revision (hmobile#443).
     * If-Match is built from the number and stays strong. */
    fun revision(): Long? = header("ETag")?.let {
        Regex("(?:W/)?\"([0-9]+)\"").matchEntire(it)?.groupValues?.get(1)?.toLongOrNull() ?: throw ProtocolException("Invalid write revision")
    }
}
fun interface Transport { fun execute(request: WireRequest): WireResponse }

/** Blocking API: call from a worker, never Android's main thread. No cookies or redirects. */
class HttpTransport(private val timeout: Duration = Duration.ofSeconds(40), private val silence: Duration = Duration.ofSeconds(30)) : Transport {
    init { require(!timeout.isNegative && !timeout.isZero) }
    private val client = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(minOf(timeout, Duration.ofSeconds(30)))
        .callTimeout(timeout).build()

    override fun execute(request: WireRequest): WireResponse {
        val body = request.stream?.let { source -> object : RequestBody() {
            override fun contentType() = request.contentType.toMediaType()
            override fun contentLength() = source.length
            override fun writeTo(sink: okio.BufferedSink) = source.writeTo(sink.outputStream())
        } } ?: request.body?.toRequestBody(request.contentType.toMediaType())
            ?: if (request.method in listOf("POST", "PUT", "PATCH")) ByteArray(0).toRequestBody() else null
        val builder = Request.Builder().url(request.uri.toASCIIString()).method(request.method, body)
            .header("Accept", "application/json")
            // An app answers its items and messages in the language asked for (§13).
            .header("Accept-Language", java.util.Locale.getDefault().toLanguageTag())
            // The pinned mock speaks HTTP/1.0 without Connection: close. Avoid stale
            // socket reuse without enabling ambiguous POST/refresh replay.
            .header("Connection", "close")
        request.headers.forEach { (key, value) ->
            require(key in setOf("Idempotency-Key", "If-Match", "X-HM-Board"))
            builder.header(key, value)
        }
        request.bearer?.let { builder.header("Authorization", "Bearer $it") }
        try {
            val selected = request.timeout?.let {
                require(!it.isZero && !it.isNegative)
                // A long transfer may take its whole time, but not stand still: silence ends it as anywhere else.
                client.newBuilder().readTimeout(if (request.download != null) minOf(it, silence) else it).callTimeout(it).build()
            } ?: client
            val call = selected.newCall(builder.build())
            request.download?.control?.attach(call::cancel)
            call.execute().use { response ->
                request.download?.takeIf { response.code in 200..299 }?.let { download ->
                    response.body!!.byteStream().use { input -> java.io.FileOutputStream(download.file).use { output ->
                        val buffer = ByteArray(64 * 1024); var size = 0L
                        val expected = download.bytes ?: response.body!!.contentLength().takeIf { it >= 0 }
                        download.progress(0, expected)
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                            val n = input.read(buffer); if (n < 0) break
                            size += n; if (size > (expected ?: download.limit) || size > download.limit) throw ProtocolException("Resource exceeds declared length")
                            output.write(buffer, 0, n)
                            download.progress(size, expected)
                        }
                        if (expected != null && size != expected) throw ProtocolException("Resource length mismatch")
                        output.fd.sync()
                    } }
                    return WireResponse(response.code, ByteArray(0), response.headers.toMultimap().mapValues { it.value.last() })
                }
                val bytes = response.body?.byteStream()?.use { it.readNBytes(MAX_RESPONSE_BYTES + 1) } ?: ByteArray(0)
                if (bytes.size > MAX_RESPONSE_BYTES) throw ProtocolException("Response exceeds SDK limit")
                return WireResponse(response.code, bytes, response.headers.toMultimap().mapValues { it.value.last() })
            }
        } catch (error: IOException) { throw IOException("HMC transport failed (${error.javaClass.simpleName})") }
    }

    companion object { const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024 }
}

/** The body is available for structured 502 fresh-state handling, but never printed. */
class HttpException(val status: Int, val responseBody: ByteArray, val headers: Map<String, String> = emptyMap()) : Exception("HTTP $status")
internal fun WireResponse.success(): WireResponse {
    if (status !in 200..299) throw HttpException(status, body, headers)
    return this
}
