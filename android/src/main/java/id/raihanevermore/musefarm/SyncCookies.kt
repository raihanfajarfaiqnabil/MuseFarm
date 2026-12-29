package id.raihanevermore.musefarm

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

// Bentuk cookie sama dengan SavedCookie di Windows.

/** Membaca satu baris dari `CookieManagerCompat.getCookieInfo`. */
internal fun parseCookie(line: String): JSONObject? {
    val parts = line.split(';').map { it.trim() }
    val pair = parts.first()
    if ('=' !in pair) return null
    val attributes = parts.drop(1).associate {
        it.substringBefore('=').trim().lowercase() to it.substringAfter('=', "").trim()
    }
    val expires = attributes["expires"]?.let {
        runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() }.getOrNull()
    }
    return JSONObject().put("name", pair.substringBefore('=')).put("value", pair.substringAfter('='))
        .put("domain", attributes["domain"]?.ifEmpty { null } ?: "muse.ai")
        .put("path", attributes["path"]?.ifEmpty { null } ?: "/")
        .put("secure", "secure" in attributes).put("http_only", "httponly" in attributes)
        .put("expires", expires ?: JSONObject.NULL)
}

/** Baris `Set-Cookie`. `null` bila cookie bukan milik muse.ai atau tidak aman ditulis. */
internal fun setCookieLine(cookie: JSONObject): String? {
    val name = cookie.getString("name")
    val value = cookie.getString("value")
    val domain = cookie.getString("domain")
    val path = cookie.getString("path")
    val host = domain.removePrefix(".")
    if (host != "muse.ai" && !host.endsWith(".muse.ai")) return null
    if (listOf(name, value, domain, path).any { field -> field.any { it == ';' || it.isISOControl() } }) return null
    return buildString {
        append(name).append('=').append(value).append("; Path=").append(path)
        // Tanpa titik di depan berarti cookie hanya untuk host itu.
        if (domain.startsWith(".")) append("; Domain=").append(domain)
        if (cookie.getBoolean("secure")) append("; Secure")
        if (cookie.getBoolean("http_only")) append("; HttpOnly")
        if (!cookie.isNull("expires")) {
            val at = Instant.ofEpochSecond(cookie.getLong("expires")).atZone(ZoneOffset.UTC)
            append("; Expires=").append(DateTimeFormatter.RFC_1123_DATE_TIME.format(at))
        }
    }
}
