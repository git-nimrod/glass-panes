package com.nimrod.mirrorkiosk

import java.security.GeneralSecurityException
import java.security.cert.CertPathBuilder
import java.security.cert.CertStore
import java.security.cert.CertificateException
import java.security.cert.CollectionCertStoreParameters
import java.security.cert.PKIXBuilderParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509CertSelector
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.X509TrustManager

/**
 * Https while Android's clock is stuck in 1970. A mirror has no clock battery, so after every power cut each site's certificate
 * looked "not valid until" some later year and every https picture failed (team logos, radar), although ClockFix already knew the
 * right time from Home Assistant. [base] always decides first. Only when it refuses, the clock is known to be behind ([offset] > 0,
 * from ClockFix) and a certificate really is "from the future" by that clock, the same chain is checked again against the same
 * roots at the right time. Everything else about the check stays: signatures, a trusted root, expiry, and use as a web server. The
 * host name is checked by the connection itself, not here.
 */
class DatedTrust(private val base: X509TrustManager, private val wall: () -> Long, private val offset: () -> Long) : X509TrustManager {
    private val anchors by lazy { base.acceptedIssuers.map { TrustAnchor(it, null) }.toSet() }

    override fun getAcceptedIssuers(): Array<X509Certificate> = base.acceptedIssuers
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = base.checkClientTrusted(chain, authType)

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        try { base.checkServerTrusted(chain, authType) } catch (e: CertificateException) {
            val now = wall(); val behind = offset()
            if (behind <= 0L || chain.none { it.notBefore.time > now } || !validAt(chain, now + behind)) throw e
        }
    }

    private fun validAt(chain: Array<X509Certificate>, at: Long): Boolean = try {
        val uses = chain[0].extendedKeyUsage
        if (uses != null && SERVER_AUTH !in uses && ANY_USE !in uses) false else {
            val params = PKIXBuilderParameters(anchors, X509CertSelector().apply { certificate = chain[0] }).apply {
                date = Date(at)
                isRevocationEnabled = false                 // as Android 6 does by itself
                addCertStore(CertStore.getInstance("Collection", CollectionCertStoreParameters(chain.toList())))
            }
            CertPathBuilder.getInstance("PKIX").build(params)
            true
        }
    } catch (e: GeneralSecurityException) { false }

    private companion object {
        const val SERVER_AUTH = "1.3.6.1.5.5.7.3.1"
        const val ANY_USE = "2.5.29.37.0"
    }
}
