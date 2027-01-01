package com.arzumani.hmdroid.sdk

import kotlinx.serialization.json.JsonObject
import java.net.URI

class AppClient internal constructor(
    val base: URI,
    private val transport: Transport,
    private val send: (WireRequest) -> WireResponse,
    internal val resolveReference: ((String) -> JsonObject)? = null,
    private val carriedContract: AppContract? = null
) {
    fun contract(): AppContract = carriedContract ?: AppContract.parse(
        transport.execute(WireRequest("GET", relative(base, ".well-known/hm-app.json"))).success().body, base)

    fun withCarriedContract(contract: AppContract) = AppClient(base, transport, send, resolveReference, contract)

    internal fun exchangeFrozen(method: String, path: URI, form: JsonObject, headers: Map<String, String>, timeout: java.time.Duration): WireResponse {
        val target = resourcePath(base, path.toASCIIString())
        return try { send(WireRequest(method, target, body = if (method == "DELETE") null else form.toString().toByteArray(),
            headers = headers, timeout = timeout)) }
        catch (failure: HttpException) { WireResponse(failure.status, failure.responseBody, failure.headers) }
    }

    fun request(method: String, path: String, body: JsonObject? = null, parameters: Map<String, String> = emptyMap()): JsonObject? =
        request(method, query(relative(base, path), parameters), body)

    internal fun requestAction(method: String, path: String, body: JsonObject?, parameters: Map<String, String>): JsonObject? =
        request(method, query(resourcePath(base, path), parameters), body)

    private fun request(method: String, endpoint: URI, body: JsonObject?): JsonObject? {
        val response = send(WireRequest(method, endpoint, body = body?.toString()?.toByteArray(),
            timeout = if (method == "GET") null else java.time.Duration.ofSeconds(120))).success()
        return if (response.status == 204) null else parseObject(response.body)
    }

    /** Structured outbox answers preserve status, ETag and Location, including conflicts. */
    fun exchange(method: String, path: String, body: JsonObject? = null,
        headers: Map<String, String> = emptyMap(), bytes: ByteArray? = null,
        contentType: String = "application/json", stream: WireBody? = null, timeout: java.time.Duration? = null,
        parameters: Map<String, String> = emptyMap()): WireResponse {
        return try { send(WireRequest(method, query(relative(base, path), parameters), body = bytes ?: body?.toString()?.toByteArray(),
            contentType = contentType, headers = headers, stream = stream, timeout = timeout)) }
        catch (error: HttpException) {
            if (error.status !in setOf(409, 410, 412)) throw error
            WireResponse(error.status, error.responseBody, error.headers)
        }
    }

    companion object {
        fun standalone(server: URI, deviceToken: String? = null, transport: Transport = HttpTransport()): AppClient {
            require(server.scheme in listOf("http", "https") && server.host != null
                && server.userInfo == null && server.query == null && server.fragment == null)
            val root = URI("${server.scheme}://${server.rawAuthority}/")
            val path = server.rawPath.trim('/')
            val base = if (path.isEmpty()) root else relative(root, "$path/")
            require(deviceToken == null || (deviceToken.isNotBlank() && deviceToken.none(Char::isISOControl)))
            return AppClient(base, transport, send = { request ->
                transport.execute(WireRequest(request.method, request.uri, deviceToken, request.body, request.contentType, request.timeout, request.stream, request.headers, request.download)).success()
            })
        }
    }
}
