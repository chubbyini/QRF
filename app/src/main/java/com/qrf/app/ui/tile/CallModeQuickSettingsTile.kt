package com.qrf.app.ui.tile

import android.app.KeyguardManager
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.qrf.app.QrfApplication
import com.qrf.app.R
import com.qrf.app.domain.model.CallMode

data class CallModeTileState(
    val label: String,
    val subtitle: String,
    val requiresUnlock: Boolean,
    val isActive: Boolean
)

/**
 * Dedicated Quick Settings tile for one-tap cycling of Call Screening Mode.
 * Gates behind device unlock when App Lock is enabled and hides active mode while locked.
 */
class CallModeQuickSettingsTile : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val app = application as? QrfApplication ?: return
        val prefs = app.container.preferences
        handleTileTap(
            readCallMode = { prefs.callMode },
            appLockEnabled = prefs.settings.value.appLockEnabled,
            isDeviceLocked = isTileLocked(),
            onSetCallMode = { next ->
                prefs.callMode = next
                refreshTile()
            },
            onUnlockAndRun = { action -> unlockAndRun(action) }
        )
    }

    private fun isTileLocked(): Boolean {
        val keyguard = getSystemService(KeyguardManager::class.java)
        return isLocked || (keyguard?.isDeviceLocked == true)
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val app = application as? QrfApplication ?: return
        val settings = app.container.preferences.settings.value
        val state = resolveTileState(
            label = getString(R.string.qs_tile_call_mode_label),
            callMode = settings.callMode,
            appLockEnabled = settings.appLockEnabled,
            isDeviceLocked = isTileLocked()
        )
        tile.label = state.label
        tile.subtitle = state.subtitle
        tile.icon = Icon.createWithResource(this, R.drawable.ic_qrf_status_compass)
        tile.state = if (state.isActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    companion object {
        fun nextCallMode(current: CallMode): CallMode =
            FocusQuickSettingsTile.nextCallMode(current)

        fun resolveTileState(
            label: String,
            callMode: CallMode,
            appLockEnabled: Boolean,
            isDeviceLocked: Boolean
        ): CallModeTileState {
            val requiresUnlock = appLockEnabled && isDeviceLocked
            val subtitle = if (requiresUnlock) {
                "Locked"
            } else {
                when (callMode) {
                    CallMode.ALLOW_LIST_ONLY -> "Allow-list only"
                    CallMode.BLOCK_LIST -> "Block-list"
                    CallMode.SILENCE_ALL -> "Silence all"
                }
            }
            return CallModeTileState(
                label = label,
                subtitle = subtitle,
                requiresUnlock = requiresUnlock,
                isActive = !requiresUnlock
            )
        }

        fun handleTileTap(
            readCallMode: () -> CallMode,
            appLockEnabled: Boolean,
            isDeviceLocked: Boolean,
            onSetCallMode: (CallMode) -> Unit,
            onUnlockAndRun: (() -> Unit) -> Unit
        ) {
            val action = {
                onSetCallMode(nextCallMode(readCallMode()))
            }
            if (appLockEnabled && isDeviceLocked) {
                onUnlockAndRun(action)
            } else {
                action()
            }
        }
    }
}
