package com.clearpdf.app.ui.viewer

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import androidx.core.view.GestureDetectorCompat
import androidx.recyclerview.widget.RecyclerView
import com.clearpdf.app.domain.ZoomMath
import com.clearpdf.app.domain.ZoomState
import kotlin.math.abs
import kotlin.math.roundToInt

class ZoomablePdfRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : RecyclerView(context, attrs, defStyleAttr) {

    var onSingleTapListener: (() -> Unit)? = null
    var onZoomSettledListener: ((Float) -> Unit)? = null

    private var zoomState = ZoomState()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFlingVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity
    private val maxFlingVelocity = ViewConfiguration.get(context).scaledMaximumFlingVelocity

    private val scroller = OverScroller(context)
    private var velocityTracker: VelocityTracker? = null
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var lastScrollerX = 0
    private var lastScrollerY = 0
    private var isZoomDragging = false
    private var zoomAnimator: ValueAnimator? = null

    private val zoomSettleRunnable = Runnable {
        onZoomSettledListener?.invoke(zoomState.scale)
    }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                cancelAnimations()
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                if (factor.isNaN() || factor.isInfinite() || factor <= 0f) return false
                zoomState = ZoomMath.applyPinch(
                    current = zoomState,
                    scaleDelta = factor,
                    focusX = detector.focusX,
                    focusY = detector.focusY,
                    viewportW = width.toFloat(),
                    viewportH = height.toFloat()
                )
                invalidate()
                scheduleZoomSettle()
                return true
            }
        }
    )

    private val gestureDetector = GestureDetectorCompat(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onSingleTapListener?.invoke()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val target = ZoomMath.nextDoubleTapTarget(
                    currentScale = zoomState.scale,
                    focusX = e.x,
                    focusY = e.y,
                    viewportW = width.toFloat(),
                    viewportH = height.toFloat()
                )
                animateZoomTo(target)
                return true
            }
        }
    )

    val currentZoomScale: Float
        get() = zoomState.scale

    fun resetZoom() {
        cancelAnimations()
        removeCallbacks(zoomSettleRunnable)
        zoomState = ZoomState()
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (zoomState.scale <= 1.001f && zoomState.panX == 0f && zoomState.panY == 0f) {
            super.dispatchDraw(canvas)
            return
        }
        val saveCount = canvas.save()
        val cx = width / 2f
        val cy = height / 2f
        canvas.translate(cx + zoomState.panX, cy + zoomState.panY)
        canvas.scale(zoomState.scale, zoomState.scale)
        canvas.translate(-cx, -cy)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(saveCount)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (zoomState.scale > 1.01f || e.pointerCount >= 2) {
            return true
        }
        return super.onInterceptTouchEvent(e)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        gestureDetector.onTouchEvent(e)
        scaleDetector.onTouchEvent(e)

        val isZoomed = zoomState.scale > 1.01f
        if (!isZoomed && !scaleDetector.isInProgress && e.pointerCount < 2) {
            recycleVelocityTracker()
            isZoomDragging = false
            return super.onTouchEvent(e)
        }

        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain()
        }
        velocityTracker?.addMovement(e)

        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelAnimations()
                activePointerId = e.getPointerId(0)
                lastTouchX = e.x
                lastTouchY = e.y
                isZoomDragging = false
                parent?.requestDisallowInterceptTouchEvent(true)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val index = e.actionIndex
                activePointerId = e.getPointerId(index)
                lastTouchX = e.getX(index)
                lastTouchY = e.getY(index)
                isZoomDragging = false
            }

            MotionEvent.ACTION_MOVE -> {
                if (scaleDetector.isInProgress) {
                    val idx = e.findPointerIndex(activePointerId)
                    if (idx >= 0) {
                        lastTouchX = e.getX(idx)
                        lastTouchY = e.getY(idx)
                    }
                    return true
                }

                val idx = e.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val x = e.getX(idx)
                val y = e.getY(idx)
                val dx = x - lastTouchX
                val dy = y - lastTouchY

                if (!isZoomDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    isZoomDragging = true
                }

                if (isZoomDragging) {
                    applyDragDelta(dx, dy)
                    lastTouchX = x
                    lastTouchY = y
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val pointerIndex = e.actionIndex
                val pointerId = e.getPointerId(pointerIndex)
                if (pointerId == activePointerId) {
                    val newIndex = if (pointerIndex == 0) 1 else 0
                    activePointerId = e.getPointerId(newIndex)
                    lastTouchX = e.getX(newIndex)
                    lastTouchY = e.getY(newIndex)
                }
            }

            MotionEvent.ACTION_UP -> {
                if (isZoomed && isZoomDragging && !scaleDetector.isInProgress) {
                    velocityTracker?.let { vt ->
                        vt.computeCurrentVelocity(1000, maxFlingVelocity.toFloat())
                        val vx = vt.getXVelocity(activePointerId)
                        val vy = vt.getYVelocity(activePointerId)
                        if (abs(vx) > minFlingVelocity || abs(vy) > minFlingVelocity) {
                            startZoomFling(vx.roundToInt(), vy.roundToInt())
                        }
                    }
                }
                activePointerId = MotionEvent.INVALID_POINTER_ID
                isZoomDragging = false
                recycleVelocityTracker()
                scheduleZoomSettle()
            }

            MotionEvent.ACTION_CANCEL -> {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                isZoomDragging = false
                recycleVelocityTracker()
            }
        }
        return true
    }

    private fun applyDragDelta(dx: Float, dy: Float) {
        val scale = zoomState.scale
        if (scale <= 1.001f) return

        val maxPanX = (width * (scale - 1f)) / 2f
        val maxPanY = (height * (scale - 1f)) / 2f

        val newPanX = (zoomState.panX + dx).coerceIn(-maxPanX, maxPanX)

        // Vertical drag combines panY within the zoomed viewport and continuous RecyclerView scrolling.
        var newPanY = zoomState.panY + dy
        var overflowY = 0f
        if (newPanY > maxPanY) {
            overflowY = newPanY - maxPanY
            newPanY = maxPanY
        } else if (newPanY < -maxPanY) {
            overflowY = newPanY + maxPanY
            newPanY = -maxPanY
        }

        zoomState = zoomState.copy(panX = newPanX, panY = newPanY)

        if (overflowY != 0f) {
            val scrollDelta = (-overflowY / scale).roundToInt()
            if (scrollDelta != 0) {
                scrollBy(0, scrollDelta)
            }
        }

        invalidate()
    }

    private fun startZoomFling(vx: Int, vy: Int) {
        lastScrollerX = 0
        lastScrollerY = 0
        scroller.fling(
            0,
            0,
            vx,
            vy,
            -10000,
            10000,
            -50000,
            50000
        )
        postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        super.computeScroll()
        if (scroller.computeScrollOffset()) {
            val dx = (scroller.currX - lastScrollerX).toFloat()
            val dy = (scroller.currY - lastScrollerY).toFloat()
            lastScrollerX = scroller.currX
            lastScrollerY = scroller.currY
            if (zoomState.scale > 1.01f) {
                applyDragDelta(dx, dy)
                postInvalidateOnAnimation()
            } else {
                scroller.abortAnimation()
            }
        }
    }

    private fun animateZoomTo(target: ZoomState) {
        cancelAnimations()
        val start = zoomState
        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 210L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                zoomState = ZoomState(
                    scale = start.scale + (target.scale - start.scale) * t,
                    panX = start.panX + (target.panX - start.panX) * t,
                    panY = start.panY + (target.panY - start.panY) * t
                )
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    scheduleZoomSettle(delayMs = 0L)
                }
            })
            start()
        }
    }

    private fun scheduleZoomSettle(delayMs: Long = 120L) {
        removeCallbacks(zoomSettleRunnable)
        if (delayMs <= 0L) {
            onZoomSettledListener?.invoke(zoomState.scale)
        } else {
            postDelayed(zoomSettleRunnable, delayMs)
        }
    }

    private fun cancelAnimations() {
        zoomAnimator?.cancel()
        zoomAnimator = null
        if (!scroller.isFinished) {
            scroller.abortAnimation()
        }
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onDetachedFromWindow() {
        cancelAnimations()
        removeCallbacks(zoomSettleRunnable)
        recycleVelocityTracker()
        super.onDetachedFromWindow()
    }
}
