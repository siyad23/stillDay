package dev.stillday.app.backup

import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Status
import org.junit.Assert.*
import org.junit.Test

class DriveAuthorizationTest {
    @Test fun onlyARealCancellationIsReportedAsOne() {
        fun error(code: Int) = ApiException(Status(code))
        assertTrue(driveConsentMessage(null).contains("cancelled"))
        assertTrue(driveConsentMessage(error(16)).contains("cancelled")); assertTrue(driveConsentMessage(error(12501)).contains("cancelled"))
        for (code in listOf(7, 8, 10, 17)) {
            assertFalse(driveConsentMessage(error(code)).contains("cancelled"))
            assertTrue(driveConsentMessage(error(code)).contains("status $code"))
            assertTrue(driveAuthorizationError(error(code)).message!!.contains("status $code"))
        }
        assertTrue(driveConsentMessage(error(10)).contains("SHA-1"))
    }
}
