package me.kelstar.deskpad.uhid

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
