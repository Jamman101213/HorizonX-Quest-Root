package com.jamman.horizonx.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KernelCompatibilityTest {

    @Test
    fun quest3BlocksFirstPatchedBuildAndNewer() {
        assertFalse(RootSession.isPatchedBuild("eureka", "53145330037100519"))
        assertTrue(RootSession.isPatchedBuild("eureka", "53145330037100520"))
        assertTrue(RootSession.isPatchedBuild("eureka", "53145330037100521"))
        assertTrue(RootSession.isPatchedBuild("eureka", "99999999999999999"))
    }

    @Test
    fun quest3AllowsDecemberThirdAndOlderBuilds() {
        // The December 3rd build was not patched, even though it is recent.
        assertFalse(RootSession.isPatchedBuild("eureka", "53145330034700520"))
        assertFalse(RootSession.isPatchedBuild("eureka", "53145330033300520"))
        assertFalse(RootSession.isPatchedBuild("eureka", "53145330026600520"))
    }

    @Test
    fun quest3sBlocksFirstPatchedBuildAndNewer() {
        assertFalse(RootSession.isPatchedBuild("panther", "4183210024500609"))
        assertTrue(RootSession.isPatchedBuild("panther", "4183210024500610"))
        assertTrue(RootSession.isPatchedBuild("panther", "4183210024500611"))
        assertTrue(RootSession.isPatchedBuild("panther", "9999999999999999"))
    }

    @Test
    fun unknownOrMalformedValuesAreNotTreatedAsPatched() {
        assertFalse(RootSession.isPatchedBuild("", "53145330037100520"))
        assertFalse(RootSession.isPatchedBuild("hollywood", "53145330037100520"))
        assertFalse(RootSession.isPatchedBuild("eureka", ""))
        assertFalse(RootSession.isPatchedBuild("eureka", "not-a-build"))
    }

    @Test
    fun compatibilityReportFlagsPatchedBuilds() {
        val patched = KernelCompatibility.evaluate(
            device = "eureka",
            kernel = "5.10.252-g6deb404545b9",
            osBuild = "53145330037100520",
        )
        assertEquals(CompatibilityStatus.PATCHED_BUILD, patched.status)

        val allowed = KernelCompatibility.evaluate(
            device = "eureka",
            kernel = "5.10.252-g6deb404545b9",
            osBuild = "53145330034700520",
        )
        assertEquals(CompatibilityStatus.SUPPORTED, allowed.status)
    }
}
