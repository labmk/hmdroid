package com.arzumani.hmdroid.sdk

import java.net.URI

object ClientAddress {
    fun parse(raw: String): URI? = runCatching {
        val input = raw.trim()
        require(input.isNotEmpty() && input.none { it.isWhitespace() || it.isISOControl() })
        val url = URI(if ("://" in input) input else "https://$input")
        val scheme = url.scheme?.lowercase()
        require(scheme in listOf("https", "http") && !url.host.isNullOrEmpty()
            && url.userInfo == null && url.query == null && url.fragment == null
            && url.path in listOf("", "/") && (url.port == -1 || url.port in 1..65535))
        val port = if ((scheme == "https" && url.port == 443) || (scheme == "http" && url.port == 80)) -1 else url.port
        URI(scheme, null, url.host.lowercase(), port, "/", null, null)
    }.getOrNull()
}

/** Cookies do not isolate ports. Apply the full origin boundary to every browser request. */
class BrowserPolicy(server: URI) {
    private val server = origin(server)
    fun sameOrigin(url: URI): Boolean = url.scheme == server.scheme && url.host?.lowercase() == server.host.lowercase()
        && port(url) == port(server) && url.userInfo == null
    fun allows(url: URI): Boolean = sameOrigin(url)
        && url.normalize().path.orEmpty().split('/').filter { it.isNotEmpty() }.joinToString("/", "/") !in lifecycle
    // Fragments are valid browser destinations; they are never sent as credentials or resource headers.
    private fun port(url: URI) = if (url.port != -1) url.port else if (url.scheme == "https") 443 else 80
    private val lifecycle = setOf("/_hmc/api/login", "/_hmc/api/refresh", "/_hmc/api/logout",
        "/_hmc/api/account/passphrase", "/_hmc/login", "/_hmc/logout")
}
