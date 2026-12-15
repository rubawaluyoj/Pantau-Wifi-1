package com.contoh.pantauwifi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

class SignalGraph(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val values = ArrayDeque<Int?>()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(57, 214, 194)
        strokeWidth = 4.5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(38, 58, 83)
        strokeWidth = 1.2f
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val point = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(57, 214, 194)
        style = Paint.Style.FILL
    }

    /** null berarti tidak terhubung (garis terputus). */
    fun add(rssi: Int?) {
        values.addLast(rssi)
        if (values.size > 60) values.removeFirst()
        invalidate()
    }

    private fun y(v: Int, top: Float, plotHeight: Float): Float =
        top + plotHeight * (1f - (v.coerceIn(-100, -30) + 100) / 70f)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val left = 5f
        val right = width - 5f
        val top = 9f
        val bottom = height - 9f
        val plotWidth = right - left
        val plotHeight = bottom - top

        for (i in 0..4) {
            val gy = top + plotHeight * i / 4f
            canvas.drawLine(left, gy, right, gy, grid)
        }

        if (values.size < 2) return

        val xStep = plotWidth / 59f
        val linePath = Path()
        val fillPath = Path()
        var drawing = false
        var hasPoint = false
        var lastX = 0f
        var lastY = 0f

        fun closeFillSegment() {
            if (drawing) {
                fillPath.lineTo(lastX, bottom)
                fillPath.close()
            }
        }

        values.forEachIndexed { index, value ->
            if (value == null) {
                closeFillSegment()
                drawing = false
            } else {
                val x = left + index * xStep
                val py = y(value, top, plotHeight)
                if (!drawing) {
                    linePath.moveTo(x, py)
                    fillPath.moveTo(x, bottom)
                    fillPath.lineTo(x, py)
                    drawing = true
                } else {
                    linePath.lineTo(x, py)
                    fillPath.lineTo(x, py)
                }
                hasPoint = true
                lastX = x
                lastY = py
            }
        }
        closeFillSegment()
        if (!hasPoint) return

        fill.shader = LinearGradient(
            0f, top, 0f, bottom,
            Color.argb(62, 57, 214, 194),
            Color.argb(0, 57, 214, 194),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(fillPath, fill)
        fill.shader = null
        canvas.drawPath(linePath, line)
        canvas.drawCircle(lastX, lastY, 5.5f, point)
    }
}
