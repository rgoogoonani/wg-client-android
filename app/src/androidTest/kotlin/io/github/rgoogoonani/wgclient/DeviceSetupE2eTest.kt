package io.github.rgoogoonani.wgclient

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Leaves the app ready for e2e/device.sh, which restarts the phone, updates and kills the app. */
@RunWith(AndroidJUnit4::class)
class DeviceSetupE2eTest : E2eBase() {
    override val keepsData get() = true

    @Test
    fun connectAtStartup() {
        val c = add(config("wg"), "boot")
        settings { it.copy(connectOnBoot = true, smartConnect = false, selectedConfigId = c.id) }
    }

    /** e2e/update.sh: a config to find again after the update. */
    @Test
    fun readyForAnUpdate() {
        val c = add(config("wg"), "kept")
        settings { it.copy(connectOnBoot = false, smartConnect = false, selectedConfigId = c.id) }
        // As if it had not looked for updates today.
        File(app.filesDir, "update.json").delete()
    }

    @Test
    fun alwaysOnOnly() {
        val c = add(config("ovpn-udp"), "always on")
        settings { it.copy(connectOnBoot = false, smartConnect = false, selectedConfigId = c.id) }
    }
}
