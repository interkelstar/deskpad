package me.kelstar.deskpad.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.util.Log
import android.view.MotionEvent
import android.view.View
import androidx.core.view.ViewCompat
import me.kelstar.deskpad.input.TouchpadGestureEngine

/**
 * Native 120Hz Android View for the touchpad surface.
 *
 * Uses raw MotionEvent directly (bypassing Compose gesture arena cancellations),
 * sets systemGestureExclusionRects so Android edge-back swipes cannot pilfer drags,
 * and filters strictly to finger touch pointers.
 */
class TouchpadView(context: Context) : View(context) {

    var onTouchFrame: ((List<TouchpadGestureEngine.TouchPoint>) -> Unit)? = null
    var onTouchCancel: (() -> Unit)? = null

    private val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
    private val activePoints = mutableListOf<PointF>()
    private val exclusionRects = listOf(Rect(), Rect())

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(115, 40, 52, 74)
    }

    private val touchFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(56, 56, 189, 248)
    }

    private val touchStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = Color.argb(195, 56, 189, 248)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (width > 0 && height > 0) {
            // Android enforces a strict 200dp vertical cap per edge for system gesture exclusion;
            // explicitly target centered 200dp bands along both vertical edges so edge-back swipes
            // cannot pilfer touchpad drags.
            val maxBandPx = (200f * density).toInt().coerceAtMost(height)
            val edgeWidthPx = (48f * density).toInt().coerceAtMost(width / 2)
            val topY = ((height - maxBandPx) / 2).coerceAtLeast(0)
            val bottomY = topY + maxBandPx
            exclusionRects[0].set(0, topY, edgeWidthPx, bottomY)
            exclusionRects[1].set(width - edgeWidthPx, topY, width, bottomY)
            ViewCompat.setSystemGestureExclusionRects(this, exclusionRects)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
            Log.d(TAG, "DOWN ptrs=${event.pointerCount} tool=${event.getToolType(0)} x=${event.x.toInt()} y=${event.y.toInt()}")
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            Log.d(TAG, "${MotionEvent.actionToString(action)} ptrs=${event.pointerCount}")
        }

        if (action == MotionEvent.ACTION_CANCEL) {
            activePoints.clear()
            onTouchCancel?.invoke()
            invalidate()
            return true
        }

        val leavingIndex = if (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP) {
            event.actionIndex
        } else {
            -1
        }

        activePoints.clear()
        val points = mutableListOf<TouchpadGestureEngine.TouchPoint>()

        for (i in 0 until event.pointerCount) {
            if (i == leavingIndex) continue
            val tool = event.getToolType(i)
            if (tool == MotionEvent.TOOL_TYPE_MOUSE) continue
            val x = event.getX(i)
            val y = event.getY(i)
            activePoints.add(PointF(x, y))
            points.add(
                TouchpadGestureEngine.TouchPoint(
                    id = event.getPointerId(i).toLong(),
                    x = x,
                    y = y,
                )
            )
        }

        onTouchFrame?.invoke(points)
        invalidate()
        return true
    }

    override fun onDetachedFromWindow() {
        if (activePoints.isNotEmpty()) {
            activePoints.clear()
            onTouchCancel?.invoke()
        }
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val step = 34f * density
        val dotRadius = 1.6f * density
        var x = step
        while (x < width) {
            var y = step
            while (y < height) {
                canvas.drawCircle(x, y, dotRadius, dotPaint)
                y += step
            }
            x += step
        }

        val ringRadius = 34f * density
        for (p in activePoints) {
            canvas.drawCircle(p.x, p.y, ringRadius, touchFillPaint)
            canvas.drawCircle(p.x, p.y, ringRadius, touchStrokePaint)
        }
    }

    companion object {
        private const val TAG = "DeskPadTouch"
    }
}
