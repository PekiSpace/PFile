package com.pekispace.pekifile

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.abs
import kotlin.math.min

/** Obrázek se zoomem (prsty, dvojklep), posunem a švihnutím na další/předchozí. */
class ZoomImageView @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : AppCompatImageView(ctx, attrs) {

    var onSwipe: ((Int) -> Unit)? = null
    var onTap: (() -> Unit)? = null

    private val m = Matrix()
    private var zoom = 1f

    init {
        scaleType = ScaleType.MATRIX
    }

    fun reset() {
        val d = drawable ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        if (vw <= 0f || vh <= 0f || dw <= 0f || dh <= 0f) return
        val base = min(vw / dw, vh / dh)
        zoom = 1f
        m.reset()
        m.postScale(base, base)
        m.postTranslate((vw - dw * base) / 2f, (vh - dh * base) / 2f)
        imageMatrix = m
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        reset()
    }

    private fun zoomBy(f: Float, fx: Float, fy: Float) {
        val nz = (zoom * f).coerceIn(1f, 8f)
        val real = nz / zoom
        zoom = nz
        m.postScale(real, real, fx, fy)
        fix()
        imageMatrix = m
    }

    /** Drží obrázek v zobrazení, menší rozměr vystředí. */
    private fun fix() {
        val d = drawable ?: return
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        m.mapRect(r)
        val w = width.toFloat()
        val h = height.toFloat()
        val dx = when {
            r.width() <= w -> (w - r.width()) / 2f - r.left
            r.left > 0f -> -r.left
            r.right < w -> w - r.right
            else -> 0f
        }
        val dy = when {
            r.height() <= h -> (h - r.height()) / 2f - r.top
            r.top > 0f -> -r.top
            r.bottom < h -> h - r.bottom
            else -> 0f
        }
        m.postTranslate(dx, dy)
    }

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomBy(detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    })

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onTap?.invoke()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (zoom > 1.05f) reset() else zoomBy(2.5f, e.x, e.y)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (zoom > 1.01f) {
                m.postTranslate(-distanceX, -distanceY)
                fix()
                imageMatrix = m
            }
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (zoom > 1.01f || e1 == null) return false
            val dx = e2.x - e1.x
            if (abs(velocityX) > abs(velocityY) && abs(dx) > width / 6f) {
                onSwipe?.invoke(if (dx < 0) 1 else -1)
                return true
            }
            return false
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (!scaleDetector.isInProgress) gestures.onTouchEvent(event)
        return true
    }
}
