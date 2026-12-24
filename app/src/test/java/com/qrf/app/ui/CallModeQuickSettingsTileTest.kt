package com.qrf.app.ui

import com.qrf.app.domain.model.CallMode
import com.qrf.app.ui.tile.CallModeQuickSettingsTile
import com.qrf.app.ui.tile.CallModeTileState
import com.qrf.app.ui.tile.FocusQuickSettingsTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallModeQuickSettingsTileTest {

    @Test
    fun `nextCallMode cycles ALLOW_LIST_ONLY to BLOCK_LIST to SILENCE_ALL to ALLOW_LIST_ONLY`() {
        assertEquals(
            FocusQuickSettingsTile.nextCallMode(CallMode.ALLOW_LIST_ONLY),
            CallModeQuickSettingsTile.nextCallMode(CallMode.ALLOW_LIST_ONLY)
        )
        assertEquals(CallMode.BLOCK_LIST, CallModeQuickSettingsTile.nextCallMode(CallMode.ALLOW_LIST_ONLY))
        assertEquals(CallMode.SILENCE_ALL, CallModeQuickSettingsTile.nextCallMode(CallMode.BLOCK_LIST))
        assertEquals(CallMode.ALLOW_LIST_ONLY, CallModeQuickSettingsTile.nextCallMode(CallMode.SILENCE_ALL))
    }

    @Test
    fun `resolveTileState displays QRF Calls label and active CallMode subtitle when unlocked`() {
        assertEquals(
            CallModeTileState(
                label = "QRF Calls",
                subtitle = "Allow-list only",
                requiresUnlock = false,
                isActive = true
            ),
            CallModeQuickSettingsTile.resolveTileState(
                label = "QRF Calls",
                callMode = CallMode.ALLOW_LIST_ONLY,
                appLockEnabled = true,
                isDeviceLocked = false
            )
        )
        assertEquals(
            CallModeTileState(
                label = "QRF Calls",
                subtitle = "Block-list",
                requiresUnlock = false,
                isActive = true
            ),
            CallModeQuickSettingsTile.resolveTileState(
                label = "QRF Calls",
                callMode = CallMode.BLOCK_LIST,
                appLockEnabled = false,
                isDeviceLocked = true
            )
        )
        assertEquals(
            CallModeTileState(
                label = "QRF Calls",
                subtitle = "Silence all",
                requiresUnlock = false,
                isActive = true
            ),
            CallModeQuickSettingsTile.resolveTileState(
                label = "QRF Calls",
                callMode = CallMode.SILENCE_ALL,
                appLockEnabled = false,
                isDeviceLocked = false
            )
        )
    }

    @Test
    fun `resolveTileState hides CallMode behind Locked subtitle when appLockEnabled and device is locked`() {
        for (mode in CallMode.entries) {
            val state = CallModeQuickSettingsTile.resolveTileState(
                label = "QRF Calls",
                callMode = mode,
                appLockEnabled = true,
                isDeviceLocked = true
            )
            assertEquals("QRF Calls", state.label)
            assertEquals("Locked", state.subtitle)
            assertTrue(state.requiresUnlock)
            assertFalse(state.isActive)
        }
    }

    @Test
    fun `handleTileTap gates behind unlockAndRun when appLockEnabled and locked`() {
        var currentMode = CallMode.ALLOW_LIST_ONLY
        var pendingUnlockAction: (() -> Unit)? = null

        CallModeQuickSettingsTile.handleTileTap(
            readCallMode = { currentMode },
            appLockEnabled = true,
            isDeviceLocked = true,
            onSetCallMode = { currentMode = it },
            onUnlockAndRun = { pendingUnlockAction = it }
        )

        // Must not mutate before device unlock completes.
        assertEquals(CallMode.ALLOW_LIST_ONLY, currentMode)
        assertTrue(pendingUnlockAction != null)

        // Once unlocked, action cycles mode.
        pendingUnlockAction!!.invoke()
        assertEquals(CallMode.BLOCK_LIST, currentMode)
    }

    @Test
    fun `handleTileTap cycles CallMode immediately when unlocked or appLock disabled`() {
        var currentMode = CallMode.BLOCK_LIST
        var unlockInvoked = false

        CallModeQuickSettingsTile.handleTileTap(
            readCallMode = { currentMode },
            appLockEnabled = true,
            isDeviceLocked = false,
            onSetCallMode = { currentMode = it },
            onUnlockAndRun = { unlockInvoked = true }
        )

        assertFalse(unlockInvoked)
        assertEquals(CallMode.SILENCE_ALL, currentMode)

        CallModeQuickSettingsTile.handleTileTap(
            readCallMode = { currentMode },
            appLockEnabled = false,
            isDeviceLocked = true,
            onSetCallMode = { currentMode = it },
            onUnlockAndRun = { unlockInvoked = true }
        )

        assertFalse(unlockInvoked)
        assertEquals(CallMode.ALLOW_LIST_ONLY, currentMode)
    }

    @Test
    fun `handleTileTap reads callMode after onUnlockAndRun completes`() {
        var currentMode = CallMode.ALLOW_LIST_ONLY
        var readCount = 0
        var pendingUnlockAction: (() -> Unit)? = null

        CallModeQuickSettingsTile.handleTileTap(
            readCallMode = {
                readCount++
                currentMode
            },
            appLockEnabled = true,
            isDeviceLocked = true,
            onSetCallMode = { currentMode = it },
            onUnlockAndRun = { pendingUnlockAction = it }
        )

        // Mode must not be read before unlock completes.
        assertEquals(0, readCount)

        // Simulate external mode change while locked before user finishes unlocking.
        currentMode = CallMode.BLOCK_LIST
        pendingUnlockAction!!.invoke()

        assertEquals(1, readCount)
        assertEquals(CallMode.SILENCE_ALL, currentMode)
    }
}
