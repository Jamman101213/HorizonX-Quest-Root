package com.jamman.horizonx.root

import android.content.Context
import android.os.Build
import android.util.Log
import com.jamman.horizonx.adb.AdbController
import com.jamman.horizonx.adb.AdbState
import com.jamman.horizonx.core.ActivityLog
import com.jamman.horizonx.data.DefaultSuPolicy
import com.jamman.horizonx.data.RootPayload
import com.jamman.horizonx.data.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RootSession(
    private val context: Context,
    private val adb: AdbController,
    private val settings: SettingsStore,
    private val activity: ActivityLog? = null,
) {
    enum class Phase { IDLE, ROOTING, DONE, FAILED }

    data class LogLine(val time: String, val tag: String, val message: String)

    data class UiState(
        val phase: Phase = Phase.IDLE,
        val logs: List<LogLine> = emptyList(),
        val progress: String = "",
        val rooted: Boolean = false,
        val detail: String = "",
        val error: String? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            val finished = withTimeoutOrNull(FLOW_TIMEOUT_MS) { execute() }
            if (finished == null) {
                // The blocking ADB calls may still be finishing, but the UI
                // must not stay on "Rooting" forever. The detached exploit is
                // deliberately left running (never kill a parked timer).
                log("ERR", "Root session timed out after ${FLOW_TIMEOUT_MS / 60_000} minutes.")
                _state.update {
                    it.copy(
                        phase = Phase.FAILED,
                        progress = "Timed out",
                        error = "The root session timed out. Reconnect and tap Retry; " +
                            "the exploit process (if any) was left running on purpose.",
                    )
                }
            }
        }
    }

    /** Clears a ROOTING badge left behind by a process that was killed. */
    fun recoverOrphaned() {
        if (job?.isActive == true) return
        _state.update { current ->
            if (current.phase == Phase.ROOTING) {
                current.copy(
                    phase = Phase.FAILED,
                    progress = "Idle",
                    error = "The previous root session ended unexpectedly. Tap Retry.",
                )
            } else {
                current
            }
        }
    }

    /** Cancels monitoring and clears the card. The detached exploit is untouched. */
    fun reset() {
        job?.cancel(CancellationException("reset by user"))
        job = null
        _state.value = UiState()
    }

    /**
     * Stops watching the session without killing anything. The exploit parks on
     * purpose after a plant, so killing it would leave the device worse than
     * letting it finish; this only ends the UI session.
     */
    fun cancel() {
        val active = job
        job = null
        active?.cancel(CancellationException("cancelled by user"))
        if (_state.value.phase == Phase.ROOTING) {
            log("WARN", "Root session cancelled by the user. A detached exploit, if one " +
                "started, is still running on purpose.")
            _state.update {
                it.copy(
                    phase = Phase.FAILED,
                    progress = "Cancelled",
                    error = "Cancelled. If the exploit had already started, reboot the " +
                        "headset before trying again.",
                )
            }
        }
    }

    /** Cheap read-only check so a still-rooted boot shows up without rerunning the exploit. */
    suspend fun checkRootStatus() {
        if (job?.isActive == true) return
        if (adb.state.value !is AdbState.Connected) return
        val probe = probeRoot()
        if (!probe.rooted) return
        // Both backends skip session.sh on an already-rooted boot, so make
        // sure the manager is present before reporting root as ready.
        ensureMagiskManagerInstalled()
        if (probe.viaDaemon) {
            log("OK", "Root is already active for this boot · uid-0 daemon · ${probe.mode}")
            _state.update {
                it.copy(
                    phase = Phase.DONE,
                    rooted = true,
                    progress = "Root active (daemon)",
                    detail = "uid 0 · HorizonX daemon (Magisk unavailable)",
                    error = null,
                )
            }
            return
        }
        log("OK", "Root is already active for this boot · magiskd ${probe.magiskd.ifBlank { "?" }} · ${probe.mode}")
        _state.update {
            it.copy(
                phase = Phase.DONE,
                rooted = true,
                progress = "Root active",
                detail = "uid 0 · magiskd ${probe.magiskd.ifBlank { "?" }} · ${probe.mode}",
                error = null,
            )
        }
    }

    /**
     * Reads the Magisk su policy table. Values follow Magisk's SuPolicy enum:
     * 0 = ask, 1 = deny, 2 = allow, 3 = restricted. Missing rows mean "ask".
     *
     * The command runs as the adb shell user (uid 2000), which the payload
     * seeds as an allowed su client, so this never blocks on a VR prompt.
     */
    suspend fun listRootPolicies(): Result<Map<Int, Int>> = runCatching {
        requireAdb()
        val raw = adb.shell(
            "timeout -k 2 15 su -c 'magisk --sqlite \"SELECT uid,policy FROM policies\"' 2>&1 " +
                "&& echo __POLICY_OK__ || echo __POLICY_FAIL__"
        ).output
        policyFailure(raw)?.let { error(it) }
        parsePolicies(raw)
    }

    /** Writes one su policy row. [policy] is one of the POLICY_* constants. */
    suspend fun setRootPolicy(uid: Int, policy: Int): Result<Unit> = runCatching {
        requireAdb()
        val sql = if (policy == POLICY_ASK) {
            "DELETE FROM policies WHERE uid=$uid"
        } else {
            "INSERT OR REPLACE INTO policies(uid,policy,until,logging,notification) " +
                "VALUES($uid,$policy,0,1,0)"
        }
        val raw = adb.shell(
            "timeout -k 2 15 su -c 'magisk --sqlite \"$sql\"' 2>&1 " +
                "&& echo __POLICY_OK__ || echo __POLICY_FAIL__"
        ).output
        policyFailure(raw)?.let { error(it) }
    }

    private fun requireAdb() {
        if (adb.state.value !is AdbState.Connected) {
            error("Wireless ADB is not connected")
        }
    }

    private fun policyFailure(raw: String): String? {
        val text = raw.trim()
        val lower = text.lowercase(Locale.US)
        val ok = lower.contains("__policy_ok__")
        val failed = lower.contains("__policy_fail__")
        if (text.isEmpty() || (!ok && !failed)) {
            return "Magisk did not respond in time; check that Magisk is running"
        }
        return when {
            lower.contains("inaccessible or not found") ->
                "Magisk is not running on this boot — root with Magisk first"
            lower.contains("root is required") ->
                "Magisk refused the request; the root session may have ended"
            lower.contains("permission denied") ->
                "Magisk denied the policy update"
            lower.contains("no such table") ->
                "Magisk's su database is not initialized yet"
            lower.contains("syntax error") ->
                "Magisk rejected the policy query"
            failed && lower.contains("usage: magisk") ->
                "Magisk did not accept the policy command"
            failed ->
                "Magisk is not running on this boot — root with Magisk first"
            else -> null
        }
    }

    private fun parsePolicies(raw: String): Map<Int, Int> {
        val uidRe = Regex("""uid=(\d+)""")
        val policyRe = Regex("""policy=(\d+)""")
        val result = LinkedHashMap<Int, Int>()
        raw.lineSequence().forEach { line ->
            val uid = uidRe.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
            val policy = policyRe.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
            result[uid] = policy
        }
        return result
    }

    private data class RootProbe(
        val rooted: Boolean,
        val magiskd: String,
        val enforce: String,
        val suPath: String,
        val suUid: String,
        val daemonUid: String = "",
    ) {
        val viaDaemon: Boolean get() = daemonUid == "0" && suUid != "0"
        val mode: String get() = if (enforce == "0") "Permissive" else "Enforcing"
    }

    /**
     * Root is considered live only when su actually returns uid 0, or when the
     * uid-0 fallback daemon answers. A running magiskd plus a /system/bin/su
     * path is not enough: after a zygote restart or a Magisk upgrade that pair
     * can exist while every request fails, and reporting that as rooted made
     * the UI claim success and then break on the first su call.
     */
    private suspend fun probeRoot(): RootProbe {
        val magiskd = runCatching {
            adb.shell("pidof magiskd 2>/dev/null").output.trim()
        }.getOrDefault("")
        val enforce = runCatching {
            adb.shell("cat /sys/fs/selinux/enforce 2>/dev/null").output.trim()
        }.getOrDefault("")
        val suPath = runCatching {
            adb.shell("ls -l /system/bin/su 2>/dev/null").output.trim()
        }.getOrDefault("")
        val suUid = runCatching {
            adb.shell("timeout -k 2 8 su -c 'id -u' 2>/dev/null").output.trim()
        }.getOrDefault("")
        val magiskRooted = suUid == "0"
        // The fallback daemon is started near the end of session.sh; give it a
        // few seconds to finish binding before calling the run a failure. rb_su
        // walks every candidate socket path, so this covers the 0777 subdir and
        // the /dev fallback used when CAP_DAC_OVERRIDE is missing.
        val daemonUid = if (magiskRooted) {
            ""
        } else {
            var uid = ""
            for (attempt in 1..DAEMON_PROBE_ATTEMPTS) {
                uid = runCatching {
                    adb.shell(
                        "timeout -k 2 8 /data/local/tmp/rb_su -c 'id -u' 2>/dev/null"
                    ).output.trim()
                }.getOrDefault("")
                if (uid == "0") break
                if (attempt < DAEMON_PROBE_ATTEMPTS) delay(1_500)
            }
            uid
        }
        val rooted = magiskRooted || daemonUid == "0"
        return RootProbe(rooted, magiskd, enforce, suPath, suUid, daemonUid)
    }

    /**
     * An app upgrade does not re-run the exploit, so an already-rooted boot
     * would never start the shipped supervisor. Push and arm it through the
     * daemon (or Magisk) when the user enters the root flow on such a boot.
     * The guard's own lock makes this idempotent.
     */
    private suspend fun ensureSupervisor() {
        val live = settings.state.value
        if (!live.enableSupervisor) {
            log("INFO", "Root supervisor disabled in Root settings")
            return
        }
        val guard = runCatching {
            stagePayload().firstOrNull { it.name == "guard.sh" }
        }.getOrNull()
        if (guard == null) {
            log("WARN", "guard.sh is missing from the APK payload")
            return
        }
        val durationSec = live.supervisorHours.coerceIn(1, 48) * 3600
        // A supervisor problem must never turn an already-working root into a
        // failed session, so the whole arm path is best-effort.
        val running = runCatching {
            adb.push(guard, "/data/local/tmp/guard.sh")
            adb.shell("chmod 755 /data/local/tmp/guard.sh")
            val start = "setsid /data/local/tmp/guard.sh $durationSec >/dev/null 2>&1 </dev/null &"
            runCatching {
                adb.shell("timeout -k 2 10 /data/local/tmp/rb_su -c '$start' 2>&1")
            }
            var up = guardRunning()
            if (!up) {
                runCatching { adb.shell("timeout -k 2 10 su -c '$start' 2>&1") }
                delay(1_000)
                up = guardRunning()
            }
            up
        }.getOrElse { error ->
            log("WARN", "Supervisor re-arm failed: ${error.message ?: error.javaClass.simpleName}")
            false
        }
        if (running) {
            log("OK", "Root supervisor armed for ${live.supervisorHours} hours")
        } else {
            log(
                "WARN",
                "Could not start the root supervisor; see " +
                    "/data/local/tmp/rootbeer_guard.log"
            )
        }
    }

    private suspend fun guardRunning(): Boolean = runCatching {
        val listing = adb.shell(
            "ps -A -o pid,args 2>/dev/null | grep '[g]uard.sh' | " +
                "grep -v rootbeer_daemon_guard"
        ).output
        if (listing.isNotBlank()) return@runCatching true
        // ps can hide another UID's arguments on some builds; the guard
        // refreshes its lock every tick, so a fresh mtime is also proof.
        val stamp = adb.shell("stat -c %Y /data/local/tmp/rootbeer_guard.pid 2>/dev/null")
            .output.trim().toLongOrNull()
        stamp != null && System.currentTimeMillis() / 1000 - stamp < 300
    }.getOrDefault(false)

    private suspend fun waitForRootAfterReboot(): RootProbe {
        var last = RootProbe(false, "", "", "", "")
        repeat(AFTER_REBOOT_POLLS) { attempt ->
            if (adb.state.value !is AdbState.Connected) {
                runCatching { adb.connect() }
            }
            val ready = runCatching {
                adb.shell("echo __RB_READY__").output.contains("__RB_READY__")
            }.getOrDefault(false)
            if (ready) {
                last = probeRoot()
                if (last.rooted) return last
            } else if (attempt % 5 == 4) {
                // adbd can stay enumerated but stop answering while zygote and
                // system_server restart. libadb's cached "connected" flag does
                // not notice, so force a fresh transport every few polls.
                runCatching { adb.connect(force = true) }
            }
            if (attempt % 10 == 0) {
                _state.update {
                    it.copy(
                        progress = "Waiting for ADB after the framework restart " +
                            "(${attempt * (AFTER_REBOOT_DELAY_MS / 1000L).toInt()}s)…"
                    )
                }
            }
            delay(AFTER_REBOOT_DELAY_MS)
        }
        return last
    }

    private suspend fun execute() {
        _state.value = UiState(phase = Phase.ROOTING)
        try {
            val s = settings.state.value
            log("INFO", "HorizonX engine ${appVersion()} — CVE-2026-98260")
            log("INFO", "Target: ${Build.MODEL} (${Build.DEVICE}) · API ${Build.VERSION.SDK_INT}")

            var adbState = adb.state.value
            if (adbState !is AdbState.Connected) {
                log("EXEC", "Connecting wireless ADB…")
                adbState = adb.connect()
                if (adbState !is AdbState.Connected) {
                    throw RootFailure(connectHint(adbState))
                }
            }
            val connected = adbState as AdbState.Connected
            log("OK", "ADB connected · ${connected.via} · shell uid ${connected.shellUid}")

            val shellId = adb.shell("id").output.trim()
            if (!shellId.contains("uid=2000")) {
                throw RootFailure("ADB shell is not the shell user. Got: $shellId")
            }

            _state.update { it.copy(progress = "Checking root state…") }
            val preProbe = probeRoot()
            val alreadyRooted = preProbe.rooted

            if (alreadyRooted) {
                log("OK", "Root is already active for this boot — skipping the exploit")
                ensureSupervisor()
            } else {
                // The selection comes from Settings, defaulting to the codename
                // adbd is actually running on. The binary re-checks both the
                // device and the build and refuses a mismatch before tracefs.
                val deviceCodename = adb.shell("getprop ro.product.device 2>/dev/null")
                    .output.trim()
                val requested = s.rootPayload
                val target = if (requested != RootPayload.AUTO) {
                    if (deviceCodename.isNotBlank() && deviceCodename != requested.codename) {
                        throw RootFailure(
                            "Selected ${requested.label} is for the ${requested.device} " +
                                "(${requested.codename}), but this headset reports " +
                                "'$deviceCodename'. Choose " +
                                "${if (deviceCodename == "panther") "Lantern-3s" else "Lantern-3"} " +
                                "or Auto in Root → Supported root settings."
                        )
                    }
                    requested
                } else {
                    when (deviceCodename) {
                        "eureka" -> RootPayload.LANTERN_3
                        "panther" -> RootPayload.LANTERN_3S
                        else -> throw RootFailure(
                            "No root payload for device '$deviceCodename'. Supported: " +
                                "Quest 3 (eureka) and Quest 3S (panther). If this headset's " +
                                "codename is unreadable, pick Lantern-3 or Lantern-3s " +
                                "manually in Root → Supported root settings."
                        )
                    }
                }
                log(
                    "INFO",
                    "Payload: ${target.label} · ${target.device} (${target.codename}) · " +
                        if (requested == RootPayload.AUTO) "auto" else "selected"
                )
                // Pre-flight kernel & firmware compatibility check before staging
                // payload assets so Quest 3 / Quest 3S users on patched or
                // unverified kernels get an immediate, clear diagnosis instead of
                // waiting for a raw KERNEL_MISMATCH failure.
                val kernelRelease = runCatching {
                    adb.shell("uname -r 2>/dev/null").output.trim()
                }.getOrDefault("")
                val osBuild = runCatching {
                    adb.shell("getprop ro.build.version.incremental 2>/dev/null").output.trim()
                }.getOrDefault("")
                log("INFO", "Device kernel: ${kernelRelease.ifBlank { "?" }} · OS build: ${osBuild.ifBlank { "?" }}")
                val patchedBuild = isPatchedBuild(target.codename, osBuild)
                val patchedKernel = isPatchedKernel(kernelRelease)
                if (patchedBuild || patchedKernel) {
                    throw RootFailure(
                        "Unsupported patched firmware detected (${target.device}, build " +
                            "${osBuild.ifBlank { "?" }}, kernel ${kernelRelease.ifBlank { "?" }}). " +
                            "Meta patched CVE-2026-98260 by cleaning POSIX CPU timers before " +
                            "exec_mmap(); Lantern cannot safely root this build."
                    )
                }
                val allowedKernels = supportedKernels(target.codename)
                if (kernelRelease.isNotBlank() && kernelRelease !in allowedKernels) {
                    throw RootFailure(
                        "Kernel mismatch on ${target.device} (${target.codename}): running " +
                            "'$kernelRelease' (OS build ${osBuild.ifBlank { "?" }}), but Lantern is " +
                            "calibrated only for ${allowedKernels.joinToString(" or ")}. " +
                            "Refusing to run against unverified kernel addresses to prevent a kernel panic."
                    )
                }
                _state.update { it.copy(progress = "Staging ${target.label}…") }
                val payload = stagePayload()
                val chosen = payload.firstOrNull { it.name == target.asset }
                    ?: throw RootFailure(
                        "The APK payload is missing ${target.asset}. Reinstall HorizonX " +
                            "1.25 or newer."
                    )
                // Push exactly one timer, always as /data/local/tmp/timer, so a
                // stale binary from an older install can never be executed.
                val selected = payload.filter {
                    it.name != "timer" &&
                        it.name != RootPayload.LANTERN_3.asset &&
                        it.name != RootPayload.LANTERN_3S.asset
                } + chosen
                for ((index, file) in selected.withIndex()) {
                    val remoteName = if (file.name == target.asset) "timer" else file.name
                    log("EXEC", "Push $remoteName (${size(file.length())}) [${index + 1}/${selected.size}]")
                    adb.push(file, "/data/local/tmp/$remoteName")
                }

                log("EXEC", "chmod payload")
                adb.shell(
                    "chmod 0777 /data/local/tmp 2>/dev/null; " +
                        "chmod 755 /data/local/tmp/timer /data/local/tmp/submount /data/local/tmp/asuid " +
                        "/data/local/tmp/fixdir /data/local/tmp/session.sh " +
                        "/data/local/tmp/singularity_magisk.sh /data/local/tmp/rb_daemon " +
                        "/data/local/tmp/rb_su /data/local/tmp/guard.sh"
                )
                adb.shell(
                    "chmod 644 /data/local/tmp/librootbeer_su.so " +
                        "/data/local/tmp/singularity-Magisk.apk"
                )

                // A failed plant parks the exploit parent on purpose: it holds a
                // zombie whose stale timer is only erased when that zombie is
                // released. Launching a second timer in the same boot can drive
                // that erase into live memory and panic the kernel, so refuse
                // instead of silently starting another copy.
                val parked = runCatching {
                    adb.shell("pidof timer 2>/dev/null").output.trim()
                }.getOrDefault("")
                if (parked.isNotBlank()) {
                    throw RootFailure(
                        "A timer process from an earlier attempt is still alive " +
                            "(pid ${parked.take(32)}). It is parked deliberately after a " +
                            "failed plant and must not be run again in this boot. " +
                            "Reboot the headset, reconnect ADB, then tap Retry."
                    )
                }

                _state.update { it.copy(progress = "Running the exploit…") }
                if (s.waitForBootSettle) {
                    waitForSystemSettled()
                } else {
                    log("WARN", "Boot settle wait skipped (disabled in Root settings)")
                }
                runExploit()
            }

            _state.update { it.copy(progress = "Verifying root and su…") }
            val probe = probeRoot()
            val result = runCatching {
                adb.shell(
                    "cat /data/local/tmp/rootbeer_result 2>/dev/null; " +
                        "cat /data/local/tmp/rootbeer_payload_result 2>/dev/null"
                ).output.trim()
            }.getOrDefault("")
            val verified = runCatching {
                adb.shell(
                    "grep -hE '^(uid=0|init_su_rc=|SESSION_DONE|payload_rc=|CAPS_LIMITED|" +
                        "daemon_sock=|daemon_spare=|daemon_guard=|root_backend=|tmp_su=)' " +
                        "/data/local/tmp/session.log /debug_ramdisk/rootbeer_session.log 2>/dev/null"
                ).output.trim()
            }.getOrDefault("")

            if (!probe.rooted) {
                // Put the fallback selection in the visible error too. On a
                // CAPS_LIMITED headset the whole point is whether the daemon
                // chose a writable socket and started; without these values
                // the UI message is indistinguishable from the old failure.
                if (verified.isNotBlank()) {
                    verified.lineSequence().forEach { log("WARN", it) }
                }
                val daemonDiag = verified.lineSequence()
                    .filter {
                        it.startsWith("daemon_sock=") ||
                            it.startsWith("daemon_spare=") ||
                            it.startsWith("root_backend=")
                    }
                    .distinct()
                    .joinToString(" ")
                val capsHint = if (verified.contains("CAPS_LIMITED")) {
                    " The exploit landed uid 0 without CAP_DAC_OVERRIDE, so Magisk could not " +
                        "bootstrap and the uid-0 fallback daemon had to take over. The daemon " +
                        "did not answer its socket on this run; check the bind errors in the " +
                        "daemon log below."
                } else {
                    ""
                }
                throw RootFailure(
                    "Root did not come up: magiskd='${probe.magiskd.ifBlank { "none" }}', " +
                        "SELinux='${probe.enforce.ifBlank { "?" }}', " +
                        "/system/bin/su=${if (probe.suPath.isNotBlank()) "present" else "missing"}, " +
                        "su uid='${probe.suUid.ifBlank { "none" }}'." +
                        (if (daemonDiag.isNotBlank()) " $daemonDiag." else "") +
                        capsHint +
                        " See /data/local/tmp/session.log and /data/local/tmp/rootbeer_daemon.log."
                )
            }
            if (verified.isNotBlank()) verified.lineSequence().forEach { log("INFO", it) }
            if (verified.contains("daemon_guard=missing")) {
                log(
                    "WARN",
                    "The root supervisor was not staged; root will not repair itself " +
                        "until the next session."
                )
            }
            if (result.isNotBlank()) result.lineSequence().forEach { log("INFO", it) }

            // Root is live. Make sure the bundled Magisk manager is installed
            // before the UI offers to open it; the payload usually does this,
            // but the fallback daemon path and already-rooted boots skip it.
            val magiskPkg = ensureMagiskManagerInstalled()

            var frameworkRestarted = false
            var zygiskReloadPending = false
            if (probe.viaDaemon) {
                log(
                    "WARN",
                    "Magisk is unavailable on this device; root commands run through the " +
                        "HorizonX uid-0 daemon (/data/local/tmp/rb_su)."
                )
                log("OK", "uid-0 daemon answered · SELinux ${probe.mode}")
                _state.update {
                    it.copy(
                        rooted = true,
                        progress = "Root active (daemon)",
                        detail = "uid 0 · HorizonX daemon (Magisk unavailable)",
                    )
                }
            } else {
                log("OK", "su ready · magiskd ${probe.magiskd.ifBlank { "?" }} · SELinux ${probe.mode}")
                if (probe.suUid == "0") log("INFO", "su -c id -u -> 0")
                if (probe.suPath.isNotBlank()) log("INFO", probe.suPath)
                _state.update {
                    it.copy(
                        rooted = true,
                        detail = "uid 0 · magiskd ${probe.magiskd.ifBlank { "?" }} · ${probe.mode}",
                    )
                }

                val liveSettings = settings.state.value
                val sessionRestartedZygote = result.contains("zygote_restarted=1")
                val payloadArmed = zygiskReloadArmed(
                    alreadyRooted = alreadyRooted,
                    result = result,
                    sessionRestartedZygote = sessionRestartedZygote,
                )
                // The marker is only trusted when the payload ran this session.
                // The already-rooted path skips session.sh, so rootbeer_result
                // can still describe an earlier boot; the live map probe is a
                // second guard against reloading an already-injected zygote.
                val zygiskAlreadyActive = payloadArmed && zygiskActiveInRunningZygote(probe)
                zygiskReloadPending = payloadArmed && !zygiskAlreadyActive
                if (zygiskAlreadyActive) {
                    log("OK", "Zygisk is already active in the running zygote; no reload needed")
                }
                if (zygiskReloadPending) {
                    log(
                        "INFO",
                        "Zygisk is enabled and the native bridge is armed, but the running " +
                            "zygote predates it"
                    )
                    log(
                        "INFO",
                        "Root survives the one-time zygote reload: magiskd, the /system/bin " +
                            "mirror and the supervisor live outside zygote"
                    )
                }
                if (liveSettings.openMagisk && magiskPkg != null) {
                    // A Zygisk reload kills every app process, so stage the
                    // launcher for after the framework returns instead of
                    // opening Magisk now.
                    runCatching {
                        stageMagiskLauncher(magiskPkg, if (zygiskReloadPending) 12 else 1)
                    }.onFailure { err ->
                        log("WARN", "Could not stage Magisk launcher: ${err.message ?: err.javaClass.simpleName}")
                    }
                    if (!zygiskReloadPending) {
                        log("EXEC", "Opening Magisk")
                        runCatching {
                            adb.shell(
                                "timeout -k 2 10 su -c 'setsid /data/local/tmp/rootbeer_open_magisk.sh " +
                                    ">/data/local/tmp/rootbeer_open_magisk.log 2>&1 < /dev/null &'"
                            )
                        }.onFailure { err ->
                            log("WARN", "Could not open Magisk automatically: ${err.message ?: err.javaClass.simpleName}")
                        }
                    }
                }
                if (sessionRestartedZygote) {
                    // session.sh restarted zygote itself to recover system_server;
                    // wait for the framework to come back before reporting success.
                    log("INFO", "Session already restarted zygote to recover system_server")
                    frameworkRestarted = true
                }
            }

            val finalProbe = if (frameworkRestarted) {
                log("INFO", "Waiting for ADB and root after the framework restart…")
                val after = waitForRootAfterReboot()
                if (!after.rooted) {
                    throw RootFailure(
                        "Framework restart finished but root did not come back: " +
                            "magiskd='${after.magiskd.ifBlank { "none" }}', " +
                            "su uid='${after.suUid.ifBlank { "none" }}', " +
                            "daemon='${after.daemonUid.ifBlank { "none" }}'. " +
                            "Reopen HorizonX; if the daemon is gone, reconnect ADB and tap Retry."
                    )
                }
                if (after.viaDaemon) {
                    log(
                        "WARN",
                        "Magisk did not survive the framework restart; root is active through " +
                            "the uid-0 daemon."
                    )
                    _state.update {
                        it.copy(
                            rooted = true,
                            detail = "uid 0 · HorizonX daemon (after framework restart)",
                        )
                    }
                } else {
                    log("OK", "Root active after framework restart · magiskd ${after.magiskd.ifBlank { "?" }}")
                    _state.update {
                        it.copy(
                            rooted = true,
                            detail = "uid 0 · magiskd ${after.magiskd.ifBlank { "?" }} · ${after.mode}",
                        )
                    }
                }
                after
            } else {
                probe
            }

            _state.update {
                it.copy(
                    phase = Phase.DONE,
                    progress = when {
                        finalProbe.viaDaemon -> "Root active (daemon)"
                        else -> "Root active"
                    },
                )
            }
            activity?.record(
                "ROOT",
                if (finalProbe.viaDaemon) "Root active (daemon)" else "Root active (Magisk)",
                if (frameworkRestarted) "Verified after framework restart" else "SELinux ${finalProbe.mode}",
                ok = true,
            )

            if (zygiskReloadPending) {
                requestZygiskReload(finalProbe)
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Log.e(TAG, "root flow failed", t)
            log("ERR", t.message ?: t.javaClass.simpleName)
            activity?.record(
                "ROOT",
                "Root session failed",
                (t.message ?: t.javaClass.simpleName).take(140),
                ok = false,
            )
            _state.update {
                it.copy(
                    phase = Phase.FAILED,
                    progress = "Failed",
                    error = t.message ?: t.javaClass.simpleName,
                )
            }
        }
    }

    /**
     * The exploit clears `selinux_state.initialized` for ~1-2 seconds while it
     * writes the enforcing flag. If the framework is still bringing services
     * up, a SELinux context lookup during that window fails and kills
     * system_server (`called before initial load_policy`). Wait out the first
     * minute of a cold boot so the exploit runs against a quiet framework.
     */
    private suspend fun waitForSystemSettled() {
        repeat(MAX_SETTLE_POLLS) {
            val uptime = runCatching {
                adb.shell("cat /proc/uptime 2>/dev/null").output
                    .trim().substringBefore(' ').toDoubleOrNull()
            }.getOrNull()
            if (uptime == null) {
                // Never fail open: a transient ADB read error must not let the
                // exploit run against a framework that is still starting.
                delay(3_000)
                return@repeat
            }
            if (uptime >= BOOT_SETTLE_SECONDS) return
            val wait = (BOOT_SETTLE_SECONDS - uptime).toInt().coerceIn(5, 30)
            log(
                "INFO",
                "Android is still starting (${uptime.toInt()}s uptime); " +
                    "waiting ${wait}s before the exploit…"
            )
            _state.update { it.copy(progress = "Waiting for Android to settle…") }
            delay(wait * 1_000L)
        }
        throw RootFailure(
            "Could not confirm that Android finished starting (no uptime from ADB). " +
                "Reconnect wireless ADB and tap Retry."
        )
    }

    /**
     * The exploit parent parks forever on purpose (it holds a failed-plant
     * zombie). Never kill it. Start it detached, then watch the session log
     * the root child writes.
     *
     * The first tracefs session after a cold boot can leave the per-CPU ring
     * empty, so the exploit's per-boot event-id discovery exits before it
     * plants. That failure is harmless, so prime tracefs with the read-only
     * `ids` probe and retry the launch a bounded number of times.
     */
    private suspend fun runExploit() {
        val retryEnabled = settings.state.value.autoRetryTracefs
        val maxAttempts = if (retryEnabled) EXPLOIT_ATTEMPTS else 1
        if (retryEnabled) {
            warmUpTracefs()
        } else {
            log("INFO", "Tracefs warm-up skipped (auto-retry disabled in Root settings)")
        }
        var attempt = 1
        while (true) {
            val retry = launchAndWatch(attempt)
            if (retry == null) return
            if (attempt >= maxAttempts) {
                throw RootFailure(
                    "$retry Tracefs did not initialise after $maxAttempts attempt(s); " +
                        "reboot the headset and try again."
                )
            }
            attempt++
            log("WARN", "Exploit exited before planting; retrying ($attempt/$maxAttempts)…")
            waitForTimerExit()
            delay(5_000)
        }
    }

    /**
     * `timer ids` runs the same tracefs discovery and base calibration as the
     * real run but returns before `prefill_timers()`/`run_plant()`, so it
     * cannot write to the kernel, plant, or leave a held zombie. It is used
     * only to warm the per-CPU tracing pipeline on a fresh boot.
     */
    private suspend fun warmUpTracefs() {
        val warmupLog = "/data/local/tmp/rootbeer_warmup.log"
        var lastText = ""
        for (attempt in 1..WARMUP_ATTEMPTS) {
            log("INFO", "Warming up tracefs ($attempt/$WARMUP_ATTEMPTS)…")
            runCatching {
                adb.shell(
                    "rm -f $warmupLog; " +
                        "setsid /data/local/tmp/timer ids >$warmupLog 2>&1 < /dev/null & " +
                        "sleep 1; echo started"
                )
            }
            val deadline = System.currentTimeMillis() + WARMUP_WINDOW_MS
            while (System.currentTimeMillis() < deadline) {
                delay(1_500)
                val text = runCatching {
                    adb.shell("cat $warmupLog 2>/dev/null").output
                }.getOrDefault("")
                lastText = text
                val gateLine = text.lineSequence().firstOrNull {
                    it.contains("TARGET_MISMATCH") || it.contains("BUILD_MISMATCH") ||
                        it.contains("KERNEL_MISMATCH")
                }
                if (gateLine != null) {
                    waitForTimerExit()
                    throw RootFailure(gateLine.removePrefix("[-] ").trim())
                }
                if (text.contains("kmem_alloc=") || text.contains("[ids] done")) {
                    // Let the read-only probe exit before the real exploit
                    // starts, so two timer processes never touch tracefs at once.
                    waitForTimerExit()
                    log("OK", "tracefs ready")
                    return
                }
                if (text.contains("event id discovery failed") ||
                    text.contains("trace event id probe failed")
                ) {
                    waitForTimerExit()
                    break
                }
            }
        }
        waitForTimerExit()
        if (lastText.isNotBlank()) {
            log("WARN", "Last warm-up output:")
            lastText.lineSequence()
                .filter { it.isNotBlank() }
                .toList()
                .takeLast(8)
                .forEach { log("WARN", it) }
        }
        log("WARN", "tracefs warm-up was inconclusive; continuing")
    }

    /** Waits for a failed pre-plant exploit process to exit before relaunching. */
    private suspend fun waitForTimerExit() {
        val deadline = System.currentTimeMillis() + 10_000L
        while (System.currentTimeMillis() < deadline) {
            val pid = runCatching {
                adb.shell("pidof timer 2>/dev/null").output.trim()
            }.getOrDefault("")
            if (pid.isBlank()) return
            delay(500)
        }
    }

    /**
     * Runs one exploit attempt and watches it. Returns null when the session
     * finishes, or a message when the process stopped during the safe
     * pre-plant phase (event-id discovery / calibration) and may be retried.
     * Any post-spawn or held-zombie failure is never retried.
     */
    private suspend fun launchAndWatch(attempt: Int): String? {
        // The root child may land with CapEff=0 (no CAP_DAC_OVERRIDE) while
        // /data/local/tmp is 0771 shell:shell. The shell user owns that
        // directory, so make it writable and pre-create the logs 0666 here.
        // Logging then never depends on the exploit's capability set, and a
        // capability failure stays visible instead of killing the session.
        //
        // Also pre-create a 0777 subdirectory for the fallback daemon's socket:
        // a uid-0 process without CAP_DAC_OVERRIDE can still create it there
        // because uid 0 falls into the directory's "other" permission class,
        // which needs no capability. This keeps the fallback usable even if
        // widening /data/local/tmp itself is refused by the filesystem.
        adb.shell(
            "chmod 0777 /data/local/tmp 2>/dev/null; " +
                "mkdir -p /data/local/tmp/rb 2>/dev/null; " +
                "chmod 0777 /data/local/tmp/rb 2>/dev/null; " +
                "rm -f /data/local/tmp/session.log /data/local/tmp/rootbeer_exploit.log " +
                "/data/local/tmp/rootbeer_result /data/local/tmp/rootbeer_payload_result " +
                "/debug_ramdisk/rootbeer_session.log; " +
                ": > /data/local/tmp/session.log; chmod 0666 /data/local/tmp/session.log; " +
                ": > /data/local/tmp/rootbeer_result; chmod 0666 /data/local/tmp/rootbeer_result; " +
                ": > /data/local/tmp/rootbeer_payload_result; " +
                "chmod 0666 /data/local/tmp/rootbeer_payload_result; " +
                ": > /data/local/tmp/rootbeer_daemon.log; chmod 0666 /data/local/tmp/rootbeer_daemon.log"
        )
        // The fallback log lives on a tmpfs the shell user cannot truncate. Read
        // from the size it had before this attempt so a stale SESSION_DONE from
        // an earlier run can never be mistaken for this one.
        val fallbackOffset = runCatching {
            adb.shell("wc -c < /debug_ramdisk/rootbeer_session.log 2>/dev/null")
                .output.trim().toLongOrNull()
        }.getOrNull() ?: 0L
        log(
            "EXEC",
            "Launching timer caps run session.sh" + if (attempt > 1) " (attempt $attempt)" else ""
        )
        // adbd SIGKILLs the shell's whole process group when the stream closes.
        // `setsid` moves timer into its own session so it keeps running (and can
        // park while holding a failed-plant zombie). Keep the shell alive for a
        // moment so setsid() has definitely completed before adbd tears the
        // group down. Never kill the parked timer afterwards.
        // Wrap the payload so its real exit status is recorded. The wrapper is
        // only a session leader: the payload itself still parks on purpose
        // after a plant, so a logged rc means the run ended without a session.
        val live = settings.state.value
        val envExports = listOf(
            "RB_ENABLE_GUARD=${if (live.enableSupervisor) 1 else 0}",
            "RB_GUARD_HOURS=${live.supervisorHours.coerceIn(1, 48)}",
            "RB_RESET_MAGISK_UI=${if (live.autoResetMagiskUi) 1 else 0}",
            "RB_PUBLISH_TMP_SU=${if (live.publishTmpSuLink) 1 else 0}",
            "RB_RELAX_LEDS=${if (live.relaxLedPerms) 1 else 0}",
            "RB_SEED_DENY=${if (live.defaultSuPolicy == DefaultSuPolicy.DENY_SAFE) 1 else 0}",
        ).joinToString(" ")
        val started = adb.shell(
            "setsid sh -c 'export $envExports; " +
                "/data/local/tmp/timer caps run /data/local/tmp/session.sh; " +
                "echo exploit_rc=\$?' " +
                ">/data/local/tmp/rootbeer_exploit.log 2>&1 < /dev/null & " +
                "sleep 2; echo started:$!"
        ).output.trim()
        log("INFO", started.ifBlank { "exploit started" })

        var seen = 0
        var exploitSeen = 0
        var missingPolls = 0
        var lastExploitAt = 0L
        var lastChangeAt = System.currentTimeMillis()
        var lastHeartbeatAt = System.currentTimeMillis()
        val launchAt = System.currentTimeMillis()
        var checkedStart = false
        val deadline = launchAt + EXPLOIT_WINDOW_MS
        while (System.currentTimeMillis() < deadline) {
            delay(2_500)
            val now = System.currentTimeMillis()
            // session.sh falls back to /debug_ramdisk when /data/local/tmp is
            // not writable, so read both logs or a finished session can look
            // like a stall.
            val text = readSessionLogs(fallbackOffset)
            if (text.isNotBlank()) {
                val lines = text.lineSequence().toList()
                if (lines.size > seen) {
                    lines.drop(seen).forEach { line ->
                        if (line.isNotBlank()) log(tagFor(line), line)
                    }
                    seen = lines.size
                    lastChangeAt = now
                }
            }
            if (text.contains("SESSION_DONE")) {
                log("OK", "Session finished")
                return null
            }

            // If the session epilogue genuinely stalls after the payload already
            // finished (e.g. a VR prompt or slow pm query), settle once root is
            // live so the UI does not stay stuck on "Rooting". Wait for 35s of
            // silence so we never cut off mirror build, policy seeding, or guard.sh.
            if (text.contains("payload_rc=0") && now - lastChangeAt > 35_000L && probeRoot().rooted) {
                log("OK", "Root is live after epilogue stall; continuing")
                return null
            }

            val early = runCatching {
                adb.shell("cat /data/local/tmp/rootbeer_exploit.log 2>/dev/null").output
            }.getOrDefault("")
            // Stream the exploit's own output as it happens. Without this the
            // UI shows nothing between launch and SESSION_DONE, which reads as
            // a stall even when the payload is working.
            if (early.isNotBlank()) {
                val exploitLines = early.lineSequence().toList()
                if (exploitLines.size > exploitSeen) {
                    exploitLines.drop(exploitSeen)
                        .filter { it.isNotBlank() }
                        .forEach { line -> log(tagFor(line), "timer: $line") }
                    exploitSeen = exploitLines.size
                    lastExploitAt = now
                    lastChangeAt = now
                }
            }

            // These are deliberate refusals, not transient tracefs failures.
            // Surface the device's own line immediately instead of waiting out
            // the exploit window and then reporting a timeout.
            val gateLine = early.lineSequence().firstOrNull {
                it.contains("TARGET_MISMATCH") || it.contains("BUILD_MISMATCH") ||
                        it.contains("KERNEL_MISMATCH")
            }
            if (gateLine != null) {
                throw RootFailure(gateLine.removePrefix("[-] ").trim())
            }

            // The payload parks for two reasons: a failed plant ("no successful
            // plant") and a finished root shell that holds a failed-plant zombie.
            // Only the first is fatal; the second means the session ran, so
            // re-read both logs before judging it.
            if (early.contains("PARKED=1")) {
                if (hasSessionDone(fallbackOffset)) {
                    log("OK", "Session finished (payload parked with held zombies)")
                    return null
                }
                if (!early.contains("root shell finished")) {
                    throw RootFailure(
                        "The payload parked without planting root. ${tailOf(early)} " +
                            "Reboot the headset before retrying."
                    )
                }
                throw RootFailure(
                    "The root shell finished but no SESSION_DONE was written. " +
                        tailOf(early) +
                        " Check /data/local/tmp/session.log and reboot before retrying."
                )
            }

            // Discovery and calibration finish before any child is spawned or
            // any slab is sprayed, so a failure there can be retried safely.
            // This must run before the exit-status check: a payload that exits
            // after "base calibration failed" is retryable, not fatal.
            val untouched = text.isBlank() &&
                !early.contains("PARKED=1") &&
                !early.contains("[+] child=") &&
                !early.contains("[+] plant")
            if (untouched) {
                val reason = PRE_PLANT_FAILURES.firstOrNull { early.contains(it) }
                if (reason != null) {
                    log("WARN", "Exploit stopped during $reason")
                    return "The exploit could not initialise tracefs on this attempt."
                }
            }

            // The wrapper logs the payload's exit status. The parent parks after
            // a successful plant, so an rc here means the run ended without a
            // session. Pre-plant failures were handled above and still retry.
            val exploitRc = Regex("exploit_rc=(-?\\d+)").find(early)?.groupValues?.get(1)
            if (exploitRc != null) {
                // rc=0 is the normal success return when no failed-plant zombie
                // had to be held; the session log still decides.
                if (hasSessionDone(fallbackOffset)) {
                    log("OK", "Session finished (exploit rc=$exploitRc)")
                    return null
                }
                throw RootFailure(
                    if (exploitRc == "0") {
                        "The exploit exited cleanly but the session log has no " +
                            "SESSION_DONE. " + tailOf(early) +
                            " Check /data/local/tmp/rootbeer_exploit.log."
                    } else {
                        "The exploit exited with rc=$exploitRc before starting the session. " +
                            tailOf(early) + " See /data/local/tmp/rootbeer_exploit.log."
                    }
                )
            }

            if (!checkedStart && now - launchAt > 20_000L) {
                checkedStart = true
                if (text.isBlank() && early.isBlank()) {
                    throw RootFailure(
                        "The exploit process did not start. Wireless ADB may have dropped the " +
                            "detached process — reconnect and tap Retry."
                    )
                }
                if (early.isNotBlank()) {
                    log("INFO", "Exploit is running (${early.lineSequence().count()} log lines so far)")
                }
            }

            // The parent parks on purpose, so a missing process means the whole
            // session is gone: waiting out the window would only look like a
            // hang. Give the detached start 25 s to settle first.
            val alive = runCatching {
                adb.shell("pidof timer 2>/dev/null").output.trim()
            }.getOrDefault("")
            // Require several consecutive blank probes: one slow or failed
            // shell call must not abort a healthy session.
            missingPolls = if (alive.isBlank()) missingPolls + 1 else 0
            if (text.isBlank() && missingPolls >= 3 && now - launchAt > 25_000L) {
                val tail = tailOf(early, 5)
                throw RootFailure(
                    "The exploit process exited before the session finished. " +
                        (if (tail.isBlank()) "" else "Last output: $tail. ") +
                        "Check /data/local/tmp/rootbeer_exploit.log and reboot before retrying."
                )
            }

            // A silent payload is the one case the old flow hid for four
            // minutes. Give a real run three minutes of quiet, then report the
            // exact tail so the stall point is visible.
            if (text.isBlank() && now - lastChangeAt > EXPLOIT_IDLE_MS &&
                now - launchAt > 30_000L
            ) {
                throw RootFailure(
                    "The payload produced no output for ${EXPLOIT_IDLE_MS / 1000} seconds. " +
                        "Last output: ${tailOf(early).ifBlank { "(none)" }} " +
                        "Check /data/local/tmp/rootbeer_exploit.log and reboot before retrying."
                )
            }

            if (now - lastHeartbeatAt > 45_000L) {
                lastHeartbeatAt = now
                val waited = (now - launchAt) / 1000
                val lastOutput = if (lastExploitAt == 0L) "none"
                else "${(now - lastExploitAt) / 1000}s ago"
                log(
                    "INFO",
                    "Still working · ${waited}s elapsed · last timer output $lastOutput"
                )
            }
            if (!currentCoroutineContext().isActive) return null
        }

        val tail = adb.shell("tail -n 30 /data/local/tmp/rootbeer_exploit.log 2>/dev/null").output
        if (tail.isNotBlank()) {
            log("WARN", "----- exploit stderr tail -----")
            tail.lineSequence().forEach { log("WARN", it) }
        }
        throw RootFailure(
            "Exploit did not finish in ${EXPLOIT_WINDOW_MS / 60_000} minutes. " +
                "The parked process was left running; reboot if you need to retry."
        )
    }

    private fun stagePayload(): List<File> {
        val dir = File(context.filesDir, "payload")
        dir.mkdirs()
        val names = context.assets.list("payload")?.toList().orEmpty()
        if (names.isEmpty()) throw RootFailure("APK payload missing")

        val stamp = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        }.getOrDefault("1")
        val stampFile = File(dir, ".stamp")
        val current = runCatching { stampFile.readText() }.getOrNull()

        if (current != stamp) {
            log("INFO", "Extracting ${names.size} payload files from the APK…")
            for (name in names) {
                val out = File(dir, "$name.tmp")
                context.assets.open("payload/$name").use { input ->
                    if (PayloadText.isScript(name)) {
                        val text = input.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        out.writeText(PayloadText.normalizeScript(text), Charsets.UTF_8)
                    } else {
                        out.outputStream().use { output -> input.copyTo(output) }
                    }
                }
                val target = File(dir, name)
                if (!out.renameTo(target)) {
                    target.delete()
                    if (!out.renameTo(target)) throw RootFailure("Could not stage $name")
                }
            }
            stampFile.writeText(stamp)
        }
        return names.map { File(dir, it) }.filter { it.isFile }
    }

    /**
     * Ensures the bundled Magisk manager package is installed once root is
     * live. session.sh installs it during a normal exploit run, but the
     * fallback-daemon path and an already-rooted boot skip that script.
     * Best-effort: a failure here must not turn working root into a failed
     * session.
     */
    private suspend fun ensureMagiskManagerInstalled(): String? = runCatching {
        val installed = detectMagiskPackage()
        if (installed != null) {
            return@runCatching ensureMagiskManagerVisible(installed)
        }

        log("INFO", "Magisk manager is not installed; installing the bundled APK")
        val apk = stageMagiskApk()
        val remote = "/data/local/tmp/singularity-Magisk.apk"
        adb.push(apk, remote)
        adb.shell("chmod 644 $remote")

        // Prefer the plain shell install; fall back to Magisk su and then the
        // uid-0 daemon so this also works on CAPS_LIMITED boots.
        val attempts = listOf(
            "pm install -r -g $remote",
            "su -c 'pm install -r -g $remote'",
            "/data/local/tmp/rb_su -c 'pm install -r -g $remote'",
        )
        for (command in attempts) {
            val result = runCatching {
                adb.shell(
                    "timeout -k 2 120 $command 2>&1",
                    timeoutMs = 150_000L,
                ).output.trim()
            }.getOrElse { error ->
                log(
                    "WARN",
                    "Magisk manager install could not run: " +
                        (error.message ?: error.javaClass.simpleName)
                )
                ""
            }
            val pkg = detectMagiskPackage()
            if (pkg != null) {
                return@runCatching ensureMagiskManagerVisible(pkg)
            }
            if (result.isNotBlank()) {
                log("WARN", "Magisk manager install output: ${result.lineSequence().last()}")
            }
        }
        log("WARN", "Could not install the bundled Magisk manager automatically")
        null
    }.getOrElse { error ->
        log(
            "WARN",
            "Magisk manager check failed: " + (error.message ?: error.javaClass.simpleName)
        )
        null
    }

    /** Extracts just the bundled manager APK, independent of stagePayload(). */
    private fun stageMagiskApk(): File {
        val dir = File(context.filesDir, "payload")
        val apk = File(dir, "singularity-Magisk.apk")
        if (apk.isFile && apk.length() > 0L) return apk
        dir.mkdirs()
        val tmp = File(dir, "singularity-Magisk.apk.tmp")
        context.assets.open("payload/singularity-Magisk.apk").use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
        if (!tmp.renameTo(apk)) {
            apk.delete()
            if (!tmp.renameTo(apk)) throw RootFailure("Could not stage the bundled Magisk APK")
        }
        return apk
    }

    private data class MagiskInstall(val pkg: String, val hidden: Boolean)

    private suspend fun detectMagiskPackage(): MagiskInstall? {
        // Quest can hide an app from the library with `pm hide`, which makes
        // the plain `pm list packages` output and `pm path` omit it even
        // though the APK is installed. Include hidden entries, then confirm
        // that user 0 actually has the package installed (so an uninstalled
        // package whose data was kept is not mistaken for a live manager).
        val listed = adb.shell("pm list packages -u 2>/dev/null").output
            .lineSequence()
            .map { it.removePrefix("package:").trim() }
            .filter { it.contains("magisk", ignoreCase = true) }
            .toList()
        val ordered = (listOf("com.singularity.magisk", "com.topjohnwu.magisk") + listed)
            .distinct()
            .filter { it.isNotBlank() && it in listed }
        for (pkg in ordered) {
            val dump = runCatching {
                adb.shell("dumpsys package $pkg 2>/dev/null").output
            }.getOrDefault("")
            if (!dump.contains("Package [$pkg]")) continue
            val user0 = dump.lineSequence()
                .map { it.trimStart() }
                .firstOrNull { it.startsWith("User 0:") && it.contains("installed=true") }
                ?: continue
            return MagiskInstall(pkg, hidden = user0.contains("hidden=true"))
        }
        return null
    }

    /**
     * A manager that is installed but hidden cannot be resolved by `am start`,
     * so the post-root launcher would retry for minutes and never open it.
     * Unhide it with the live root backend; if that fails, skip the automatic
     * open instead of spamming a broken launch loop.
     */
    private suspend fun ensureMagiskManagerVisible(install: MagiskInstall): String? {
        if (!install.hidden) {
            log("OK", "Magisk manager installed · ${install.pkg}")
            return install.pkg
        }

        log(
            "WARN",
            "Magisk manager ${install.pkg} is installed but hidden from the library; unhiding it"
        )
        val commands = listOf(
            "pm unhide --user 0 ${install.pkg}",
            "su -c 'pm unhide --user 0 ${install.pkg}'",
            "/data/local/tmp/rb_su -c 'pm unhide --user 0 ${install.pkg}'",
        )
        for (command in commands) {
            val result = runCatching {
                adb.shell(
                    "timeout -k 2 30 $command 2>&1",
                    timeoutMs = 40_000L,
                )
            }.getOrElse { error ->
                log(
                    "WARN",
                    "Magisk manager unhide could not run: " +
                        (error.message ?: error.javaClass.simpleName)
                )
                null
            }
            val current = detectMagiskPackage()
            if (current != null && !current.hidden) {
                log("OK", "Magisk manager visible · ${current.pkg}")
                return current.pkg
            }
            val detail = result?.output
                ?.lineSequence()
                ?.lastOrNull { it.isNotBlank() }
            if (!detail.isNullOrBlank()) {
                log("WARN", "Magisk manager unhide output: $detail")
            }
        }
        log(
            "WARN",
            "Magisk manager is still hidden; skipping the automatic open. " +
                "Unhide it from the headset's app settings or reinstall it."
        )
        return null
    }

    /**
     * The payload arms ro.dalvik.vm.native.bridge after the framework is
     * already running, so the current zygote was exec'd with the bridge off.
     * Reload zygote exactly once, detached and after a short delay, so the
     * success log is visible before every app process is replaced. This is a
     * Zygisk activation step, not a user-facing soft-reboot action: magiskd,
     * the /system/bin/su mirror and guard.sh all live outside zygote and
     * survive the reload.
     */
    private suspend fun requestZygiskReload(probe: RootProbe) {
        val rootPrefix = rootPrefixFor(probe) ?: run {
            log("WARN", "No root backend answered; cannot reload zygote for Zygisk")
            return
        }
        log("EXEC", "Reloading the headset interface once to load libzygisk.so…")
        _state.update { it.copy(detail = it.detail + ZYGISK_ACTIVATING_NOTE) }
        val queued = runCatching {
            adb.shell(zygoteReloadCommand(rootPrefix), timeoutMs = 15_000)
                .output.contains(ZYGOTE_RELOAD_MARKER)
        }.getOrElse { err ->
            log("WARN", "Zygote reload request failed: ${err.message ?: err.javaClass.simpleName}")
            false
        }
        if (queued) {
            log("OK", "Zygote reload queued; the headset interface returns in about a minute")
            activity?.record(
                "ROOT",
                "Zygisk activation",
                "Reloading the headset interface to load the armed native bridge",
                ok = true,
            )
            // Keep the session alive long enough for the status line to render;
            // the detached shell performs the actual reload after 8 seconds.
            delay(ZYGISK_RELOAD_GRACE_MS)
        } else {
            log(
                "WARN",
                "Could not queue the Zygisk reload. Root is still active; reboot, then " +
                    "run root again to activate Zygisk."
            )
            _state.update {
                it.copy(
                    progress = "Root active",
                    detail = it.detail.removeSuffix(ZYGISK_ACTIVATING_NOTE) +
                        " · Zygisk reload failed; reboot and run root again",
                )
            }
        }
    }

    /** Whether a running zygote already maps the injected loader. */
    private suspend fun zygiskActiveInRunningZygote(probe: RootProbe): Boolean {
        val rootPrefix = rootPrefixFor(probe) ?: return false
        val raw = runCatching {
            adb.shell(zygiskActiveCommand(rootPrefix), timeoutMs = 10_000).output
        }.getOrElse { err ->
            log("WARN", "Zygisk runtime probe failed: ${err.message ?: err.javaClass.simpleName}")
            ""
        }
        return raw.contains(ZYGISK_ACTIVE_MARKER)
    }

    private fun rootPrefixFor(probe: RootProbe): String? = when {
        probe.suUid == "0" -> "/system/bin/su -c"
        probe.daemonUid == "0" -> "/data/local/tmp/rb_su -c"
        else -> null
    }

    private suspend fun stageMagiskLauncher(pkg: String?, delaySeconds: Int) {
        if (pkg == null) {
            log("WARN", "No Magisk package found — skipping the post-root launcher")
            return
        }
        val component = adb.shell(
            "cmd package resolve-activity --brief $pkg 2>/dev/null | tail -n 1"
        ).output.trim().lineSequence().lastOrNull().orEmpty()

        val body = buildString {
            appendLine("#!/system/bin/sh")
            appendLine("# staged by HorizonX: open Magisk after zygote comes back")
            // A zygote restart makes system_server reboot the Android framework.
            // On Quest that takes 1-3 minutes before windows can be placed, so
            // keep launching until Magisk actually owns the focused activity.
            // `am start` exits 0 even when the spatial window placement times
            // out, so its exit code is NOT a success signal here.
            appendLine("sleep $delaySeconds")
            if (settings.state.value.autoResetMagiskUi) {
                // Magisk Manager caches root status at process startup; force-stop
                // any pre-root instance so the launch cold-starts against live magiskd.
                appendLine("am force-stop '$pkg' 2>/dev/null || true")
            }
            appendLine("i=0")
            appendLine("while [ \"\$i\" -lt 180 ]; do")
            appendLine("  echo \"[\$(date '+%H:%M:%S')] attempt \$i\"")
            if (component.contains('/')) {
                appendLine("  am start -n '$component' 2>&1")
            }
            appendLine("  monkey -p '$pkg' -c android.intent.category.LAUNCHER 1 2>&1")
            appendLine("  dumpsys activity activities 2>/dev/null | grep -q 'mFocusedApp=.*$pkg/' && exit 0")
            appendLine("  sleep 2")
            appendLine("  i=\$((i+1))")
            appendLine("done")
            appendLine("echo 'Magisk did not reach the foreground in time'")
        }
        val file = File(context.cacheDir, "rootbeer_open_magisk.sh")
        file.writeText(body)
        adb.push(file, "/data/local/tmp/rootbeer_open_magisk.sh")
        adb.shell("chmod 755 /data/local/tmp/rootbeer_open_magisk.sh")
        log("INFO", "Post-root launcher staged for $pkg")
    }

    private fun connectHint(state: AdbState): String = when (state) {
        AdbState.NeedsPairing ->
            "Pair this app with Wireless debugging first: open Settings → Developer → Wireless " +
                "debugging → Pair device with pairing code, then enter the code in HorizonX."
        AdbState.Unauthorized ->
            "adbd rejected this app's key. Pair again, or accept the debugging prompt in the headset."
        AdbState.Connecting -> "Still connecting to wireless ADB."
        is AdbState.Error -> state.message
        else ->
            "Wireless ADB is not connected. Pair with Wireless debugging (or `adb tcpip 5555`) and tap Connect."
    }

    private fun tagFor(line: String): String {
        val lower = line.lowercase(Locale.US)
        return when {
            lower.contains("error") || lower.contains("failed") || lower.contains("denied") ||
                lower.contains("panic") || lower.contains("fatal") -> "ERR"
            lower.contains("warn") || lower.contains("missing") -> "WARN"
            lower.contains("ok") || lower.contains("done") || lower.contains("rc=0") ||
                lower.contains("success") || line.startsWith("[+]") -> "OK"
            line.startsWith("=====") -> "INFO"
            else -> "INFO"
        }
    }

    private fun log(tag: String, message: String) {
        val time = TIME.get()!!.format(Date())
        Log.i(TAG, "[$tag] $message")
        _state.update { current ->
            current.copy(logs = (current.logs + LogLine(time, tag, message)).takeLast(800))
        }
    }

    private fun appVersion(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull().orEmpty().ifBlank { "1.2.4" }

    /** Reads session.log plus only the new bytes of the tmpfs fallback log. */
    private suspend fun readSessionLogs(fallbackOffset: Long): String = runCatching {
        adb.shell(
            "cat /data/local/tmp/session.log 2>/dev/null; echo; " +
                "if [ -r /debug_ramdisk/rootbeer_session.log ]; then " +
                "tail -c +${fallbackOffset + 1} /debug_ramdisk/rootbeer_session.log " +
                "2>/dev/null; fi"
        ).output
    }.getOrDefault("")

    private suspend fun hasSessionDone(fallbackOffset: Long): Boolean =
        readSessionLogs(fallbackOffset).contains("SESSION_DONE")

    private fun tailOf(text: String, lines: Int = 12): String = text.lineSequence()
        .filter { it.isNotBlank() }
        .toList()
        .takeLast(lines)
        .joinToString(" | ")

    private fun size(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
        bytes >= 1024 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }

    class RootFailure(message: String) : Exception(message)

    companion object {
        private const val TAG = "RootbeerRoot"

        /** Magisk SuPolicy values used by the root-apps screen. */
        const val POLICY_ASK = 0
        const val POLICY_DENY = 1
        const val POLICY_ALLOW = 2
        const val POLICY_RESTRICT = 3

        private const val FLOW_TIMEOUT_MS = 15 * 60_000L
        private const val AFTER_REBOOT_POLLS = 48
        private const val AFTER_REBOOT_DELAY_MS = 4_000L
        private const val ZYGISK_RELOAD_GRACE_MS = 6_000L
        private const val ZYGOTE_RELOAD_MARKER = "__HORIZONX_ZYGOTE_RELOAD__"
        private const val ZYGISK_ACTIVE_MARKER = "__HORIZONX_ZYGISK_ACTIVE__"
        private const val ZYGISK_ACTIVATING_NOTE =
            " · Zygisk activating — the headset interface reloads once"
        // The window is a hard ceiling, not a deadline: a payload that keeps
        // printing is allowed to finish. Silence is handled by EXPLOIT_IDLE_MS.
        private const val EXPLOIT_WINDOW_MS = 9 * 60_000L
        private const val EXPLOIT_IDLE_MS = 3 * 60_000L
        private const val EXPLOIT_ATTEMPTS = 2
        private const val DAEMON_PROBE_ATTEMPTS = 3
        private const val WARMUP_ATTEMPTS = 2
        private const val WARMUP_WINDOW_MS = 25_000L
        private const val BOOT_SETTLE_SECONDS = 75.0
        private const val MAX_SETTLE_POLLS = 20
        private val TIME = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
        }

        /**
         * Printed by the exploit before it spawns a child, sprays, or plants.
         * Seeing one of these with no session output means a relaunch is safe.
         */
        val SUPPORTED_KERNELS = setOf(
            "5.10.252-g6deb404545b9",
            "5.10.252-g5f77d6a0d7d3",
        )

        /**
         * The 3da5 kernel shipped in the December 3 builds, but its
         * begin_new_exec() runs posix_cpu_timers_exit()/exit_itimers() before
         * exec_mmap(). That is Meta's fix for CVE-2026-98260, so the stale
         * timer behind Lantern's rb_erase primitive can no longer survive a
         * failed exec. Block it by kernel as well as by build number.
         */
        private val PATCHED_KERNELS = setOf(
            "5.10.252-g3da587732ff5",
        )

        /**
         * Kernel profiles are device-specific: the Quest 3 and Quest 3S share
         * a kernel family but not symbol addresses.
         */
        private val QUEST3_KERNELS = setOf(
            "5.10.252-g6deb404545b9",
            "5.10.252-g5f77d6a0d7d3",
        )
        private val QUEST3S_KERNELS = setOf(
            "5.10.252-g6deb404545b9",
            "5.10.252-g5f77d6a0d7d3",
        )

        fun supportedKernels(device: String): Set<String> = when (
            device.trim().lowercase(Locale.US)
        ) {
            "eureka" -> QUEST3_KERNELS
            "panther" -> QUEST3S_KERNELS
            else -> emptySet()
        }

        fun isKernelSupported(device: String, kernel: String): Boolean =
            kernel.trim() in supportedKernels(device)

        fun isPatchedKernel(kernel: String): Boolean =
            kernel.trim() in PATCHED_KERNELS

        /**
         * First patched build for Quest 3. The December 3 g3da build already
         * contains the exec timer-cleanup fix, so it is the first blocked build.
         */
        const val PATCHED_QUEST3_BUILD = 53145330034700520L

        /** First patched build for Quest 3S; same December 3 g3da kernel. */
        const val PATCHED_QUEST3S_BUILD = 4183210022500610L

        /**
         * Build numbers are monotonic per device, so compare against the
         * device's first patched build instead of an exact list. This also
         * blocks future updates. The December 3 builds are the first g3da
         * builds and are blocked.
         */
        fun isPatchedBuild(device: String, osBuild: String): Boolean {
            val build = osBuild.trim().toLongOrNull() ?: return false
            return when (device.trim().lowercase(Locale.US)) {
                "eureka" -> build >= PATCHED_QUEST3_BUILD
                "panther" -> build >= PATCHED_QUEST3S_BUILD
                else -> false
            }
        }

        /**
         * The payload writes sl_magisk_zygisk=armed only when the native bridge
         * property is set for the next zygote but the running one predates it.
         * Only a payload that ran in this session is trusted: the already-rooted
         * path skips session.sh and may still have a marker from an earlier run.
         * The app then performs the one-time reload that activates Zygisk.
         */
        internal fun zygiskReloadArmed(
            alreadyRooted: Boolean,
            result: String,
            sessionRestartedZygote: Boolean,
        ): Boolean =
            !alreadyRooted && !sessionRestartedZygote && zygiskArmed(result)

        internal fun zygiskArmed(result: String): Boolean =
            result.lineSequence().any {
                it.trim().startsWith("sl_magisk_zygisk=armed")
            }

        internal fun zygoteReloadCommand(rootPrefix: String): String =
            "$rootPrefix 'setsid sh -c \"sleep 8; setprop ctl.restart zygote; " +
                "echo rc=\\${'$'}? > /data/local/tmp/rootbeer_zygote_reload.log\" " +
                ">/dev/null 2>&1 </dev/null & echo $ZYGOTE_RELOAD_MARKER' 2>&1"

        /**
         * Prints a marker only when a live zygote maps the injected loader.
         * Quotes are deliberately avoided so the script survives the single
         * quoted su -c argument.
         */
        internal fun zygiskActiveCommand(rootPrefix: String): String =
            "$rootPrefix 'for z in zygote64 zygote; do " +
                "for p in \$(pidof \"\$z\" 2>/dev/null); do " +
                "if grep -q libzygisk \"/proc/\$p/maps\" 2>/dev/null; then " +
                "echo $ZYGISK_ACTIVE_MARKER; exit 0; fi; " +
                "done; done; echo __HORIZONX_ZYGISK_INACTIVE__' 2>&1"

        private val PRE_PLANT_FAILURES = listOf(
            "event id discovery failed",
            "trace event id probe failed",
            "base calibration failed",
        )
    }
}
