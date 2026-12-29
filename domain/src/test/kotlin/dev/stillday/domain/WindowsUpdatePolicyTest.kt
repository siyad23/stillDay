package dev.stillday.domain

import org.junit.Assert.*
import org.junit.Test

class WindowsUpdatePolicyTest {
    private val good = WindowsUpdateManifest(versionCode = 34, versionName = "1.0.32", msiName = WindowsUpdatePolicy.MSI_NAME,
        sizeBytes = 100_000_000, sha256 = "a".repeat(64))

    @Test fun newerValidManifestIsOffered() {
        assertTrue(WindowsUpdatePolicy.validateManifest(good, 33))
        assertFalse(WindowsUpdatePolicy.validateManifest(good, 34))
        assertFalse(WindowsUpdatePolicy.validateManifest(good, 40))
    }

    @Test fun malformedManifestsAreRefused() {
        listOf(good.copy(product = "other"), good.copy(schemaVersion = 2), good.copy(msiName = "../evil.msi"), good.copy(msiName = "Stillday.exe"),
            good.copy(sha256 = "abc"), good.copy(sizeBytes = 0), good.copy(sizeBytes = WindowsUpdatePolicy.MAX_MSI_BYTES + 1),
            good.copy(versionName = "1.0"), good.copy(versionCode = 0)).forEach { bad ->
            assertThrows(bad.toString(), IllegalArgumentException::class.java) { WindowsUpdatePolicy.validateManifest(bad, 1) }
        }
    }

    @Test fun downloadMustMatchSizeAndChecksum() {
        WindowsUpdatePolicy.validateDownload(good, good.sizeBytes, "A".repeat(64))
        assertThrows(IllegalArgumentException::class.java) { WindowsUpdatePolicy.validateDownload(good, good.sizeBytes - 1, good.sha256) }
        assertThrows(IllegalArgumentException::class.java) { WindowsUpdatePolicy.validateDownload(good, good.sizeBytes, "b".repeat(64)) }
    }
}
