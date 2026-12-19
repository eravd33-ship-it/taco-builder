package com.zombieplay.escapemode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LocationLinkTest {

    private fun check(text: String, lat: Double, lng: Double, name: String? = null, tol: Double = 0.0005) {
        val r = LocationLink.parseOffline(text)
        assertNotNull("no location in: $text", r)
        assertEquals(lat, r!!.lat, tol)
        assertEquals(lng, r.lng, tol)
        if (name != null) assertEquals(name, r.name)
    }

    @Test fun googlePlaceLinkPrefersPinOverView() = check(
        "https://www.google.com/maps/place/Dizengoff+Center/@32.0740,34.7700,17z/data=!3m1!4b1!4m6!3m5!1s0x0:0x0!8m2!3d32.0755!4d34.7754",
        32.0755, 34.7754, "Dizengoff Center",
    )

    @Test fun googleViewOnly() = check("https://www.google.com/maps/@32.0745,34.792,16z", 32.0745, 34.792)

    @Test fun googleQuery() = check("https://maps.google.com/?q=32.0712,34.7868", 32.0712, 34.7868)

    @Test fun googleSearchApi() = check("https://www.google.com/maps/search/?api=1&query=32.1123%2C34.7958", 32.1123, 34.7958)

    @Test fun hebrewPlaceName() = check(
        "https://www.google.com/maps/place/%D7%93%D7%99%D7%96%D7%A0%D7%92%D7%95%D7%A3+%D7%A1%D7%A0%D7%98%D7%A8/@32.0755,34.7754,17z",
        32.0755, 34.7754, "דיזנגוף סנטר",
    )

    @Test fun sharedTextNameFromFirstLine() = check(
        "נמל תל אביב\nhttps://www.google.com/maps/@32.0975,34.7735,15z", 32.0975, 34.7735, "נמל תל אביב",
    )

    @Test fun consentWrappedLink() = check(
        "https://consent.google.com/m?continue=https://www.google.com/maps/place/X/%4032.0755,34.7754,17z/data%3D!3d32.0756!4d34.7753",
        32.0756, 34.7753,
    )

    @Test fun wazeLl() = check("https://waze.com/ul?ll=32.0755%2C34.7754&navigate=yes", 32.0755, 34.7754)

    @Test fun wazeLiveMap() = check("https://www.waze.com/live-map/directions?to=ll.32.0755%2C34.7754", 32.0755, 34.7754)

    @Test fun geohashWikipediaExample() {
        val (lat, lng) = LocationLink.geohashDecode("u4pruydqqvj")
        assertEquals(57.64911, lat, 0.00001)
        assertEquals(10.40744, lng, 0.00001)
    }

    @Test fun wazeGeohash() = check(
        "Use Waze to drive to Dizengoff Center: https://waze.com/ul/hsv8wrr4tmd", 32.0755, 34.7754, "Dizengoff Center",
    )

    @Test fun geoUri() = check("geo:32.0755,34.7754?q=32.0755,34.7754(Dizengoff)", 32.0755, 34.7754)

    @Test fun plainCoordinates() = check("32.0755, 34.7754", 32.0755, 34.7754)

    @Test fun staticMapInPage() = check(
        "<meta content=\"https://maps.google.com/maps/api/staticmap?center=32.0755%2C34.7754&amp;zoom=15\">",
        32.0755, 34.7754,
    )

    @Test fun shortLinkNeedsNetwork() {
        assertNull(LocationLink.parseOffline("https://maps.app.goo.gl/AbCdEf123"))
        assertEquals("https://maps.app.goo.gl/AbCdEf123", LocationLink.findUrl("דיזנגוף https://maps.app.goo.gl/AbCdEf123"))
    }

    @Test fun nothing() = assertNull(LocationLink.parseOffline("hello there"))

    @Test fun queryFromAddressLink() =
        assertEquals("Dizengoff Center, Tel Aviv", LocationLink.placeQuery("https://maps.google.com/?q=Dizengoff+Center,+Tel+Aviv&ftid=0x1:0x2"))

    @Test fun queryFromPlaceLinkWithoutCoordinates() =
        assertEquals("Dizengoff Center", LocationLink.placeQuery("https://www.google.com/maps/place/Dizengoff+Center/data=!4m2!3m1!1s0x151d4b9f:0x2"))

    @Test fun queryFromSharedText() =
        assertEquals("דיזנגוף סנטר", LocationLink.placeQuery("דיזנגוף סנטר\nhttps://maps.app.goo.gl/AbCdEf123"))

    @Test fun queryFromTypedName() = assertEquals("דיזנגוף 50 תל אביב", LocationLink.placeQuery("  דיזנגוף 50 תל אביב "))

    @Test fun noQueryInBareShortLink() = assertNull(LocationLink.placeQuery("https://maps.app.goo.gl/AbCdEf123"))

    @Test fun lookupWithoutLinkNeedsNoNetwork() {
        val r = LocationLink.lookup("מרכז עזריאלי")
        assertNull(r.result)
        assertEquals("מרכז עזריאלי", r.query)
    }

    @Test fun appStateCenter() {
        val r = LocationLink.parseAppState("window.APP_INITIALIZATION_STATE=[[[1752.3,34.7754,32.0755],[0,0,0],[1024,768],13.1]")
        assertNotNull(r)
        assertEquals(32.0755, r!!.lat, 0.00001)
        assertEquals(34.7754, r.lng, 0.00001)
    }
}
