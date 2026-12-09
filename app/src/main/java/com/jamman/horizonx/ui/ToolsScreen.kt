package com.jamman.horizonx.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jamman.horizonx.RootbeerApp
import com.jamman.horizonx.adb.AdbState
import com.jamman.horizonx.core.DeviceInfo
import com.jamman.horizonx.core.DeviceSnapshot
import com.jamman.horizonx.core.DiagnosticReport
import com.jamman.horizonx.core.Shell
import com.jamman.horizonx.data.AppSettings
import com.jamman.horizonx.mods.ModBackup
import com.jamman.horizonx.mods.PackageEntry
import com.jamman.horizonx.root.CompatibilityStatus
import com.jamman.horizonx.root.KernelCompatibility
import com.jamman.horizonx.root.RootSession
import com.jamman.horizonx.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class ToolsSection(
    val label: String,
    val subtitle: String,
    val icon: ImageVector,
) {
    MAGISK_DOCTOR("Magisk Doctor", "10-point root & Magisk health audit, 1-tap repair, Zygisk", Icons.Rounded.HealthAndSafety),
    MAGISK_MODULES("Magisk Modules", "Enable, disable, or mark modules for removal", Icons.Rounded.Extension),
    ROOT_SHELL("Root shell", "Run root or ADB shell commands with 1-tap presets", Icons.Rounded.Terminal),
    POWER("Power & Magisk controls", "Restart Magisk, soft reboot, and inspect guard.sh", Icons.Rounded.PowerSettingsNew),
    FRIDA_DOCTOR("Frida Server Doctor", "7-check Frida audit, port 27042, 1-tap repair, target PIDs", Icons.Rounded.BugReport),
    FRIDA_SERVER("Frida server", "Install, start, stop, and uninstall a user-supplied server", Icons.Rounded.BugReport),
    MONITOR("Live System Monitor", "Battery, thermals, RAM, uptime, and top processes", Icons.Rounded.Memory),
    KERNEL("Kernel compatibility", "Supported kernels, patched builds, and safety guidance", Icons.AutoMirrored.Rounded.FactCheck),
    DEVICE("Device information", "Model, build, kernel, RAM and volumes", Icons.Rounded.Devices),
    LOGS("Log viewer", "A real logcat dump with a filter", Icons.Rounded.Terminal),
    PACKAGES("Package inspector", "Manifest, signer, ABIs and sizes", Icons.Rounded.Extension),
    STORAGE("Storage overview", "Volumes, app data and the largest APKs", Icons.Rounded.SdStorage),
    BACKUPS("Backup manager", "Restore or delete local package backups", Icons.Rounded.Archive),
    COMPAT("Compatibility checker", "What this device supports right now", Icons.AutoMirrored.Rounded.FactCheck),
    DIAGNOSTICS("Diagnostic report", "Collect and export a report", Icons.Rounded.BugReport),
    UPDATE("Update center", "Release channel and integrity", Icons.Rounded.SystemUpdate),
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ToolsScreen(
    app: RootbeerApp,
    settings: AppSettings,
    adbState: AdbState,
    rootStateRooted: Boolean,
    updateState: Updater.State,
    snackbarHostState: SnackbarHostState,
    onCheckUpdate: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onOpenReleases: () -> Unit,
    focus: ToolsSection? = null,
    onFocusConsumed: () -> Unit = {},
) {
    val context = LocalContext.current
    var snapshot by remember { mutableStateOf<DeviceSnapshot?>(null) }
    var refreshToken by remember { mutableStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf<ToolsSection?>(focus) }
    var scrollTarget by remember { mutableStateOf<ToolsSection?>(null) }
    val bringIntoView = remember { BringIntoViewRequester() }

    LaunchedEffect(refreshToken) {
        snapshot = DeviceInfo.snapshot(context, adb = app.adb)
    }

    LaunchedEffect(focus) {
        if (focus != null) {
            expanded = focus
            scrollTarget = focus
            onFocusConsumed()
        }
    }

    LaunchedEffect(scrollTarget) {
        if (scrollTarget != null) {
            // Wait for the expanded content to finish its first layout pass.
            delay(180)
            runCatching { bringIntoView.bringIntoView() }
            scrollTarget = null
        }
    }

    val visible = ToolsSection.entries.filter { section ->
        query.isBlank() ||
            section.label.contains(query, ignoreCase = true) ||
            section.subtitle.contains(query, ignoreCase = true)
    }

    PageColumn {
        BeerCard {
            CardHeader(
                title = "Tools",
                subtitle = "Every utility works on this page. Tap a card to use it inline.",
                icon = Icons.Rounded.Folder,
                trailing = {
                    IconButton(onClick = { refreshToken++ }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh device facts")
                    }
                },
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Filter tools") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${visible.size} of ${ToolsSection.entries.size} tools",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                if (expanded != null) {
                    TextButton(onClick = { expanded = null }) { Text("Collapse all") }
                }
            }
        }
        if (visible.isEmpty()) {
            BeerCard {
                EmptyState(
                    icon = Icons.Rounded.Search,
                    title = "No tools match",
                    body = "Clear the filter to see every tool.",
                )
            }
        }
        visible.forEach { section ->
            val open = expanded == section
            Column(
                modifier = if (section == scrollTarget) {
                    Modifier.bringIntoViewRequester(bringIntoView)
                } else {
                    Modifier
                },
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
            BeerCard(
                onClick = { expanded = if (open) null else section },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = section.icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = section.label,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = section.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (open) "Collapse" else "Expand",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (open) {
                when (section) {
                    ToolsSection.MAGISK_DOCTOR -> MagiskDoctorScreen(
                        app = app,
                        adbState = adbState,
                        onOpenModules = { expanded = ToolsSection.MAGISK_MODULES },
                        snackbarHostState = snackbarHostState,
                        embedded = true,
                    )
                    ToolsSection.MAGISK_MODULES -> MagiskModulesScreen(
                        app = app,
                        adbState = adbState,
                        snackbarHostState = snackbarHostState,
                        embedded = true,
                    )
                    ToolsSection.ROOT_SHELL -> RootShellScreen(
                        app = app,
                        adbState = adbState,
                        rootAvailable = rootStateRooted,
                        snackbarHostState = snackbarHostState,
                        embedded = true,
                    )
                    ToolsSection.POWER -> PowerControlsScreen(
                        app = app,
                        adbState = adbState,
                        rootAvailable = rootStateRooted,
                        snackbarHostState = snackbarHostState,
                        embedded = true,
                    )
                    ToolsSection.FRIDA_DOCTOR -> FridaDoctorScreen(
                        app = app,
                        adbState = adbState,
                        snackbarHostState = snackbarHostState,
                        embedded = true,
                    )
                    ToolsSection.FRIDA_SERVER -> FridaScreen(
                        app = app,
                        adbState = adbState,
                        snackbarHostState = snackbarHostState,
                        embedded = true,
                    )
                    ToolsSection.MONITOR -> SystemMonitorScreen(
                        app = app,
                        adbState = adbState,
                        embedded = true,
                    )
                    ToolsSection.KERNEL -> KernelCompatPage(snackbarHostState)
                    ToolsSection.DEVICE -> DevicePage(snapshot)
                    ToolsSection.LOGS -> LogPage(snackbarHostState)
                    ToolsSection.PACKAGES -> PackagePage(app, snackbarHostState)
                    ToolsSection.STORAGE -> StoragePage(app, snapshot)
                    ToolsSection.BACKUPS -> BackupPage(app, snackbarHostState)
                    ToolsSection.COMPAT -> CompatPage(app, snapshot, adbState, rootStateRooted)
                    ToolsSection.DIAGNOSTICS -> DiagnosticsPage(app, snapshot, settings, adbState, rootStateRooted)
                    ToolsSection.UPDATE -> UpdatePage(
                        app = app,
                        state = updateState,
                        onCheck = onCheckUpdate,
                        onDownload = onDownloadUpdate,
                        onInstall = onInstallUpdate,
                        onOpenReleases = onOpenReleases,
                    )
                }
            }
            }
        }
        Spacer(Modifier.size(16.dp))
    }
}

@Composable
private fun DevicePage(snapshot: DeviceSnapshot?) {
    val device = snapshot
    if (device == null) {
        ToolColumn(embedded = true) {
            BeerCard {
                CardHeader("Device information", "Reading this device…")
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
            }
            Spacer(Modifier.size(16.dp))
        }
        return
    }
    ToolColumn(embedded = true) {
        BeerCard {
            CardHeader("Build", device.fingerprint.ifBlank { "—" })
            KeyValueRow("Manufacturer", device.manufacturer.ifBlank { "—" })
            KeyValueRow("Model", device.model.ifBlank { "—" })
            KeyValueRow("Device", device.device.ifBlank { "—" }, mono = true)
            KeyValueRow("Product", device.product.ifBlank { "—" }, mono = true)
            KeyValueRow("Board", device.board.ifBlank { "—" }, mono = true)
            KeyValueRow("Android", "${device.androidRelease} (API ${device.sdkInt})")
            KeyValueRow("Build ID", device.buildId.ifBlank { "—" }, mono = true)
            KeyValueRow("Security patch", device.securityPatch.ifBlank { "—" })
            KeyValueRow("Kernel", device.kernel.ifBlank { "—" }, mono = true)
        }
        BeerCard {
            CardHeader("Hardware")
            KeyValueRow("SoC", listOf(device.socManufacturer, device.socModel)
                .filter { it.isNotBlank() }.joinToString(" ").ifBlank { "not reported" })
            KeyValueRow("Architecture", device.abis.joinToString(", ").ifBlank { "—" }, mono = true)
            KeyValueRow("RAM total", DeviceInfo.formatBytes(device.totalRamBytes))
            KeyValueRow("RAM available", DeviceInfo.formatBytes(device.availableRamBytes))
            KeyValueRow("Uptime", DeviceInfo.formatUptime(device.uptimeMillis))
            KeyValueRow(
                "SELinux",
                when (device.selinuxEnforcing) {
                    true -> "Enforcing"
                    false -> "Permissive"
                    null -> "Unknown"
                },
            )
            KeyValueRow(
                "Root",
                if (device.root.available) device.root.implementation
                else "Not available",
            )
        }
        device.storage.forEach { volume ->
            BeerCard {
                CardHeader(volume.label, volume.path)
                KeyValueRow("Total", DeviceInfo.formatBytes(volume.totalBytes))
                KeyValueRow("Free", DeviceInfo.formatBytes(volume.freeBytes))
                KeyValueRow("Used", DeviceInfo.formatBytes(volume.usedBytes))
                KeyValueRow("Removable", if (volume.removable) "Yes" else "No")
            }
        }
        Spacer(Modifier.size(16.dp))
    }
}

@Composable
private fun LogPage(snackbarHostState: SnackbarHostState) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var filter by remember { mutableStateOf("") }
    var token by remember { mutableStateOf(0) }

    LaunchedEffect(token) {
        loading = true
        lines = withContext(Dispatchers.IO) {
            val result = Shell.run("logcat -d -v threadtime -t 500 2>&1", timeoutMs = 12_000)
            result.output.lines().filter { it.isNotBlank() }.takeLast(500)
        }
        loading = false
    }

    val visible = if (filter.isBlank()) lines
    else lines.filter { it.contains(filter, ignoreCase = true) }

    ToolColumn(embedded = true) {
        BeerCard {
            CardHeader(
                title = "logcat",
                subtitle = "Android only exposes this app's own entries without root. With " +
                    "root available, use the terminal tools on your PC for a full buffer.",
                icon = Icons.Rounded.Terminal,
                trailing = {
                    if (loading) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    }
                },
            )
            OutlinedTextField(
                value = filter,
                onValueChange = { filter = it },
                label = { Text("Filter") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { token++ }) { Text("Reload") }
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(visible.joinToString("\n")))
                        scope.launch { snackbarHostState.showSnackbar("Log copied") }
                    },
                    enabled = visible.isNotEmpty(),
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy")
                }
            }
            if (visible.isEmpty() && !loading) {
                NoteBanner(
                    "No log lines matched. Android 13+ hides other apps' logs from a normal " +
                        "app, so an empty buffer here does not mean the device logged nothing.",
                    NoteTone.INFO,
                )
            }
        }
        BeerCard {
            if (visible.isEmpty()) {
                EmptyState(
                    icon = Icons.Rounded.Terminal,
                    title = if (loading) "Reading…" else "No entries",
                    body = "Reload to take a fresh dump.",
                )
            } else {
                Text(
                    text = visible.joinToString("\n"),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }
        Spacer(Modifier.size(16.dp))
    }
}

@Composable
private fun PackagePage(app: RootbeerApp, snackbarHostState: SnackbarHostState) {
    var packages by remember { mutableStateOf<List<PackageEntry>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<PackageEntry?>(null) }
    var loading by remember { mutableStateOf(true) }
    var token by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(token) {
        loading = true
        packages = app.mods.installed(includeSystem = true)
        loading = false
    }

    val filtered = packages.filter {
        search.isBlank() || it.label.contains(search, ignoreCase = true) ||
            it.packageName.contains(search, ignoreCase = true)
    }

    ToolColumn(embedded = true) {
        BeerCard {
            CardHeader(
                "Installed packages",
                "${packages.size} package(s), including system apps",
                icon = Icons.Rounded.Extension,
                trailing = {
                    if (loading) CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                },
            )
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                label = { Text("Search") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (filtered.size > 60) {
            Text(
                "Showing 60 of ${filtered.size}. Use the search field to narrow the list.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        filtered.take(60).forEach { entry ->
            BeerCard(onClick = { selected = entry }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(entry.label, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            entry.packageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(entry.versionLabel, style = MaterialTheme.typography.labelMedium)
                        Text(
                            if (entry.isSystem) "system" else "user",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (filtered.isEmpty() && !loading) {
            BeerCard {
                EmptyState(Icons.Rounded.Extension, "No matches", "Change the search text.")
            }
        }
        Spacer(Modifier.size(16.dp))
    }

    selected?.let { entry ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(entry.label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    KeyValueRow("Package", entry.packageName, mono = true)
                    KeyValueRow("Version", "${entry.versionLabel} (${entry.versionCode})")
                    KeyValueRow("Min / target", "${entry.minSdk} / ${entry.targetSdk}")
                    KeyValueRow("Category", entry.category.label)
                    KeyValueRow("APK", DeviceInfo.formatBytes(entry.apkBytes))
                    KeyValueRow("Splits", entry.splitApks.size.toString())
                    KeyValueRow("Signer", entry.signer.ifBlank { "unknown" }, mono = true)
                    KeyValueRow("ABIs", entry.abis.joinToString(", ").ifBlank { "—" })
                    KeyValueRow("Installer", entry.installer ?: "unknown")
                    KeyValueRow("Enabled", if (entry.isEnabled) "Yes" else "No")
                    KeyValueRow("Path", entry.apkPath, mono = true)
                }
            },
            confirmButton = { TextButton(onClick = { selected = null }) { Text("Close") } },
            dismissButton = {
                TextButton(onClick = {
                    selected = null
                    scope.launch {
                        val backup = app.mods.backup(entry)
                        snackbarHostState.showSnackbar(
                            if (backup != null) "Backed up ${entry.label}" else "Backup failed"
                        )
                    }
                }) { Text("Backup") }
            },
        )
    }
}

@Composable
private fun StoragePage(app: RootbeerApp, snapshot: DeviceSnapshot?) {
    var packages by remember { mutableStateOf<List<PackageEntry>>(emptyList()) }
    LaunchedEffect(Unit) { packages = app.mods.installed(includeSystem = true) }
    val context = LocalContext.current
    var appBytes by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) {
        appBytes = withContext(Dispatchers.IO) { DeviceInfo.appDataBytes(context) }
    }
    val largest = packages.sortedByDescending { it.apkBytes }.take(10)

    ToolColumn(embedded = true) {
        snapshot?.storage?.forEach { volume ->
            BeerCard {
                CardHeader(volume.label, volume.path)
                KeyValueRow("Total", DeviceInfo.formatBytes(volume.totalBytes))
                KeyValueRow("Used", DeviceInfo.formatBytes(volume.usedBytes))
                KeyValueRow("Free", DeviceInfo.formatBytes(volume.freeBytes))
            }
        }
        BeerCard {
            CardHeader("HORIZONX", "Data this app owns")
            KeyValueRow("Files + cache", DeviceInfo.formatBytes(appBytes))
        }
        BeerCard {
            CardHeader("Largest packages", "Base APK size only")
            largest.forEach { entry ->
                KeyValueRow(entry.label.take(28), DeviceInfo.formatBytes(entry.apkBytes))
            }
        }
        Spacer(Modifier.size(16.dp))
    }
}

@Composable
private fun BackupPage(app: RootbeerApp, snackbarHostState: SnackbarHostState) {
    var backups by remember { mutableStateOf<List<ModBackup>>(emptyList()) }
    var token by remember { mutableStateOf(0) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(token) { backups = app.mods.backups() }

    ToolColumn(embedded = true) {
        BeerCard {
            CardHeader(
                "Local backups",
                "APKs copied into HorizonX's private storage.",
                icon = Icons.Rounded.Archive,
            )
            if (backups.isEmpty()) {
                EmptyState(
                    Icons.Rounded.Archive,
                    "No backups",
                    "Back up a package from the Mods screen.",
                )
            }
        }
        backups.forEach { backup ->
            BeerCard {
                Text(backup.label, style = MaterialTheme.typography.bodyLarge)
                Text(
                    "${backup.packageName} · v${backup.versionName} (${backup.versionCode})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    "${DeviceInfo.formatBytes(backup.bytes)} · ${formatEpoch(backup.createdAt)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        scope.launch {
                            val ok = restoreBackup(context, backup)
                            snackbarHostState.showSnackbar(
                                if (ok) "Opened the installer for ${backup.label}"
                                else "No installer could start for ${backup.label}"
                            )
                        }
                    }) { Text("Restore") }
                    TextButton(onClick = {
                        if (app.mods.deleteBackup(backup)) token++
                    }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Delete")
                    }
                }
            }
        }
        Spacer(Modifier.size(16.dp))
    }
}

@Composable
private fun CompatPage(
    app: RootbeerApp,
    snapshot: DeviceSnapshot?,
    adbState: AdbState,
    rooted: Boolean,
) {
    val device = snapshot
    val checks = buildList {
        add(Triple("Android API", "API ${device?.sdkInt ?: 0}", (device?.sdkInt ?: 0) >= 30))
        add(Triple("64-bit ARM", device?.abis?.firstOrNull() ?: "unknown", device?.abis?.any {
            it.contains("arm64")
        } == true))
        add(Triple("Meta Quest", if (device?.isQuest == true) "yes" else "no", device?.isQuest == true))
        add(Triple("Wireless ADB", if (adbState is AdbState.Connected) "connected" else "offline",
            adbState is AdbState.Connected))
        add(Triple("Root", if (rooted) "available" else "not available", rooted))
        add(Triple("SELinux", when (device?.selinuxEnforcing) {
            true -> "enforcing"
            false -> "permissive"
            null -> "unknown"
        }, device?.selinuxEnforcing != null))
        add(Triple("cpufreq", if (File("/sys/devices/system/cpu/cpufreq").isDirectory) "exposed"
        else "missing", File("/sys/devices/system/cpu/cpufreq").isDirectory))
    }

    ToolColumn(embedded = true) {
        BeerCard {
            CardHeader(
                "Compatibility",
                "Each line is a real check against this device.",
                icon = Icons.AutoMirrored.Rounded.FactCheck,
            )
            checks.forEach { (label, value, ok) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(color = if (ok) BeerGreen else BeerAmber)
                    Spacer(Modifier.width(10.dp))
                    Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        value,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            NoteBanner(
                "A missing item is not an error: it means that feature is unsupported on " +
                    "this device and the app will not pretend otherwise.",
                NoteTone.INFO,
            )
        }
        Spacer(Modifier.size(16.dp))
    }
}

@Composable
private fun DiagnosticsPage(
    app: RootbeerApp,
    snapshot: DeviceSnapshot?,
    settings: AppSettings,
    adbState: AdbState,
    rooted: Boolean,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val activity by app.activity.state.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var lastPath by remember { mutableStateOf<String?>(null) }

    val device = snapshot
    ToolColumn(embedded = true) {
        BeerCard {
            CardHeader(
                "What the report contains",
                "Device, build, root, permissions, components, CPU and the latest operations.",
                icon = Icons.Rounded.BugReport,
            )
            KeyValueRow("Device", device?.let { "${it.manufacturer} ${it.model}" } ?: "unavailable")
            KeyValueRow("Android", device?.let { "${it.androidRelease} (API ${it.sdkInt})" } ?: "—")
            KeyValueRow("Root", if (rooted) "available" else "not available")
            KeyValueRow("ADB", if (adbState is AdbState.Connected) "connected" else "offline")
            KeyValueRow("Operations", activity.size.toString())
            NoteBanner(
                "Logs are not uploaded automatically; the report is written to this device " +
                    "and only leaves it when you share it.",
                NoteTone.INFO,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        busy = true
                        scope.launch {
                            val policies = app.cpu.snapshot().policies
                            val file = DiagnosticReport.write(
                                context = context,
                                version = app.updater.currentVersion(),
                                device = device,
                                settings = settings,
                                adbState = adbState,
                                rooted = rooted,
                                activity = activity,
                                policies = policies,
                            )
                            busy = false
                            lastPath = file?.absolutePath
                            if (file != null) {
                                DiagnosticReport.share(context, file)
                            }
                        }
                    },
                    enabled = !busy,
                ) {
                    if (busy) CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                    ) else Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (busy) "Collecting…" else "Create and share")
                }
            }
            lastPath?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.size(16.dp))
    }
}

@Composable
private fun KernelCompatPage(snackbarHostState: SnackbarHostState) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val report = remember { KernelCompatibility.detectLocal() }
    val statusColor = when (report.status) {
        CompatibilityStatus.SUPPORTED -> BeerGreen
        CompatibilityStatus.UNKNOWN -> BeerAmber
        CompatibilityStatus.PATCHED_BUILD,
        CompatibilityStatus.UNSUPPORTED_KERNEL,
        CompatibilityStatus.UNSUPPORTED_DEVICE -> BeerRed
    }

    ToolColumn(embedded = true) {
        BeerCard {
            CardHeader(
                title = report.headline,
                subtitle = report.summary,
                icon = Icons.AutoMirrored.Rounded.FactCheck,
                trailing = {
                    StatusPill(
                        text = report.status.name.replace('_', ' '),
                        color = statusColor,
                    )
                },
            )
            KeyValueRow("Device", "${report.deviceDisplay} (${report.device.ifBlank { "unknown" }})")
            KeyValueRow("Kernel", report.kernel.ifBlank { "unknown" }, mono = true)
            KeyValueRow("OS build", report.osBuild.ifBlank { "unknown" }, mono = true)
            KeyValueRow(
                "Supported kernels",
                RootSession.supportedKernels(report.device)
                    .ifEmpty { RootSession.SUPPORTED_KERNELS }
                    .joinToString(", "),
                mono = true,
            )
            if (report.guidance.isNotEmpty()) {
                ThinDivider()
                Text("Guidance", style = MaterialTheme.typography.titleSmall)
                report.guidance.forEach { line ->
                    Text(
                        text = "• $line",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            OutlinedButton(onClick = {
                clipboard.setText(AnnotatedString(report.copyableSummary()))
                scope.launch { snackbarHostState.showSnackbar("Compatibility info copied") }
            }) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text("Copy device info")
            }
            NoteBanner(
                "HorizonX refuses patched OS builds and unverified kernels. The Quest 3S " +
                    "method never runs on a Quest 3, and vice versa.",
                NoteTone.WARN,
            )
        }
    }
}

@Composable
private fun UpdatePage(
    app: RootbeerApp,
    state: Updater.State,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
    onOpenReleases: () -> Unit,
) {
    val activity by app.activity.state.collectAsState()
    val updates = activity.filter { it.category == "UPDATE" }.take(4)
    ToolColumn(embedded = true) {
        BeerCard {
            CardHeader(
                "Release channel",
                "github.com/Jamman101213/HorizonX-Quest-Root",
                icon = Icons.Rounded.SystemUpdate,
            )
            KeyValueRow("Installed", app.updater.currentVersion())
            KeyValueRow("ADB client", "libadb 3.1.1 (bundled)")
            KeyValueRow("TLS", "Conscrypt 2.10.0 (bundled)")
            KeyValueRow("Frida", "user-supplied · Tools → Frida server")
            KeyValueRow("Component channel", "ships with the app")
            when (state) {
                is Updater.State.Available -> {
                    KeyValueRow("Available", state.version)
                    KeyValueRow("Download", DeviceInfo.formatBytes(state.size))
                    if (state.notes.isNotBlank()) {
                        Text(
                            state.notes,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                is Updater.State.Ready -> KeyValueRow("Downloaded", state.version)
                is Updater.State.UpToDate -> KeyValueRow("Latest", state.latest)
                is Updater.State.Downloading -> KeyValueRow(
                    "Downloading",
                    "${(state.progress * 100).toInt()}%",
                )
                is Updater.State.Error -> Unit
                else -> Unit
            }
            UpdateStatus(
                state = state,
                currentVersion = app.updater.currentVersion(),
                onCheck = onCheck,
                onDownload = onDownload,
                onInstall = onInstall,
                onOpenReleases = onOpenReleases,
            )
            if (updates.isNotEmpty()) {
                ThinDivider()
                Text("Update history", style = MaterialTheme.typography.titleSmall)
                updates.forEach { event ->
                    KeyValueRow(
                        formatEpoch(event.at),
                        "${event.title} — ${event.detail}",
                    )
                }
            }
            NoteBanner(
                "Android only installs an APK signed with the same key as the installed " +
                    "HorizonX. The release tag and asset come from GitHub; the app refuses " +
                    "an APK with a different package name or signing certificate.",
                NoteTone.INFO,
            )
        }
        Spacer(Modifier.size(16.dp))
    }
}

