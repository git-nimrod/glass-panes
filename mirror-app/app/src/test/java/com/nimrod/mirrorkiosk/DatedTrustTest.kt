package com.nimrod.mirrorkiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.X509TrustManager

/** Https with Android's clock stuck in 1970. Made-up certificates: leaf and client are good Oct 1, 2026 to Jan 1, 2027, signed by mid, signed by root. */
class DatedTrustTest {
    private val root = cert("MIIBIjCByKADAgECAgEBMAoGCCqGSM49BAMCMA8xDTALBgNVBAMMBHJvb3QwIBcNMjAwMTAxMDAwMDAwWhgPMjA1MDAxMDEwMDAwMDBaMA8xDTALBgNVBAMMBHJvb3QwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAASR+ePR01VKd+IqRtwkaM4imRkM6bcb3ylTxvkmWvYo2SYLoprL/bTzigLde3JH35JMfWjtNU49OW9/1/ICqA9voxMwETAPBgNVHRMBAf8EBTADAQH/MAoGCCqGSM49BAMCA0kAMEYCIQCrlHULDnug0e/lqyjJtiU7fXbEwGHMNELymcsFT0Bk2AIhAIJRiq234Aj7dYhPxhkrKkW/wJ5W6jjF96V4jCbJCMEe")
    private val other = cert("MIIBJDCByqADAgECAgECMAoGCCqGSM49BAMCMBAxDjAMBgNVBAMMBW90aGVyMCAXDTIwMDEwMTAwMDAwMFoYDzIwNTAwMTAxMDAwMDAwWjAQMQ4wDAYDVQQDDAVvdGhlcjBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABHoUDe2ckzMEagNoSG5nSDNdgTnlbkuVzrsjGgoJmJgeTABXuPoZvbkTQ3i/Q2rNc9iRLcPSniXaC+Nubr3RVnGjEzARMA8GA1UdEwEB/wQFMAMBAf8wCgYIKoZIzj0EAwIDSQAwRgIhAITIiStizFuLw7//aC1mLGtCuvgrpKlo/KPGwClD5W6BAiEAuBlJESDfOKrR3hvPtTD52/4/fGPbBp+k+Dv4E9LApTM=")
    private val mid = cert("MIIBHTCBxaADAgECAgEDMAoGCCqGSM49BAMCMA8xDTALBgNVBAMMBHJvb3QwHhcNMjQwMTAxMDAwMDAwWhcNNDAwMTAxMDAwMDAwWjAOMQwwCgYDVQQDDANtaWQwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAAS86slN1pJlpk55IroWf8HCt7vcVonkKZJEqkxCAcOn7xluvV70appDkzI6zFdSamul+Fsyo0KqIvyw9+sxnMiQoxMwETAPBgNVHRMBAf8EBTADAQH/MAoGCCqGSM49BAMCA0cAMEQCIFtKlPTJ99TgK7xO7zj4WEoIb4RC/QUotO6f8dCqNws4AiA0+e39fvKP11w2d3l+T5JDICOkFKgPbeyhfqS9ez1n/w==")
    private val leaf = cert("MIIBMDCB16ADAgECAgEEMAoGCCqGSM49BAMCMA4xDDAKBgNVBAMMA21pZDAeFw0yNjEwMDEwMDAwMDBaFw0yNzAxMDEwMDAwMDBaMA8xDTALBgNVBAMMBGxlYWYwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAAR/RTbPSRJFT93W245I8Fu9zLWVyD78uuRsu2VyuBBmUVDy/pDfr/iKzrls7FkinrDP7Cmr1i1xWXpDaFtw6XznoyUwIzAMBgNVHRMBAf8EAjAAMBMGA1UdJQQMMAoGCCsGAQUFBwMBMAoGCCqGSM49BAMCA0gAMEUCIQDizxsgqP5iTbgYDRyco3k3qsxEdKkyPN8PqapGiBNLbQIgULhZ9rIrZ7fN/gUjK5fe9iliw9AlEKlz+cSKE78qNKE=")
    private val client = cert("MIIBMzCB2aADAgECAgEFMAoGCCqGSM49BAMCMA4xDDAKBgNVBAMMA21pZDAeFw0yNjEwMDEwMDAwMDBaFw0yNzAxMDEwMDAwMDBaMBExDzANBgNVBAMMBmNsaWVudDBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABKPRaqPP1tpZ5ciGXYMOA9pqZGXRJLc8cma7Xm5S2zcg1hua3sIyYQ4q9pfZFtP49MBtYV0eMIANoBsUbHa7lB+jJTAjMAwGA1UdEwEB/wQCMAAwEwYDVR0lBAwwCgYIKwYBBQUHAwIwCgYIKoZIzj0EAwIDSQAwRgIhAKzYL6ohLMg8ZMeRl+TNIsUrke+USVm0vJuZ8YxEnd4YAiEAyxvTtX/f2xk9v0Zqf6lGUWbuUVzWGbhNQ6SOQoKrj4E=")

    private fun cert(b64: String) = CertificateFactory.getInstance("X.509").generateCertificate(Base64.getDecoder().decode(b64).inputStream()) as X509Certificate

    private val in1970 = 97_000L
    private val dec2026 = 1_797_863_700_000L        // Dec 21, 2026
    private val mar2027 = 1_804_000_000_000L

    /** Android's own check with a wrong clock: refuses everything, as the tested mirror did. */
    private class Refuses(private vararg val roots: X509Certificate) : X509TrustManager {
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf(*roots)
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("no")
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("Certificate not valid until 2026")
    }

    private fun check(vararg chain: X509Certificate, wall: Long = in1970, now: Long = dec2026, known: Boolean = true, trusted: X509Certificate = root) =
        DatedTrust(Refuses(trusted), { wall }, { if (known) now - wall else 0L }).checkServerTrusted(arrayOf(*chain), "ECDHE_ECDSA")

    private fun refused(block: () -> Unit) { assertThrows(CertificateException::class.java) { block() } }

    @Test fun aGoodSiteIsTrustedAtTheRightTime() { check(leaf, mid) }
    @Test fun nothingChangesUntilTheRightTimeIsKnown() = refused { check(leaf, mid, known = false) }
    @Test fun aRefusalThatIsNotAboutTheClockStands() = refused { check(leaf, mid, wall = dec2026 - 120_000) }
    @Test fun anExpiredCertificateIsStillRefused() = refused { check(leaf, mid, now = mar2027) }
    @Test fun anUnknownRootIsStillRefused() = refused { check(leaf, mid, trusted = other) }
    @Test fun aMissingLinkIsStillRefused() = refused { check(leaf) }
    @Test fun aCertificateNotMeantForAWebServerIsRefused() = refused { check(client, mid) }

    @Test fun aFailedLogoIsAskedForAgainEverSlower() {
        assertEquals(listOf(15_000L, 30_000L, 60_000L, 120_000L, 240_000L, 480_000L, 900_000L, 900_000L), (0..7).map { com.nimrod.mirrorkiosk.pane.LogoRetry.wait(it) })
    }
}
