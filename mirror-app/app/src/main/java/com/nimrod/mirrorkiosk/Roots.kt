package com.nimrod.mirrorkiosk

import android.content.Context
import android.os.Build
import dev.glassworks.sendspin.WsClient
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Android 6 does not trust ISRG Root X1, the Let's Encrypt root that most web sites now end at (ESPN's team logos, for one), so the
 * app's own downloads (pictures, logos) failed where the browser engine, with its own list, had no trouble. This adds that one root
 * (res/raw/isrg_root_x1.crt, SHA-256 96:BC:EC:06:...:DF:08:C6) to Android's own list for the app's HTTPS connections and its
 * websocket to Home Assistant (WsClient opens raw TLS sockets, which do not go through HttpsURLConnection's default). Nothing is
 * taken away: every certificate Android trusts is still trusted, and the browser engine is not touched. [DatedTrust] keeps https
 * working while Android's clock is stuck in 1970.
 */
object Roots {
    @Volatile private var done = false

    fun install(ctx: Context) {
        if (done) return
        done = true
        try {
            val cf = CertificateFactory.getInstance("X.509")
            val isrg = ctx.resources.openRawResource(R.raw.isrg_root_x1).use { cf.generateCertificate(it) as X509Certificate }
            val system = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
                .trustManagers.filterIsInstance<X509TrustManager>().first()
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                system.acceptedIssuers.forEachIndexed { i, c -> setCertificateEntry("system-$i", c) }
                setCertificateEntry("isrg-root-x1", isrg)
            }
            val merged = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
                .trustManagers.filterIsInstance<X509TrustManager>().first()
            // Android 7 and newer also check the host inside their own trust manager, so that one is not wrapped
            val trust = if (Build.VERSION.SDK_INT < 24) DatedTrust(merged, { System.currentTimeMillis() }, { ClockFix.offsetMs }) else merged
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trust), null) }
            HttpsURLConnection.setDefaultSSLSocketFactory(ssl.socketFactory)
            WsClient.tlsSocketFactory = ssl.socketFactory
            Kiosk.log("roots", "Let's Encrypt root added (" + system.acceptedIssuers.size + " system roots kept)")
        } catch (e: Exception) {
            Kiosk.log("roots", "could not add the Let's Encrypt root: " + e.javaClass.simpleName)
        }
    }
}
