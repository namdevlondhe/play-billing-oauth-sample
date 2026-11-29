package dev.namdev.billingoauth.auth

import java.net.URLDecoder
import java.net.URLEncoder

data class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
) {
    /** The form fields of an `application/x-www-form-urlencoded` body. */
    val form: Map<String, String> get() = body?.let(::parseQuery).orEmpty()
}

data class HttpResponse(val status: Int, val body: String) {
    val isSuccess: Boolean get() = status in SUCCESS
}

private val SUCCESS = 200..299

/** The one network call the auth code needs. Implementations throw [java.io.IOException] when offline. */
fun interface HttpTransport {
    suspend fun execute(request: HttpRequest): HttpResponse
}

fun formRequest(url: String, fields: Map<String, String>) = HttpRequest(
    method = "POST",
    url = url,
    headers = mapOf("Content-Type" to "application/x-www-form-urlencoded", "Accept" to "application/json"),
    body = encodeQuery(fields),
)

/** RFC 3986 encoding: a space is `%20`, never `+`. */
fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

fun encodeQuery(fields: Map<String, String>): String =
    fields.entries.joinToString("&") { (key, value) -> "${encode(key)}=${encode(value)}" }

fun parseQuery(query: String): Map<String, String> = query.split('&')
    .filter { it.isNotEmpty() }
    .associate { pair ->
        val key = pair.substringBefore('=')
        val value = pair.substringAfter('=', "")
        URLDecoder.decode(key, Charsets.UTF_8) to URLDecoder.decode(value, Charsets.UTF_8)
    }
