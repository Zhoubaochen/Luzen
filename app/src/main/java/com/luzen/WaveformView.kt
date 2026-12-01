package com.luzen

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/**
 * 声浪。
 * 说话的每一帧能量都会压进队列，画成左右对称的圆角竖条，
 * 带一点渐变，静音时是一条呼吸的细线。
 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val bars = ArrayList<Float>()
    private val maxBars = 64

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            0f, 0f, 0f, 240f,
            intArrayOf(Color.parseColor("#7CE7D4"), Color.parseColor("#B49BFF")),
            null, Shader.TileMode.CLAMP
        )
    }
    private val idlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#33FFFFFF")
    }
    private val path = Path()
    private var phase = 0f

    fun pushLevel(level: Float) {
        bars.add(level.coerceIn(0f, 1f))
        while (bars.size > maxBars) bars.removeAt(0)
        val target = (level * 1.1f).coerceIn(0.03f, 1f)
        if (level > maxCurrent) maxCurrent = level
        invalidate()
    }

    private var maxCurrent = 0f

    fun clear() {
        bars.clear()
        maxCurrent = 0f
        phase = 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val centerY = h / 2f
        val gap = 4f
        val barWidth = ((w - gap * (maxBars - 1)) / maxBars).coerceAtLeast(1f)
        val count = bars.size
        val startX = (w - (barWidth + gap) * count) / 2f

        if (count == 0) {
            // 静音：一条呼吸的细线
            val alpha = (140 + 60 * kotlin.math.sin(phase.toDouble()).toFloat()).toInt()
            idlePaint.color = Color.argb(alpha, 255, 255, 255)
            canvas.drawRoundRect(startX, centerY - 1.5f, startX + w * 0.28f, centerY + 1.5f, 2f, 2f, idlePaint)
            phase += 0.35f
            postInvalidateDelayed(60L)
            return
        }

        bars.forEachIndexed { i, level ->
            val amplitude = (level * h * 0.46f).coerceAtLeast(3f)
            val x = startX + i * (barWidth + gap)
            path.reset()
            path.addRoundRect(x, centerY - amplitude, x + barWidth, centerY + amplitude, barWidth / 2f, barWidth / 2f, Path.Direction.CW)
            canvas.drawPath(path, barPaint)
        }
        phase += 0.35f
        postInvalidateDelayed(60L)
    }
}
