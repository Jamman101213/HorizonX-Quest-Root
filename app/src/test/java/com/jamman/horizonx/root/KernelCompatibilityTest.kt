package com.jamman.horizonx.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KernelCompatibilityTest {

    @Test
    fun quest3BlocksFirstPatchedBuildAndNewer() {
        assertFalse(RootSession.isPatchedBuild("eureka", "53145330034700519"))
        assertTrue(RootSession.isPatchedBuild("eureka", "53145330034700520"))
        assertTrue(RootSession.isPatchedBuild("eureka", "53145330037100520"))
        assertTrue(RootSession.isPatchedBuild("eureka", "99999999999999999"))
    }

    @Test
    fun quest3AllowsOlderBuilds() {
        assertFalse(RootSession.isPatchedBuild("eureka", "53145330033300520"))
        assertFalse(RootSession.isPatchedBuild("eureka", "53145330026600520"))
    }

    @Test
    fun quest3sBlocksFirstPatchedBuildAndNewer() {
        assertFalse(RootSession.isPatchedBuild("panther", "4183210022500609"))
        assertTrue(RootSession.isPatchedBuild("panther", "4183210022500610"))
        assertTrue(RootSession.isPatchedBuild("panther", "4183210024500610"))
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
    fun g3daKernelIsPatchedOnBothDevices() {
        assertTrue(RootSession.isPatchedKernel("5.10.252-g3da587732ff5"))
        assertFalse(RootSession.isPatchedKernel("5.10.252-g5f77d6a0d7d3"))
        assertFalse(RootSession.isKernelSupported("eureka", "5.10.252-g3da587732ff5"))
        assertFalse(RootSession.isKernelSupported("panther", "5.10.252-g3da587732ff5"))
    }

    @Test
    fun quest3BlocksDecemberThirdKernelEvenWithOlderBuildString() {
        val report = KernelCompatibility.evaluate(
            device = "eureka",
            kernel = "5.10.252-g3da587732ff5",
            osBuild = "53145330033300520",
        )
        assertEquals(CompatibilityStatus.PATCHED_BUILD, report.status)
    }

    @Test
    fun quest3sBlocksDecemberThirdKernelEvenWithOlderBuildString() {
        val report = KernelCompatibility.evaluate(
            device = "panther",
            kernel = "5.10.252-g3da587732ff5",
            osBuild = "4183210021300610",
        )
        assertEquals(CompatibilityStatus.PATCHED_BUILD, report.status)
    }

    @Test
    fun quest3RejectsUnverifiedKernel() {
        assertFalse(RootSession.isKernelSupported("eureka", "5.10.252-gdeadbeef0000"))
        val report = KernelCompatibility.evaluate(
            device = "eureka",
            kernel = "5.10.252-gdeadbeef0000",
            osBuild = "53145330033300520",
        )
        assertEquals(CompatibilityStatus.UNSUPPORTED_KERNEL, report.status)
    }

    @Test
    fun supportedKernelListIsDeviceSpecific() {
        assertEquals(
            setOf(
                "5.10.252-g6deb404545b9",
                "5.10.252-g5f77d6a0d7d3",
            ),
            RootSession.supportedKernels("eureka"),
        )
        assertEquals(
            setOf(
                "5.10.252-g6deb404545b9",
                "5.10.252-g5f77d6a0d7d3",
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
            osBuild = "53145330034700520",
        )
        assertEquals(CompatibilityStatus.PATCHED_BUILD, patched.status)

        val allowed = KernelCompatibility.evaluate(
            device = "eureka",
            kernel = "5.10.252-g5f77d6a0d7d3",
            osBuild = "53145330033300520",
        )
        assertEquals(CompatibilityStatus.SUPPORTED, allowed.status)
    }
}
