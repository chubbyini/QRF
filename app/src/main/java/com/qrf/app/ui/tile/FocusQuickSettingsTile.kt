package com.qrf.app.ui.tile

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.qrf.app.QrfApplication
import com.qrf.app.R
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.FocusMode

/**
 * Quick Settings tile for one-tap cycling of Focus Mode (and displaying active Call Mode).
 * Requires device unlock before changing modes when App Lock is enabled.
 */
class FocusQuickSettingsTile : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val app = application as? QrfApplication ?: return
        val prefs = app.container.preferences
        val action = {
            prefs.focusMode = nextFocusMode(prefs.focusMode)
            refreshTile()
        }
        if (isLocked && prefs.settings.value.appLockEnabled) {
            unlockAndRun(action)
        } else {
            action()
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val app = application as? QrfApplication ?: return
        val settings = app.container.preferences.settings.value
        tile.label = focusLabel(settings.focusMode)
        tile.subtitle = if (settings.appLockEnabled && isLocked) {
            "Locked"
        } else {
            callModeLabel(settings.callMode)
        }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_qrf_status_compass)
        tile.state = if (settings.focusMode == FocusMode.ALL) {
            Tile.STATE_INACTIVE
        } else {
            Tile.STATE_ACTIVE
        }
        tile.updateTile()
    }

    companion object {
        fun nextFocusMode(current: FocusMode): FocusMode = when (current) {
            FocusMode.ALL -> FocusMode.WORK_ONLY
            FocusMode.WORK_ONLY -> FocusMode.URGENT_ONLY
            FocusMode.URGENT_ONLY -> FocusMode.SILENT
            FocusMode.SILENT -> FocusMode.ALL
        }

        fun nextCallMode(current: CallMode): CallMode = when (current) {
            CallMode.ALLOW_LIST_ONLY -> CallMode.BLOCK_LIST
            CallMode.BLOCK_LIST -> CallMode.SILENCE_ALL
            CallMode.SILENCE_ALL -> CallMode.ALLOW_LIST_ONLY
        }

        fun focusLabel(mode: FocusMode): String = when (mode) {
            FocusMode.ALL -> "Focus: All"
            FocusMode.WORK_ONLY -> "Focus: Work"
            FocusMode.URGENT_ONLY -> "Focus: Urgent"
            FocusMode.SILENT -> "Focus: Silent"
        }

        fun callModeLabel(mode: CallMode): String = when (mode) {
            CallMode.ALLOW_LIST_ONLY -> "Calls: Allow-list"
            CallMode.BLOCK_LIST -> "Calls: Block-list"
            CallMode.SILENCE_ALL -> "Calls: Silence"
        }
    }
}
