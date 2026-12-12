package com.jamman.horizonx.root

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.0.0.3 shipped Zygisk "armed" but never reloaded the already-running
 * zygote. These tests pin the marker that triggers the app-side one-shot
 * activation and the commands that implement it.
 */
class ZygiskActivationTest {

    @Test
    fun onlyTheArmedMarkerRequestsAZygoteReload() {
        assertTrue(
            RootSession.zygiskArmed(
                """
                ROOTBEER_RESULT=1
                payload_rc=0
                sl_magisk_zygisk=armed lib=/system/lib64/libzygisk.so
                """.trimIndent()
            )
        )
        assertTrue(
            RootSession.zygiskArmed(
                "  sl_magisk_zygisk=armed lib=/system/lib/libzygisk.so  "
            )
        )
        assertFalse(
            RootSession.zygiskArmed("sl_magisk_zygisk=active lib=/system/lib64/libzygisk.so")
        )
        assertFalse(RootSession.zygiskArmed("sl_magisk_zygisk=disabled"))
        assertFalse(RootSession.zygiskArmed("sl_magisk_zygisk=unavailable"))
        assertFalse(RootSession.zygiskArmed(""))
    }

    @Test
    fun staleArmedMarkerFromAnEarlierBootIsIgnored() {
        val armed = "sl_magisk_zygisk=armed lib=/system/lib64/libzygisk.so"
        assertTrue(
            RootSession.zygiskReloadArmed(
                alreadyRooted = false,
                result = armed,
                sessionRestartedZygote = false,
            )
        )
        assertFalse(
            "the already-rooted path skips session.sh and must not trust its old result",
            RootSession.zygiskReloadArmed(
                alreadyRooted = true,
                result = armed,
                sessionRestartedZygote = false,
            )
        )
        assertFalse(
            "a session that already restarted zygote loaded the armed bridge itself",
            RootSession.zygiskReloadArmed(
                alreadyRooted = false,
                result = armed,
                sessionRestartedZygote = true,
            )
        )
        assertFalse(
            RootSession.zygiskReloadArmed(
                alreadyRooted = false,
                result = "sl_magisk_zygisk=active lib=/system/lib64/libzygisk.so",
                sessionRestartedZygote = false,
            )
        )
    }

    @Test
    fun reloadCommandIsDetachedAndRestartsZygoteOnce() {
        val command = RootSession.zygoteReloadCommand("/system/bin/su -c")
        assertTrue(command.startsWith("/system/bin/su -c '"))
        assertTrue(command.contains("setsid"))
        assertTrue(command.contains("sleep 8"))
        assertTrue(command.contains("setprop ctl.restart zygote"))
        assertTrue(command.contains("rootbeer_zygote_reload.log"))
        assertTrue(command.contains("</dev/null"))
        assertTrue(command.contains("__HORIZONX_ZYGOTE_RELOAD__"))
    }

    @Test
    fun activeProbeScansBothZygoteNamesForTheLoader() {
        val command = RootSession.zygiskActiveCommand("/system/bin/su -c")
        assertTrue(command.startsWith("/system/bin/su -c '"))
        assertTrue(command.contains("for z in zygote64 zygote"))
        assertTrue(command.contains("/proc/\$p/maps"))
        assertTrue(command.contains("grep -q libzygisk"))
        assertTrue(command.contains("__HORIZONX_ZYGISK_ACTIVE__"))
        assertTrue(command.contains("__HORIZONX_ZYGISK_INACTIVE__"))
    }
}
