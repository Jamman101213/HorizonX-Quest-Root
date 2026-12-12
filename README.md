# HorizonX v1.0.0.4

HorizonX is an Android and Meta Quest toolkit: root management, reversible CPU
control, authorised Frida debugging, package and mod management, diagnostics
and developer tooling.

The app source lives at the repository root. Lantern remains the root payload
and is still selectable in the root flow.

- Version: `1.0.0.4` (`versionCode` 5)
- Package: `com.jamman.horizonx`
- Repository: `github.com/Jamman101213/HorizonX-Quest-Root`
- minSdk 30, targetSdk 34, compileSdk 34
- Kotlin 2.2, Jetpack Compose (Material 3), AGP 9

## Installing 1.0.0.4

1.0 was a clean break: it uses the `com.jamman.horizonx` package and a new
release signing key. Uninstall any older Rootbeer or HorizonX build before
installing `HorizonX-1.0.0.4.apk`. Android stores wireless-ADB authorisation per
installation, so approve the new pairing prompt on first launch.

Installs already on 1.0.x can update in place: 1.0.0.4 keeps the same package
and signing key, with versionCode 5.

## Design

| Token | Value |
|---|---|
| Accent | `#C62828` (dark red) |
| Background | `#121214` |
| Card | `#1B1B1F` |
| Error | `#E4675F` |
| Warning | `#F0B85A` |

The bottom bar is fixed to four destinations (Root, Mods, Tools and Apps) on
every screen size; Root is the start page and opens the Lantern root screen
with the Wireless ADB controls inline. The top-bar menu and Quick Jump open the
remaining screens (Home, Tools, Developer Hub, Settings). Pages share one
spacing scale and a 980 dp content cap so text stays readable in a headset.

On launch, a pulsing HorizonX mark with a loading spinner holds the first beat
of the session and then fades into the Root screen. The same mark is used for
the launcher icon, the Android 12+ system splash and the monochrome themed icon.

## Navigation

1. **Home** — live device dashboard, component status, recent operations.
2. **Mods** — installed packages, APK inspection, backups.
3. **Root** — root capability report, recovery guidance, CPU and root-app
   sub-pages.
4. **Apps** — installed apps with their Magisk su policy.
5. **Tools** — one searchable page with device info, logs, packages, storage,
   backups, Frida, the live system monitor, compatibility, diagnostics and
   updates.
6. **Developer Hub** — docs, APK validator, guidelines, changelog, community.
7. **Settings** — theme, ADB pairing, update channel and su policy.

## Feature notes and honest limits

### Device information

Read from `Build`, `ActivityManager`, `StatFs` and the kernel at call time. No
model name, path or version is hard-coded.

### Root

`RootOps` probes `su -c id -u` and, when Magisk is unavailable, the uid-0
HorizonX daemon through the ADB shell. A device without either is reported as
**not available**; the app never claims a privileged operation it did not
perform. The Root hub lists which operations are possible right now and says
when only the daemon backend is active.

The existing Lantern flow (wireless ADB pairing plus payload) lives behind
**Open the root flow**, and the su policy manager behind **Root apps**. The
session log now includes `daemon_guard=`; if it reports `missing`, the payload
asset was not staged and root will not self-repair until the next run.

Two payloads ship in `assets/payload`: `Lantern-3` for the Quest 3 and
`Lantern-3s` for the Quest 3S. The root flow asks the connected device for
`ro.product.device` and pushes only the matching binary as
`/data/local/tmp/timer`. Root → Supported root settings (also Settings → Root
behaviour) exposes Auto / Lantern-3 / Lantern-3s; a manual choice that
contradicts the reported codename is rejected before anything is pushed, and
the binary itself refuses to run on the other headset (`TARGET_MISMATCH`).
The gate is the kernel release, not the OS incremental. Quest 3 and Quest 3S
both accept `5.10.252-g6deb404545b9` and `5.10.252-g5f77d6a0d7d3`; each profile
was read from the running device's own vmlinux, and the three image addresses
(`do_timer_create`, `selinux_state`, `sysctl_perf_event_paranoid`) are identical
within a device, so one payload per device covers both rootable releases.

`5.10.252-g3da587732ff5` (December 3 and newer builds) is **not supported**.
Its `begin_new_exec()` calls `posix_cpu_timers_exit()`, `exit_itimers()` and
`flush_itimer_signals()` immediately after `de_thread()` and before
`exec_mmap()`; the 6deb/5f77 kernels call them only after a successful
`exec_mmap()`. That ordering is Meta's fix for CVE-2026-98260: a failed exec can
no longer leave a freed `k_itimer` queued, so the rb_erase primitive never
runs. The December 7 Quest 3 OTA (`53145330037100520`) uses the same g3da kernel
and the same fixed ordering. Both devices block g3da by kernel and by the first
g3da build numbers: Quest 3 `53145330034700520` and newer, Quest 3S
`4183210022500610` and newer. Any other kernel is refused with `KERNEL_MISMATCH`
before tracefs, so it never runs against an uncalibrated image.

#### Stability after root

Runtime root has no boot patch to fall back on, so a later `magiskd` death or a
restarted Magisk (new `magisk64` inode) used to break every app's `su` until the
next exploit run. `session.sh` now starts a detached supervisor
(`scripts/guard.sh`) that runs for 12 hours and repairs the three failures that
were making root intermittent:

- restarts `magiskd` when it is gone (permissive boots only, after the payload
  bootstrap window);
- rebuilds the in-memory `/system/bin` mirror when `/system/bin/magisk` is no
  longer the running `magiskd` inode;
- re-seeds newly installed apps as `Deny` so their first `su` cannot block on
the VR approval prompt that never renders.

The guard never writes a partition and never restarts zygote. It stops when the
headset reboots; entering the root flow while root is already active pushes and
arms it, so an app upgrade does not wait for the next exploit run. Separately,
the app refuses to start the exploit while a
`timer` process from an earlier attempt is still parked: that process holds a
failed-plant zombie whose stale timer must not be re-erased in the same boot.

#### Zygisk activation

Zygisk is loaded by a zygote only when the native-bridge property is set at exec
time. Runtime root starts after the framework is already running, so the payload
can arm the next zygote but cannot inject the current one. 1.0.0.4 handles that
end to end:

- After `--boot-complete` the payload re-arms
  `ro.dalvik.vm.native.bridge` and scans the `zygote64`/`zygote` maps, reporting
  `active`, `armed` or `idle` instead of assuming a restart will happen.
- Once root and its `/system/bin` mirror are verified, the app reloads zygote
  exactly once when the payload reports `armed` and no running zygote maps
  `libzygisk.so`. The detached restart runs through `su` (or `rb_su`) after an
  8-second delay so the result is visible first. Root survives: `magiskd`,
  `/system/bin/su` and `guard.sh` live outside zygote. HorizonX and the VR shell
  restart with the framework, so reopen HorizonX when the headset returns.
- A live map probe runs before the reload, and only a marker from the payload
  that ran in the current session is trusted, so a stale result file from an
  earlier run cannot restart the framework a second time.
- Zygisk stays opt-in. If it is off, unavailable, or the loader is missing,
  nothing is restarted. The Magisk Doctor's `Zygisk runtime` row shows the live
  state, and its pill reads `ZYGISK ACTIVE`, `ZYGISK PENDING`, `ZYGISK OFF` or
  `ZYGISK ERROR`.
- Changing the DB toggle while rooted requires a reboot and another root run,
  because the already-rooted path skips the Magisk payload.

#### Magisk manager and reboot

After root is live, HorizonX checks for `com.singularity.magisk` and installs
the bundled `singularity-Magisk.apk` if it is missing, so the manager is
available on the fallback-daemon and already-rooted paths that do not run
`session.sh`. The install tries the shell installer, then Magisk `su`, then the
uid-0 daemon. If the manager is already installed but hidden from the Quest
library, HorizonX attempts to unhide it with the live root backend before
opening it; if that fails it skips the automatic open.

Soft reboot was removed in 1.0.0.3. The one-time Zygisk reload above is the only
framework restart HorizonX performs, and it is not offered as a user action:
Root → Power & Magisk offers only a full headset reboot. The internal wait used
when `session.sh` restarts zygote to recover system_server is separate.

#### Root tools that hard-code `/data/local/tmp/su`

Some native root tools (Quest Tools and several game patchers) invoke
`/data/local/tmp/su` directly instead of resolving `su` from `PATH`. When that
path is missing they run their file operations as their own app UID, so a copy
from another app's private `/data/app/.../lib/<abi>/` fails with
`cp: ...: Permission denied` even though the headset is rooted. When Magisk's
`su` is the backend, and only after the mirror answers HorizonX's own app UID,
the session publishes `/data/local/tmp/su` as a symlink to the verified
`/system/bin/su` and logs `tmp_su=created`; the guard recreates it at start or
after a mirror rebuild if it is missing. A `su` staged by another tool is left
untouched. Only a
byte-identical copy of Magisk's `su` is replaced: a copy fails `is_client()`
for app UIDs, so the patcher still falls back to an unprivileged `cp`. The copy
is moved to `/data/local/tmp/su.rootbeer-bak` and replaced atomically with the
linked, inode-identical su. The link still goes through Magisk's per-app
policy, so the tool must have an Allow row in **Root apps**.

### CPU

Reads and writes only `/sys/devices/system/cpu/cpufreq/policy<N>/`.

- Every write is checked against the policy's own `scaling_available_governors`
  and `scaling_available_frequencies`, and against `cpuinfo_min_freq` /
  `cpuinfo_max_freq`.
- The value is read back; a kernel that ignores the write produces a failure,
  not a success message.
- The pre-change configuration is stored per boot and can be restored with one
  tap.
- Thermal, cooling-device, regulator and other system paths are never touched.

If the kernel does not expose `cpufreq`, the screen says CPU control is
unsupported and offers nothing to press.

### Frida

HorizonX does not download Frida and does not inject into processes.

1. The user selects a `frida-server` binary from Frida's official releases.
2. The ELF header is checked against the device ABI.
3. SHA-256 is computed locally; if the user pasted the published digest it must
   match.
4. After the ADB push, the digest is recomputed on the device; a mismatch
   removes the copy.
5. Start, stop and uninstall are separate actions, with a log tail.

The server is started through a **root backend**, never through the plain adb
shell. A server owned by the adb shell (uid 2000) cannot attach to other apps,
and the shell cannot signal a root-owned process, so Stop used to leave it
running. `frida-server` also needs `CAP_SYS_PTRACE`; whether a given `su` path
keeps it is firmware-dependent, so the app probes `CapEff` and reports the real
result instead of assuming. The HorizonX uid-0 daemon is preferred when it has
the capability (it avoids Magisk's approval path), with Magisk's `su` as the
fallback. The status card shows the server's real uid, backend and whether
`CAP_SYS_PTRACE` is present; **Restart as root** re-launches a shell-owned or
capability-limited server on the best backend. Stop and Uninstall run through
the same root backend, so a root-owned server can actually be signalled and
removed.

An authorization switch must be enabled before installing or starting.
No stealth, anti-tamper bypass or automatic target injection exists.

### Mods

- Package metadata comes from `PackageManager` and the APK zip directory.
- Classification is local and mechanical: Verified means the archive continues
  the installed signing identity; Community means there is no installed copy to
  compare; Experimental means the SDK/ABI/signature cannot work on this device.
- Installation always goes through Android's installer. Nothing is executed
  automatically.
- Backups copy the base APK and any split APKs the platform exposes, plus
  `meta.json`, into app-private storage.
- A mod may declare `developer` in `assets/rootbeer/mod.json`; the UI shows
  "not declared in the APK" otherwise.

### Diagnostics

`DiagnosticReport` writes a plain-text report containing device facts, root
state, ADB state, storage, CPU policies, component settings and the last 30
operations. It is written to the app's external files directory and shared
through `FileProvider`. Credentials and ADB pairing keys are never included.

### Tools

- **Log viewer** — `logcat -d` for this app's own buffer (Android 13+ hides other
  apps' logs from a normal app; the screen says so).
- **Package inspector** — searchable list with manifest, signer and size details.
- **Storage** — volumes plus app data and the largest APKs.
- **Compatibility** — API level, 64-bit ARM, Quest detection, ADB, root, SELinux
  and cpufreq exposure.
- **Update center** — GitHub releases; the APK's package name is verified before
  installation and the platform installer enforces the signing identity.
- **Frida** — see above.

### Developer Hub and Community

The validator parses an APK with `PackageManager` and reports what it actually
contains. Issue forms open `github.com/Jamman101213/HorizonX-Quest-Root/issues/new`
with device facts pre-filled; nothing is submitted until the user presses Submit
on GitHub, and HorizonX does not poll GitHub for status.

## Permissions

| Permission | Why |
|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE` | GitHub release checks |
| `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE` | mDNS discovery of on-device ADB |
| `QUERY_ALL_PACKAGES` | package inspector and mod manager |
| `REQUEST_INSTALL_PACKAGES` | user-initiated APK installation |

Root is never requested as an Android permission; privileged work goes through
the app's own ADB/`su` session and is only attempted when the device exposes it.

## Build

```sh
# from the repository root
export ANDROID_HOME="$HOME/Android/Sdk"        # or C:/Android/Sdk on Windows
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

Build with a JDK 17 toolchain. Set `JAVA_HOME` or pass
`-Dorg.gradle.java.home=...` if the default JDK is newer than AGP supports.

The debug APK is written to `app/build/outputs/apk/debug/`. Release builds are
signed when `keystore.properties` and its keystore exist locally; both are
gitignored and never committed.

## Tests

JVM unit tests cover the pure rules that decide whether a privileged write is
allowed and how an archive is classified:

- `CpuRulesTest` — 12 tests (path validation, governor membership, frequency
  range and advertised-frequency checks, unchanged detection).
- `ModRulesTest` — 7 tests (signing identity, SDK and ABI compatibility).
- `FridaCapsTest` — uid/capability parsing and privilege decisions.
- `PayloadLayoutTest` — 5 tests (payload names, guard ordering, tmp-su rule
  drift, and the no-execution guarantee).

They do not replace device testing.

## Hardware verification

On 2026-12-07 an attached Quest 3 (`eureka`, build `53145330026600520`,
kernel `5.10.252-g6deb404545b9`) was rooted with this build's final payload and
scripts. The session completed (`payload_rc=0`, `SESSION_DONE`), SELinux ended
permissive, `magiskd` stayed up, `root_backend=magisk`, the app UID's
`su -c 'id -u'` returned `0`, and the uid-0 spare daemon also answered. This
run caught and fixed a real hang at the app-UID `su` check: HorizonX's UID is
now allowed before that check and every prompt-capable `su` call has a kill
timeout.

The December 3 `5.10.252-g3da587732ff5` images were extracted and
symbol-verified for both devices: Quest 3 build `53145330034700520` and Quest 3S
build `4183210022500610`. Their `begin_new_exec()` moves the POSIX CPU timer
cleanup before `exec_mmap()` (the 6deb/5f77 kernels run it only after a
successful `exec_mmap()`), which is Meta's fix for the missing-cleanup primitive.
The images are therefore treated as patched on both devices. The December 7
Quest 3 OTA (`53145330037100520`) uses the same g3da kernel and the same fixed
`begin_new_exec()`, so it is patched as well.

On 2026-12-09 the rebuilt Quest 3 payload was run end-to-end on the attached
Quest 3 (`eureka`, build `53145330033300520`, kernel
`5.10.252-g5f77d6a0d7d3`): the first plant read `real=0 eff=2000`, the retry
read `real=0 eff=0`, and the root shell ran. The same run pushed the Quest 3S
payload first and the device gate refused it with `TARGET_MISMATCH`, so the two
binaries remain device-exclusive. The app's manager install command
(`pm install -r -g`) also returned `Success` on this headset.

## What still needs a device

These are **not verified**:

- any root path for a December 3 or newer g3da headset. Static analysis of the
  Quest 3 and Quest 3S g3da vmlinux, plus the failing December 3 Quest 3 run,
  shows the timer-cleanup fix is present; no supported payload targets it;
- the new post-plant Uid retry loop on a Quest 3S. The older 3S run that failed
  after `[+] cred write landed, waking child` came from a build before the
  first-match cred leak and `cred_delta = 4` were final; the retry path is
  compile- and unit-checked but has not yet run on 3S hardware;
- real cpufreq reads and a governor change plus restore;
- the Frida push, digest re-check, start/stop and log tail; the new
  capability-aware root launcher and status reporting are build- and
  unit-tested but were not run against a headset in this change;
- the `/data/local/tmp/su` compatibility path against a real native root tool.
  The session/guard create it and `sh -n` accepts the scripts, but Quest Tools
  is closed-source and was not installed for this change;
- Android installer, backup and restore flows.

## Changelog

See [CHANGELOG.md](CHANGELOG.md).
