package com.nimrod.mirrorkiosk

/** How the app names itself on the web. Pure, so it is unit-tested (Kiosk needs Android to load). */
object AppName {
    /**
     * The name the app's own downloads go out under (every HttpURLConnection reads "http.agent"). Android's default, "Dalvik/2.1.0
     * (Linux; U; Android 6.0.1; ...)", is refused by some sites' Akamai front ends with 403: NOAA's radar at opengeo.ncep.noaa.gov did,
     * so the native radar map never got a single scan on the mirror (found Nov 29). Says what the app is and where it lives, nothing
     * about the house or its owner.
     */
    fun userAgent(version: String, android: String): String = "GlassPanes-Mirror/$version (Android $android; +https://github.com/git-nimrod/glass-panes)"

}
