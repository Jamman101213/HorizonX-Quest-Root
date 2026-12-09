package com.jamman.horizonx

import android.app.Application
import com.jamman.horizonx.adb.AdbController
import com.jamman.horizonx.ai.AiConversationStore
import com.jamman.horizonx.ai.AiKeyStore
import com.jamman.horizonx.core.ActivityLog
import com.jamman.horizonx.core.RootOps
import com.jamman.horizonx.core.RootStatus
import com.jamman.horizonx.cpu.CpuManager
import com.jamman.horizonx.data.SettingsStore
import com.jamman.horizonx.frida.FridaManager
import com.jamman.horizonx.mods.ModManager
import com.jamman.horizonx.root.MagiskDoctor
import com.jamman.horizonx.root.RootSession
import com.jamman.horizonx.update.Updater
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class RootbeerApp : Application() {
    lateinit var settings: SettingsStore
        private set

    lateinit var adb: AdbController
        private set

    lateinit var rootSession: RootSession
        private set

    lateinit var updater: Updater
        private set

    lateinit var activity: ActivityLog
        private set

    lateinit var cpu: CpuManager
        private set

    lateinit var mods: ModManager
        private set

    lateinit var aiKeys: AiKeyStore
        private set

    lateinit var conversations: AiConversationStore
        private set

    lateinit var frida: FridaManager
        private set

    lateinit var doctor: MagiskDoctor
        private set

    // One cached root probe for every screen that needs a capability answer.
    // Screens that show diagnostics still re-probe through DeviceInfo/RootOps.
    private val _rootStatus = MutableStateFlow<RootStatus?>(null)
    val rootStatus: StateFlow<RootStatus?> = _rootStatus.asStateFlow()

    suspend fun probeRoot(): RootStatus {
        val status = RootOps.detect(adb)
        _rootStatus.value = status
        return status
    }

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        adb = AdbController(this, settings)
        activity = ActivityLog(this)
        rootSession = RootSession(this, adb, settings, activity)
        updater = Updater(this, adb, activity)
        cpu = CpuManager(this, activity, adb)
        mods = ModManager(this, activity)
        aiKeys = AiKeyStore(this)
        conversations = AiConversationStore(this)
        frida = FridaManager(this, adb, activity)
        doctor = MagiskDoctor(this, adb, activity)
    }
}
