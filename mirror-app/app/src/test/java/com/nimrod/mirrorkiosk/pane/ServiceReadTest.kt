package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Public issue #25: forecasts come from the integration's /forecast, and only an integration without it may get the service call. */
class ServiceReadTest {
    @Test fun aPlainNotFoundMeansAnOlderIntegration() {
        assertTrue(ServiceRead.olderIntegration(404, "text/plain; charset=utf-8"))
        assertTrue(ServiceRead.olderIntegration(404, null))
    }

    @Test fun theIntegrationsOwnAnswersAreFinal() {
        assertFalse(ServiceRead.olderIntegration(404, "application/json"))      // no such entity
        assertFalse(ServiceRead.olderIntegration(400, "application/json"))      // the service failed
        assertFalse(ServiceRead.olderIntegration(403, "application/json"))      // this login may not read it
        assertFalse(ServiceRead.olderIntegration(401, "text/plain"))            // a refused login must never be retried as a service call
    }
}
