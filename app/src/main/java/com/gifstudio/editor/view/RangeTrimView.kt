package com.gifstudio.editor.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View

/**
 * 视频片段截取控件：底部胶片条 + 可左右拖动的两个手柄，也能整体拖动选中区域。
 * 只负责交互与绘制，时间换算由调用方处理。
 */
class RangeTrimView(context: Context) : View(context) {

    /** 胶片条格子数（按时间轴等分） */
    var slotCount: Int = 8
        set(value) {
            field = value.coerceAtLeast(1)
            invalidate()
        }

    private val slots = HashMap<Int, Bitmap>()

    /** 逐格回填缩略图，取到一张显示一张 */
    fun setThumb(index: Int, bitmap: Bitmap) {
        if (index !in 0 until slotCount) return
        slots[index] = bitmap
        invalidate()
    }

    fun clearThumbs() {
        slots.clear()
        invalidate()
    }

    /** 视频总时长（毫秒） */
    var totalMs: Long = 1L
        set(value) {
            field = value.coerceAtLeast(1L)
            invalidate()
        }

    /** 允许的最短片段 */
    var minSpanMs: Long = 300L

    /** 拖动过程中持续回调，参数为 (startMs, endMs) */
    var onRangeChanged: ((Long, Long) -> Unit)? = null

    /**
     * 拖动时回报当前手指停在哪个手柄、对应哪个时间点，用于上方实时预览画面。
     * which：0 = 左端点，1 = 右端点，2 = 整体平移（此时给的是片段起点）。
     */
    var onScrub: ((which: Int, timeMs: Long) -> Unit)? = null

    /** 当前正在拖动的手柄（NONE / LEFT / RIGHT / MIDDLE），未拖动时为 NONE */
    var draggingHandle: Int = NONE
        private set

    private var startF = 0f
    private var endF = 1f

    private val handleW = dp(13f)
    private val cornerR = dp(10f)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1B1E24.toInt() }
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3000000.toInt() }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        color = 0xFFFF6B3D.toInt()
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF6B3D.toInt() }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = dp(1.6f)
        strokeCap = Paint.Cap.ROUND
    }
    private val clipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val playheadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = dp(1.5f)
    }
    private val rect = RectF()
    private val src = Rect()
    private val dst = RectF()

    private var dragMode = NONE

    fun startMs(): Long = (startF * totalMs).toLong()
    fun endMs(): Long = (endF * totalMs).toLong()

    fun setRange(startMs: Long, endMs: Long) {
        val total = totalMs.toFloat()
        startF = (startMs / total).coerceIn(0f, 1f)
        endF = (endMs / total).coerceIn(startF, 1f)
        if ((endF - startF) * totalMs < minSpanMs) {
            endF = ((startF * totalMs + minSpanMs) / totalMs).coerceIn(0f, 1f)
            startF = ((endF * totalMs - minSpanMs) / totalMs).coerceIn(0f, 1f)
        }
        invalidate()
    }

    /** 选中整段 */
    fun selectAll() {
        startF = 0f
        endF = 1f
        invalidate()
        onRangeChanged?.invoke(startMs(), endMs())
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val desired = dp(76f).toInt()
        setMeasuredDimension(w, resolveSize(desired, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, cornerR, cornerR, bgPaint)

        // 胶片条
        val sliceW = w / slotCount
        canvas.save()
        canvas.clipRect(0f, 0f, w, h)
        for (i in 0 until slotCount) {
            val left = i * sliceW
            val bmp = slots[i]
            if (bmp == null) {
                clipPaint.color = if (i % 2 == 0) 0xFF262A32.toInt() else 0xFF2C313A.toInt()
                canvas.drawRect(left, 0f, left + sliceW + 1f, h, clipPaint)
                continue
            }
            val aspectDst = sliceW / h
            val srcW = bmp.width.toFloat()
            val srcH = bmp.height.toFloat()
            val srcAspect = srcW / srcH
            if (srcAspect > aspectDst) {
                val cutW = srcH * aspectDst
                src.set(((srcW - cutW) / 2).toInt(), 0, ((srcW + cutW) / 2).toInt(), bmp.height)
            } else {
                val cutH = srcW / aspectDst
                src.set(0, ((srcH - cutH) / 2).toInt(), bmp.width, ((srcH + cutH) / 2).toInt())
            }
            dst.set(left, 0f, left + sliceW + 1f, h)
            canvas.drawBitmap(bmp, src, dst, clipPaint)
        }
        canvas.restore()

        val left = startF * w
        val right = endF * w

        // 选中区域外压暗
        if (left > 0f) canvas.drawRect(0f, 0f, left, h, dimPaint)
        if (right < w) canvas.drawRect(right, 0f, w, h, dimPaint)

        // 选框
        rect.set(left + handleW / 2, 0f, right - handleW / 2, h)
        if (rect.width() > 0f) canvas.drawRoundRect(rect, cornerR, cornerR, borderPaint)

        // 两个手柄
        drawHandle(canvas, left, h)
        drawHandle(canvas, right, h)

        // 正在拖动的手柄补一条贯穿游标，方便看清当前落在哪一帧
        if (draggingHandle == LEFT || draggingHandle == RIGHT) {
            val px = if (draggingHandle == LEFT) left else right
            canvas.drawLine(px, 0f, px, h, playheadPaint)
        }
    }

    private fun drawHandle(canvas: Canvas, x: Float, h: Float) {
        val halfW = handleW / 2
        rect.set(x - halfW, 0f, x + halfW, h)
        canvas.drawRoundRect(rect, cornerR, cornerR, handlePaint)
        val cx = x
        val cy = h / 2
        val gap = dp(3.5f)
        canvas.drawLine(cx - gap, cy - dp(7f), cx - gap, cy + dp(7f), gripPaint)
        canvas.drawLine(cx + gap, cy - dp(7f), cx + gap, cy + dp(7f), gripPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat()
        if (w <= 0f) return false
        val x = event.x
        val left = startF * w
        val right = endF * w
        val slop = handleW * 1.4f

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragMode = when {
                    kotlin.math.abs(x - left) <= slop -> LEFT
                    kotlin.math.abs(x - right) <= slop -> RIGHT
                    x > left && x < right -> MIDDLE
                    x < left -> LEFT
                    else -> RIGHT
                }
                draggingHandle = dragMode
                parent?.requestDisallowInterceptTouchEvent(true)
                moveTo(x, w)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                moveTo(x, w)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                dragMode = NONE
                draggingHandle = NONE
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun moveTo(x: Float, w: Float) {
        val minF = minSpanMs.toFloat() / totalMs
        val f = (x / w).coerceIn(0f, 1f)
        when (dragMode) {
            LEFT -> {
                startF = f.coerceAtMost(endF - minF)
                startF = startF.coerceIn(0f, 1f)
            }
            RIGHT -> {
                endF = f.coerceAtLeast(startF + minF)
                endF = endF.coerceIn(0f, 1f)
            }
            MIDDLE -> {
                val span = endF - startF
                var s = (f - span / 2).coerceIn(0f, 1f - span)
                startF = s
                endF = s + span
                s = startF
            }
        }
        invalidate()
        onRangeChanged?.invoke(startMs(), endMs())
        // 拖动中把「手指所在时间点」回报给上层，用于实时预览画面
        when (dragMode) {
            LEFT -> onScrub?.invoke(0, startMs())
            RIGHT -> onScrub?.invoke(1, endMs())
            MIDDLE -> onScrub?.invoke(2, startMs())
        }
    }

    private companion object {
        const val NONE = 0
        const val LEFT = 1
        const val RIGHT = 2
        const val MIDDLE = 3
    }
}