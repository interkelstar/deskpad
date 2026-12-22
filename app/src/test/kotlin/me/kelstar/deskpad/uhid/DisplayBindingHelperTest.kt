package me.kelstar.deskpad.uhid

import me.kelstar.deskpad.adb.DeskPadAdbManager
import me.kelstar.deskpad.adb.WirelessPairingCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException

class DisplayBindingHelperTest {

    private fun sampleImeDump(
        inputShown: Boolean,
        displayLine: String,
    ): String = """
        mUserDataRepository:
          $displayLine
          mVisibilityStateComputer:
            mImeHiddenByDisplayPolicy=false
            mInputShown=$inputShown
    """.trimIndent()

    private fun sampleWindowDump(
        imeDisplayId: Int,
        viewVisibility: String = "0x0",
        hasSurface: Boolean = true,
        isOnScreen: Boolean = true,
        lastHidden: Boolean = false,
    ): String = """
          Window #6 Window{c7b1ffc u0 StatusBar}:
            mDisplayId=0 mViewVisibility=0x0 mHasSurface=true isOnScreen=true
          Window #7 Window{dda9afb u0 InputMethod}:
            mDisplayId=$imeDisplayId mSession=Session{68ca11b 6619:u0a10223}
            mViewVisibility=$viewVisibility mHaveFrame=true mObscured=false
            mHasSurface=$hasSurface isReadyForDisplay()=$hasSurface
            WindowStateAnimator{917573c InputMethod}:
              mDrawState=HAS_DRAWN       mLastHidden=$lastHidden
            isOnScreen=$isOnScreen
          Window #8 Window{8190e1d u0 me.kelstar.deskpad/me.kelstar.deskpad.MainActivity}:
            mDisplayId=0 mViewVisibility=0x0 mHasSurface=true isOnScreen=true
    """.trimIndent()

    @Test
    fun returnsTrue_whenAndroid16SelectedDisplayAndWindowMatchExternalDisplay() {
        val imeDump = sampleImeDump(inputShown = true, displayLine = "mSelectedDisplayId=7")
        val winDump = sampleWindowDump(imeDisplayId = 7)
        assertTrue(DisplayBindingHelper.isExternalImeVisibleInDumps(7, imeDump, winDump))
    }

    @Test
    fun returnsTrue_whenAndroid12To15CurTokenDisplayIdAndWindowMatchExternalDisplay() {
        val imeDump = sampleImeDump(inputShown = true, displayLine = "mCurTokenDisplayId=3")
        val winDump = sampleWindowDump(imeDisplayId = 3)
        assertTrue(DisplayBindingHelper.isExternalImeVisibleInDumps(3, imeDump, winDump))
    }

    @Test
    fun returnsFalse_whenPhoneKeyboardIsOpenOnDisplay0() {
        val imeDump = sampleImeDump(inputShown = true, displayLine = "mSelectedDisplayId=0")
        val winDump = sampleWindowDump(imeDisplayId = 0)
        assertFalse(DisplayBindingHelper.isExternalImeVisibleInDumps(7, imeDump, winDump))
    }

    @Test
    fun returnsFalse_whenDisplayFieldMissingInImeDump_failClosed() {
        val imeDump = sampleImeDump(inputShown = true, displayLine = "mDeviceId=0")
        val winDump = sampleWindowDump(imeDisplayId = 7)
        assertFalse(DisplayBindingHelper.isExternalImeVisibleInDumps(7, imeDump, winDump))
    }

    @Test
    fun returnsFalse_whenImeWindowIsHiddenOrMidTeardown() {
        val imeDump = sampleImeDump(inputShown = true, displayLine = "mSelectedDisplayId=7")
        assertFalse(
            DisplayBindingHelper.isExternalImeVisibleInDumps(
                7,
                imeDump,
                sampleWindowDump(imeDisplayId = 7, viewVisibility = "0x8"),
            )
        )
        assertFalse(
            DisplayBindingHelper.isExternalImeVisibleInDumps(
                7,
                imeDump,
                sampleWindowDump(imeDisplayId = 7, isOnScreen = false),
            )
        )
        assertFalse(
            DisplayBindingHelper.isExternalImeVisibleInDumps(
                7,
                imeDump,
                sampleWindowDump(imeDisplayId = 7, lastHidden = true),
            )
        )
        assertFalse(
            DisplayBindingHelper.isExternalImeVisibleInDumps(
                7,
                imeDump,
                sampleWindowDump(imeDisplayId = 7, hasSurface = false),
            )
        )
    }

    @Test
    fun returnsFalse_whenInputShownIsFalse() {
        val imeDump = sampleImeDump(inputShown = false, displayLine = "mSelectedDisplayId=7")
        val winDump = sampleWindowDump(imeDisplayId = 7)
        assertFalse(DisplayBindingHelper.isExternalImeVisibleInDumps(7, imeDump, winDump))
    }

    @Test
    fun parseUsbDebuggingSetting_handlesAllValues() {
        assertEquals(true, DisplayBindingHelper.parseUsbDebuggingSetting("1\n"))
        assertEquals(true, DisplayBindingHelper.parseUsbDebuggingSetting(" 1\r\n"))
        assertEquals(false, DisplayBindingHelper.parseUsbDebuggingSetting("0\n"))
        assertEquals(false, DisplayBindingHelper.parseUsbDebuggingSetting("null\n"))
        assertNull(DisplayBindingHelper.parseUsbDebuggingSetting(""))
        assertNull(DisplayBindingHelper.parseUsbDebuggingSetting("Permission denial"))
        assertNull(DisplayBindingHelper.parseUsbDebuggingSetting(null))
    }

    @Test
    fun parseLaunchUsbDebugging_handlesPtyCrlfAndNoise() {
        assertEquals(true, DeskPadAdbManager.parseLaunchUsbDebugging("some warning\r\nUSB_ADB=1\r\nSTARTED\r\n"))
        assertEquals(false, DeskPadAdbManager.parseLaunchUsbDebugging("USB_ADB=0\r\nSTARTED\r\n"))
        assertEquals(false, DeskPadAdbManager.parseLaunchUsbDebugging("USB_ADB=null\nSTARTED"))
        assertNull(DeskPadAdbManager.parseLaunchUsbDebugging("USB_ADB=\r\nSTARTED"))
        assertNull(DeskPadAdbManager.parseLaunchUsbDebugging("STARTED\r\n"))
    }

    @Test
    fun isEligibleExternalDisplay_rejectsVirtualOverlayInternalAndOffDisplays() {
        assertTrue(
            DisplayBindingHelper.isEligibleExternalDisplay(
                displayId = 2,
                uniqueId = "local:12345",
                type = DisplayBindingHelper.DISPLAY_TYPE_EXTERNAL,
                state = DisplayBindingHelper.DISPLAY_STATE_ON,
            )
        )
        assertTrue(
            DisplayBindingHelper.isEligibleExternalDisplay(
                displayId = 3,
                uniqueId = "wifi:cast",
                type = DisplayBindingHelper.DISPLAY_TYPE_WIFI,
                state = DisplayBindingHelper.DISPLAY_STATE_ON,
            )
        )
        assertFalse(
            DisplayBindingHelper.isEligibleExternalDisplay(
                displayId = 4,
                uniqueId = "virtual:screenrecord",
                type = DisplayBindingHelper.DISPLAY_TYPE_VIRTUAL,
                state = DisplayBindingHelper.DISPLAY_STATE_ON,
            )
        )
        assertFalse(
            DisplayBindingHelper.isEligibleExternalDisplay(
                displayId = 5,
                uniqueId = "overlay:1",
                type = DisplayBindingHelper.DISPLAY_TYPE_OVERLAY,
                state = DisplayBindingHelper.DISPLAY_STATE_ON,
            )
        )
        assertFalse(
            DisplayBindingHelper.isEligibleExternalDisplay(
                displayId = 2,
                uniqueId = "local:12345",
                type = DisplayBindingHelper.DISPLAY_TYPE_EXTERNAL,
                state = DisplayBindingHelper.DISPLAY_STATE_OFF,
            )
        )
        assertFalse(
            DisplayBindingHelper.isEligibleExternalDisplay(
                displayId = 0,
                uniqueId = "local:0",
                type = DisplayBindingHelper.DISPLAY_TYPE_INTERNAL,
                state = DisplayBindingHelper.DISPLAY_STATE_ON,
            )
        )
    }

    @Test
    fun isLocalDeviceAddress_matchesLoopbackAndLocalInterfacesAndStripsIpv6Scope() {
        val localIps = setOf("127.0.0.1", "::1", "192.168.1.122", "fe80::1234:abcd")
        assertTrue(WirelessPairingCoordinator.isLocalDeviceAddress("127.0.0.1", localIps))
        assertTrue(WirelessPairingCoordinator.isLocalDeviceAddress("::1", localIps))
        assertTrue(WirelessPairingCoordinator.isLocalDeviceAddress("192.168.1.122", localIps))
        assertTrue(WirelessPairingCoordinator.isLocalDeviceAddress("fe80::1234:abcd%wlan0", localIps))
        assertFalse(WirelessPairingCoordinator.isLocalDeviceAddress("192.168.1.200", localIps))
        assertFalse(WirelessPairingCoordinator.isLocalDeviceAddress(null, localIps))
        assertFalse(WirelessPairingCoordinator.isLocalDeviceAddress("", localIps))
    }

    @Test
    fun resolvePairingConnectHost_routesLinkLocalIpv6ToLoopbackAndPreservesValidHosts() {
        assertEquals("192.168.1.122", WirelessPairingCoordinator.resolvePairingConnectHost("192.168.1.122"))
        assertEquals("127.0.0.1", WirelessPairingCoordinator.resolvePairingConnectHost("fe80::1234:abcd%wlan0"))
        assertEquals("127.0.0.1", WirelessPairingCoordinator.resolvePairingConnectHost("FE80::1"))
        assertEquals("127.0.0.1", WirelessPairingCoordinator.resolvePairingConnectHost(null))
        assertEquals("127.0.0.1", WirelessPairingCoordinator.resolvePairingConnectHost(""))
        assertEquals("fd00::42", WirelessPairingCoordinator.resolvePairingConnectHost("fd00::42"))
    }

    @Test
    fun isLibAdbHandshakeFailure_distinguishesSwallowedTlsErrorFromTcpAndMdnsErrors() {
        assertTrue(DeskPadAdbManager.isLibAdbHandshakeFailure(IOException("Connection failed")))
        assertFalse(DeskPadAdbManager.isLibAdbHandshakeFailure(IOException("Connection failed", ConnectException("refused"))))
        assertFalse(DeskPadAdbManager.isLibAdbHandshakeFailure(IOException("Could not find any valid host address or port")))
        assertFalse(DeskPadAdbManager.isLibAdbHandshakeFailure(InterruptedException("Timed out")))
    }

    @Test
    fun savedSettingsNormalizationAndRestore_preservesUserValuesAndDeletesUnset() {
        assertNull(DisplayBindingHelper.normalizeOriginalSettingValue(null))
        assertEquals(DisplayBindingHelper.SENTINEL_UNSET, DisplayBindingHelper.normalizeOriginalSettingValue("null\n"))
        assertEquals(DisplayBindingHelper.SENTINEL_UNSET, DisplayBindingHelper.normalizeOriginalSettingValue("  "))
        assertEquals("0", DisplayBindingHelper.normalizeOriginalSettingValue("0\n"))
        assertEquals("1.50", DisplayBindingHelper.normalizeOriginalSettingValue("1.50\r\n"))
        assertEquals("2.2", DisplayBindingHelper.normalizeOriginalSettingValue("2.2"))

        assertEquals(
            listOf("settings", "delete", "system", "pointer_scale"),
            DisplayBindingHelper.buildRestoreSettingCommand("system", "pointer_scale", DisplayBindingHelper.SENTINEL_UNSET).toList(),
        )
        assertEquals(
            listOf("settings", "put", "system", "pointer_scale", "1.50"),
            DisplayBindingHelper.buildRestoreSettingCommand("system", "pointer_scale", "1.50").toList(),
        )
        assertEquals(
            listOf("settings", "put", "secure", "include_default_display_in_topology", "0"),
            DisplayBindingHelper.buildRestoreSettingCommand("secure", "include_default_display_in_topology", "0").toList(),
        )
    }

    @Test
    fun runBoundedProcess_enforcesTimeoutAndDrainsLargeOutput() {
        val startMs = System.currentTimeMillis()
        val timedOut = DisplayBindingHelper.runBoundedProcess(
            timeoutMs = 200L,
            requireZeroExit = false,
            captureOutput = true,
            "sh", "-c", "sleep 5",
        )
        val elapsedMs = System.currentTimeMillis() - startMs
        assertNull(timedOut)
        assertTrue("Expected timeout well under 2s, took ${elapsedMs}ms", elapsedMs < 2_000L)

        // > 100 KB output would deadlock if waitFor ran before draining stdout
        val largeOut = DisplayBindingHelper.runBoundedProcess(
            timeoutMs = 3_000L,
            requireZeroExit = true,
            captureOutput = true,
            "sh", "-c", "dd if=/dev/zero bs=1024 count=128 2>/dev/null | tr '\\0' 'A'",
        )
        assertEquals(128 * 1024, largeOut?.length)
    }
}
