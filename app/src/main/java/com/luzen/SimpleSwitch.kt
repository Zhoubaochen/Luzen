package com.luzen

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

/**
 * 44×26 的小开关，纯自绘，和设计稿一致（轨道 #243330 / 开启是半透明强调色，滑块 20dp 圆点）。
 */
class SimpleSwitch @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : View(ctx, attrs) {

    private val accent = Color.parseColor("#FF5FE3C8")
    private val trackOff = Color.parseColor("#FF243330")
    private val knobOff = Color.parseColor("#FF7A8A87")

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackRect = RectF()
    private var knobX = 0f
    private var animating = false
    private var onCheckedChangeListener: ((Boolean) -> Unit)? = null

    var isChecked: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            animate = true
            animateKnob()
            invalidate()
        }

    private var animate = false

    init {
        isClickable = true
    }

    fun setOnCheckedChangeListener(l: ((Boolean) -> Unit)?) {
        onCheckedChangeListener = l
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = dp(44)
        val h = dp(26)
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun knobCenter(): Float {
        val r = dp(10).toFloat()
        return if (isChecked) width - dp(3) - r else dp(3) + r
    }

    private fun animateKnob() {
        val target = knobCenter()
        val from = if (knobX <= 0f) (if (isChecked) dp(3) + dp(10) else width - dp(3) - dp(10)).toFloat() else knobX
        if (abs(target - from) < 1f) { knobX = target; return }
        val start = from
        val delta = target - from
        val dur = 140f
        val t0 = System.currentTimeMillis()
        animating = true
        postOnAnimation(object : Runnable {
            override fun run() {
                val p = ((System.currentTimeMillis() - t0) / dur).coerceAtMost(1f)
                val e = 1 - (1 - p) * (1 - p)
                knobX = start + delta * e
                invalidate()
                if (p < 1f) postOnAnimation(this) else animating = false
            }
        })
    }

    override fun onDraw(canvas: Canvas) {
        val h = dp(26).toFloat()
        val r = h / 2
        trackRect.set(0f, (height - h) / 2f, width.toFloat(), (height + h) / 2f)
        paint.style = Paint.Style.FILL
        if (isChecked) {
            paint.color = Color.argb(56, 95, 227, 200)
        } else {
            paint.color = trackOff
        }
        canvas.drawRoundRect(trackRect, r, r, paint)
        if (isChecked) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1).toFloat()
            paint.color = Color.argb(90, 95, 227, 200)
            canvas.drawRoundRect(trackRect, r, r, paint)
            paint.style = Paint.Style.FILL
        }
        val cy = height / 2f
        val kx = if (animating) knobX else knobCenter()
        paint.color = if (isChecked) accent else knobOff
        canvas.drawCircle(kx, cy, dp(10).toFloat(), paint)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.4f
    }

    override fun performClick(): Boolean {
        if (!isEnabled) return false
        isChecked = !isChecked
        onCheckedChangeListener?.invoke(isChecked)
        return super.performClick()
    }
}
