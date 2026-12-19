package com.zombieplay.escapemode

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

/**
 * Finds a location in a link or in shared text:
 * Google Maps (full links and maps.app.goo.gl short links), Waze, geo: links,
 * or plain coordinates like "32.0755, 34.7754".
 * Plain Kotlin/Java only, so it can be unit-tested off the phone.
 */
object LocationLink {

    data class Result(val lat: Double, val lng: Double, val name: String?)

    private const val NUM = "(-?\\d{1,3}\\.\\d+)"

    // Most precise first: a place pin, then explicit query/center values, then the map view.
    private val PATTERNS = listOf(
        Regex("!3d$NUM!4d$NUM"),
        Regex("[?&/](?:q|query|ll|sll|destination|daddr|center|markers|loc|to)[=:]$NUM\\s*,\\s*$NUM"),
        Regex("@$NUM,$NUM"),
        Regex("geo:$NUM,$NUM"),
        Regex("ll\\.$NUM,$NUM"),
    )
    private val PLAIN = Regex("(?<![\\d.])$NUM\\s*,\\s*$NUM(?![\\d.])")
    private val WAZE_GEOHASH = Regex("waze\\.com/ul/h([0-9b-hjkmnp-z]{5,12})", RegexOption.IGNORE_CASE)
    private val URL_RE = Regex("(?:https?://|geo:)\\S+", RegexOption.IGNORE_CASE)

    fun findUrl(text: String): String? = URL_RE.find(text)?.value?.trimEnd('.', ',', ')', '"', '\'')

    /** Without the network. Returns null if the text has no location in it (e.g. a short link). */
    fun parseOffline(text: String): Result? {
        val decoded = decode(text)
        val name = guessName(text, decoded)
        for (re in PATTERNS) {
            for (m in re.findAll(decoded)) {
                point(m.groupValues[1], m.groupValues[2])?.let { return Result(it.first, it.second, name) }
            }
        }
        WAZE_GEOHASH.find(decoded)?.let { m ->
            val (lat, lng) = geohashDecode(m.groupValues[1].lowercase())
            return Result(lat, lng, name)
        }
        // Plain coordinates, but not numbers that are part of a link we could not read.
        val withoutUrls = URL_RE.replace(decoded, " ")
        for (m in PLAIN.findAll(withoutUrls)) {
            point(m.groupValues[1], m.groupValues[2])?.let { return Result(it.first, it.second, name) }
        }
        return null
    }

    /**
     * Like [parseOffline], and for short links follows the redirects (and as a last resort reads
     * the page) to find the location. Blocking: call off the main thread.
     */
    fun resolve(text: String): Result? {
        parseOffline(text)?.let { return it }
        val start = findUrl(text) ?: return null
        val name = guessName(text, decode(text))
        var url = start
        repeat(8) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Mobile")
                setRequestProperty("Accept-Language", "he,en")
            }
            try {
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                if (code in 300..399 && location != null) {
                    url = URL(URL(url), location).toString()
                    parseOffline(url)?.let { r -> return r.copy(name = name ?: r.name) }
                } else {
                    if (code != 200) return null
                    // The page itself usually carries the place, e.g. in its preview image link.
                    val body = conn.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(400_000)
                        val n = r.read(buf)
                        if (n > 0) String(buf, 0, n) else ""
                    }
                    val r = parseOffline(body.replace("&amp;", "&")) ?: return null
                    return r.copy(name = name ?: guessName(url, decode(url)))
                }
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    private fun point(a: String, b: String): Pair<Double, Double>? {
        val lat = a.toDoubleOrNull() ?: return null
        val lng = b.toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
        if (lat == 0.0 && lng == 0.0) return null
        return lat to lng
    }

    /** URL-decodes (twice, for links wrapped inside other links). */
    private fun decode(text: String): String {
        var s = text
        repeat(2) {
            s = try {
                URLDecoder.decode(s.replace("%(?![0-9a-fA-F]{2})".toRegex(), "%25"), "UTF-8")
            } catch (e: Exception) {
                s
            }
        }
        return s
    }

    /** A place name from the shared text ("Dizengoff Center\nhttps://...") or from a /maps/place/ link. */
    private fun guessName(original: String, decoded: String): String? {
        val url = URL_RE.find(original)
        if (url != null && url.range.first > 0) {
            var before = original.substring(0, url.range.first).trim().lines().lastOrNull { it.isNotBlank() }?.trim()
            if (before != null) {
                before = before.trimEnd(':', ' ', '-')
                // Waze: "Use Waze to drive to X:" / "...אל X:"
                Regex("(?:drive to|navigate to|נסוע אל|לנסוע אל|אל)\\s+(.+)$").find(before)?.let { before = it.groupValues[1] }
                if (before!!.isNotBlank() && before!!.length <= 60) return before
            }
        }
        Regex("/maps/place/([^/@?]+)").find(decoded)?.let { m ->
            val n = m.groupValues[1].replace('+', ' ').trim()
            if (n.isNotBlank() && !PLAIN.matches(n)) return n.substringBefore(',').trim()
        }
        return null
    }

    private const val BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz"

    /** Center of a geohash cell (Waze short links are geohashes). */
    fun geohashDecode(hash: String): Pair<Double, Double> {
        var latLo = -90.0; var latHi = 90.0
        var lngLo = -180.0; var lngHi = 180.0
        var even = true
        for (c in hash) {
            val v = BASE32.indexOf(c)
            if (v < 0) break
            for (bit in 4 downTo 0) {
                val on = (v shr bit) and 1 == 1
                if (even) {
                    val mid = (lngLo + lngHi) / 2
                    if (on) lngLo = mid else lngHi = mid
                } else {
                    val mid = (latLo + latHi) / 2
                    if (on) latLo = mid else latHi = mid
                }
                even = !even
            }
        }
        return (latLo + latHi) / 2 to (lngLo + lngHi) / 2
    }
}
