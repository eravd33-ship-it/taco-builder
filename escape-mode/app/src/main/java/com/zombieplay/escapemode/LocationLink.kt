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

    /** What [lookup] found: the location, or else a name/address to search for (geocode). */
    data class Lookup(val result: Result?, val query: String?)

    /** [lookup] without the name fallback. Blocking: call off the main thread. */
    fun resolve(text: String): Result? = lookup(text).result

    /**
     * Like [parseOffline]; for short links follows the redirects and reads the page to find the
     * location. If there is none, returns a place name or address found on the way, to geocode.
     * Blocking: call off the main thread.
     */
    fun lookup(text: String): Lookup {
        parseOffline(text)?.let { return Lookup(it, null) }
        var query = placeQuery(text)
        val start = findUrl(text) ?: return Lookup(null, query)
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
                    parseOffline(url)?.let { r -> return Lookup(r.copy(name = name ?: r.name), null) }
                    if (query == null) query = placeQuery(url)
                } else {
                    if (code != 200) return Lookup(null, query)
                    val body = conn.inputStream.bufferedReader().use { r ->
                        val sb = StringBuilder()
                        val buf = CharArray(64 * 1024)
                        while (sb.length < 1_500_000) {
                            val n = r.read(buf)
                            if (n < 0) break
                            sb.append(buf, 0, n)
                        }
                        sb.toString()
                    }.replace("&amp;", "&")
                    val pageName = name ?: guessName(url, decode(url)) ?: pageTitle(body)
                    (parseOffline(body) ?: parseAppState(body))?.let { r -> return Lookup(r.copy(name = pageName), null) }
                    return Lookup(null, query ?: pageTitle(body))
                }
            } finally {
                conn.disconnect()
            }
        }
        return Lookup(null, query)
    }

    /**
     * A place name or address in the text, to search for when it has no coordinates:
     * q=/query= values, /maps/place/NAME, the name line of shared text, or the text itself
     * when it is not a link ("דיזנגוף סנטר", "דיזנגוף 50 תל אביב").
     */
    fun placeQuery(text: String): String? {
        val decoded = decode(text)
        Regex("[?&](?:q|query|destination|daddr)=([^&#]+)").findAll(decoded)
            .map { it.groupValues[1].replace('+', ' ').trim() }
            .firstOrNull { it.isNotBlank() && PLAIN.find(it) == null }
            ?.let { return it }
        Regex("/maps/(?:place|search)/([^/@?]+)").find(decoded)?.let {
            val n = it.groupValues[1].replace('+', ' ').trim()
            if (n.isNotBlank() && PLAIN.find(n) == null) return n
        }
        guessName(text, decoded)?.let { return it }
        if (URL_RE.find(text) == null) {
            val t = text.trim()
            if (t.length in 2..150) return t
        }
        return null
    }

    /** Google Maps pages keep the map center as [[[zoom, lng, lat]... in their start-up data. */
    fun parseAppState(body: String): Result? {
        val m = Regex("\\[\\[\\[-?\\d+(?:\\.\\d+)?,(-?\\d{1,3}\\.\\d+),(-?\\d{1,3}\\.\\d+)\\]").find(body) ?: return null
        val p = point(m.groupValues[2], m.groupValues[1]) ?: return null
        return Result(p.first, p.second, null)
    }

    /** The place from the page's og:title, e.g. "Dizengoff Center · Dizengoff St 50, Tel Aviv". */
    private fun pageTitle(body: String): String? {
        val t = Regex("<meta[^>]+content=\"([^\"]+)\"[^>]+property=\"og:title\"").find(body)?.groupValues?.get(1)
            ?: Regex("<meta[^>]+property=\"og:title\"[^>]+content=\"([^\"]+)\"").find(body)?.groupValues?.get(1)
            ?: return null
        val clean = t.substringBefore(" · ").removeSuffix(" - Google Maps").trim()
        return clean.takeIf { it.isNotBlank() && !it.equals("Google Maps", true) }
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
