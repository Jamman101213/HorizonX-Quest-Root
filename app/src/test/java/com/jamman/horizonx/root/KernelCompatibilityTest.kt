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
    fun quest3sAllowsDecemberThirdKernel() {
        assertTrue(RootSession.isKernelSupported("panther", "5.10.252-g3da587732ff5"))
        val report = KernelCompatibility.evaluate(
            device = "panther",
            kernel = "5.10.252-g3da587732ff5",
            osBuild = "4183210022500610",
        )
        assertEquals(CompatibilityStatus.SUPPORTED, report.status)
    }

    @Test
    fun quest3RejectsQuest3sOnlyKernel() {
        assertFalse(RootSession.isKernelSupported("eureka", "5.10.252-g3da587732ff5"))
        val report = KernelCompatibility.evaluate(
            device = "eureka",
            kernel = "5.10.252-g3da587732ff5",
            osBuild = "53145330033300520",
        )
        assertEquals(CompatibilityStatus.UNSUPPORTED_KERNEL, report.status)
    }

    @Test
    fun supportedKernelListIsDeviceSpecific() {
        assertEquals(
            setOf("5.10.252-g6deb404545b9", "5.10.252-g5f77d6a0d7d3"),
            RootSession.supportedKernels("eureka"),
        )
        assertEquals(
            setOf(
                "5.10.252-g6deb404545b9",
                "5.10.252-g5f77d6a0d7d3",
                "5.10.252-g3da587732ff5",
            ),
            RootSession.supportedKernels("panther"),
        )
        assertTrue(RootSession.supportedKernels("unknown").isEmpty())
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
