package me.kelstar.deskpad.input

import me.kelstar.deskpad.pointer.MouseButton
import me.kelstar.deskpad.pointer.PointerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchpadGestureEngineTest {

    private class RecordingCallbacks : TouchpadGestureEngine.Callbacks {
        val clicks = mutableListOf<MouseButton>()
        val buttonEvents = mutableListOf<Pair<MouseButton, Boolean>>()
        val moves = mutableListOf<Pair<Float, Float>>()
        val scrolls = mutableListOf<Pair<Float, Float>>()
        var isDragging = false
        var hapticCount = 0

        override fun onMove(dx: Float, dy: Float) {
            moves += dx to dy
        }

        override fun onClick(button: MouseButton) {
            clicks += button
        }

        override fun onButtonChanged(button: MouseButton, pressed: Boolean) {
            buttonEvents += button to pressed
        }

        override fun onScroll(vertical: Float, horizontal: Float) {
            scrolls += vertical to horizontal
        }

        override fun onDragStateChanged(isDragging: Boolean) {
            this.isDragging = isDragging
        }

        override fun onHapticTick() {
            hapticCount++
        }
    }

    @Test
    fun singleTap_triggersLeftClick() {
        var now = 1000L
        val cb = RecordingCallbacks()
        val engine = TouchpadGestureEngine(cb) { now }
        val settings = PointerSettings()

        engine.onTouchFrame(listOf(TouchpadGestureEngine.TouchPoint(1, 100f, 100f)), settings)
        now += 70L
        engine.onTouchFrame(emptyList(), settings)

        assertEquals(listOf(MouseButton.LEFT), cb.clicks)
    }

    @Test
    fun doubleTapAndHold_startsAndReleasesSmoothDrag() {
        var now = 1000L
        val cb = RecordingCallbacks()
        val engine = TouchpadGestureEngine(cb) { now }
        val settings = PointerSettings(doubleTapToDrag = true)

        // First tap
        engine.onTouchFrame(listOf(TouchpadGestureEngine.TouchPoint(1, 100f, 100f)), settings)
        now += 60L
        engine.onTouchFrame(emptyList(), settings)

        // Second tap within double-tap window -> drag starts immediately
        now += 120L
        engine.onTouchFrame(listOf(TouchpadGestureEngine.TouchPoint(2, 105f, 102f)), settings)
        assertTrue(cb.isDragging)
        assertEquals(listOf(MouseButton.LEFT to true), cb.buttonEvents)

        // Dragging finger moves cursor while LEFT stays held
        now += 16L
        engine.onTouchFrame(listOf(TouchpadGestureEngine.TouchPoint(2, 165f, 122f)), settings)
        assertTrue(cb.moves.isNotEmpty())
        assertTrue(cb.moves.last().first > 0f)

        // Finger lift releases LEFT button
        now += 16L
        engine.onTouchFrame(emptyList(), settings)
        assertFalse(cb.isDragging)
        assertEquals(listOf(MouseButton.LEFT to true, MouseButton.LEFT to false), cb.buttonEvents)
    }

    @Test
    fun twoFingerTap_triggersRightClick() {
        var now = 1000L
        val cb = RecordingCallbacks()
        val engine = TouchpadGestureEngine(cb) { now }
        val settings = PointerSettings()

        engine.onTouchFrame(
            listOf(
                TouchpadGestureEngine.TouchPoint(1, 100f, 100f),
                TouchpadGestureEngine.TouchPoint(2, 200f, 100f),
            ),
            settings,
        )
        now += 80L
        engine.onTouchFrame(emptyList(), settings)

        assertEquals(listOf(MouseButton.RIGHT), cb.clicks)
    }

    @Test
    fun twoFingerTapWithStaggeredTouchAndLift_triggersRightClick() {
        var now = 1000L
        val cb = RecordingCallbacks()
        val engine = TouchpadGestureEngine(cb) { now }
        val settings = PointerSettings()

        // Realistic Android MotionEvent sequence: finger 1 lands 15ms before finger 2
        engine.onTouchFrame(listOf(TouchpadGestureEngine.TouchPoint(1, 300f, 500f)), settings)
        now += 15L
        engine.onTouchFrame(
            listOf(
                TouchpadGestureEngine.TouchPoint(1, 302f, 501f),
                TouchpadGestureEngine.TouchPoint(2, 520f, 510f),
            ),
            settings,
        )
        // Finger 2 lifts 20ms before finger 1 (ACTION_POINTER_UP leaves finger 1 at x=303, ~110px from centroid)
        now += 55L
        engine.onTouchFrame(listOf(TouchpadGestureEngine.TouchPoint(1, 303f, 502f)), settings)
        // Finger 1 lifts 20ms later (ACTION_UP)
        now += 20L
        engine.onTouchFrame(emptyList(), settings)

        assertEquals(listOf(MouseButton.RIGHT), cb.clicks)
        assertTrue(cb.moves.isEmpty())
    }

    @Test
    fun twoFingerDrag_emitsScroll() {
        var now = 1000L
        val cb = RecordingCallbacks()
        val engine = TouchpadGestureEngine(cb) { now }
        val settings = PointerSettings(naturalScroll = true)

        engine.onTouchFrame(
            listOf(
                TouchpadGestureEngine.TouchPoint(1, 100f, 100f),
                TouchpadGestureEngine.TouchPoint(2, 200f, 100f),
            ),
            settings,
        )
        now += 20L
        engine.onTouchFrame(
            listOf(
                TouchpadGestureEngine.TouchPoint(1, 100f, 180f),
                TouchpadGestureEngine.TouchPoint(2, 200f, 180f),
            ),
            settings,
        )

        assertTrue(cb.scrolls.isNotEmpty())
        assertTrue(cb.scrolls.last().first > 0f)
    }

    @Test
    fun accidentalPalmContactDuringMove_doesNotInterruptCursorMovement() {
        var now = 1000L
        val cb = RecordingCallbacks()
        val engine = TouchpadGestureEngine(cb) { now }
        val settings = PointerSettings()

        // Start 1-finger move
        engine.onTouchFrame(listOf(TouchpadGestureEngine.TouchPoint(1, 200f, 300f)), settings)
        now += 16L
        engine.onTouchFrame(listOf(TouchpadGestureEngine.TouchPoint(1, 230f, 300f)), settings)
        val movesBeforePalm = cb.moves.size
        assertTrue(movesBeforePalm > 0)

        // Accidental palm touches screen edge while finger 1 keeps moving right
        now += 16L
        engine.onTouchFrame(
            listOf(
                TouchpadGestureEngine.TouchPoint(1, 260f, 300f),
                TouchpadGestureEngine.TouchPoint(99, 10f, 800f),
            ),
            settings,
        )
        assertTrue(cb.moves.size > movesBeforePalm)
        assertTrue(cb.moves.last().first > 0f)

        // Palm lifts, finger 1 keeps moving
        val movesAfterPalm = cb.moves.size
        now += 16L
        engine.onTouchFrame(listOf(TouchpadGestureEngine.TouchPoint(1, 290f, 300f)), settings)
        assertTrue(cb.moves.size > movesAfterPalm)
        assertTrue(cb.moves.last().first > 0f)
    }

    @Test
    fun doubleTapToDrag_stillWorksWhenSingleTapToClickIsDisabled() {
        var now = 1000L
        val cb = RecordingCallbacks()
        val engine = TouchpadGestureEngine(cb) { now }
        val settings = PointerSettings(tapToClick = false, doubleTapToDrag = true)

        // First tap does NOT emit a click, but still records double-tap anchor
        engine.onTouchFrame(listOf(TouchpadGestureEngine.TouchPoint(1, 100f, 100f)), settings)
        now += 60L
        engine.onTouchFrame(emptyList(), settings)
        assertTrue(cb.clicks.isEmpty())

        // Second tap within window starts drag
        now += 110L
        engine.onTouchFrame(listOf(TouchpadGestureEngine.TouchPoint(2, 104f, 102f)), settings)
        assertTrue(cb.isDragging)
        assertEquals(listOf(MouseButton.LEFT to true), cb.buttonEvents)
    }

    @Test
    fun threeFingerStaggeredTap_triggersMiddleClickWithoutScroll() {
        var now = 1000L
        val cb = RecordingCallbacks()
        val engine = TouchpadGestureEngine(cb) { now }
        val settings = PointerSettings()

        // Realistic staggered 1 -> 2 -> 3 landing (~180px apart per finger)
        engine.onTouchFrame(listOf(TouchpadGestureEngine.TouchPoint(1, 200f, 500f)), settings)
        now += 12L
        engine.onTouchFrame(
            listOf(
                TouchpadGestureEngine.TouchPoint(1, 201f, 500f),
                TouchpadGestureEngine.TouchPoint(2, 380f, 505f),
            ),
            settings,
        )
        now += 12L
        engine.onTouchFrame(
            listOf(
                TouchpadGestureEngine.TouchPoint(1, 202f, 501f),
                TouchpadGestureEngine.TouchPoint(2, 381f, 505f),
                TouchpadGestureEngine.TouchPoint(3, 560f, 508f),
            ),
            settings,
        )
        // Staggered 3 -> 2 -> 1 -> 0 lift
        now += 40L
        engine.onTouchFrame(
            listOf(
                TouchpadGestureEngine.TouchPoint(1, 202f, 501f),
                TouchpadGestureEngine.TouchPoint(2, 381f, 505f),
            ),
            settings,
        )
        now += 15L
        engine.onTouchFrame(listOf(TouchpadGestureEngine.TouchPoint(1, 203f, 502f)), settings)
        now += 15L
        engine.onTouchFrame(emptyList(), settings)

        assertEquals(listOf(MouseButton.MIDDLE), cb.clicks)
        assertTrue(cb.scrolls.isEmpty())
        assertTrue(cb.moves.isEmpty())
    }

    @Test
    fun resetDuringTap_doesNotEmitPhantomClick() {
        var now = 1000L
        val cb = RecordingCallbacks()
        val engine = TouchpadGestureEngine(cb) { now }
        val settings = PointerSettings()

        engine.onTouchFrame(listOf(TouchpadGestureEngine.TouchPoint(1, 100f, 100f)), settings)
        now += 50L
        engine.reset() // Simulates MotionEvent.ACTION_CANCEL / detach

        assertTrue(cb.clicks.isEmpty())
        assertTrue(cb.buttonEvents.isEmpty())
    }
}
