package com.muaskar.focus.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.muaskar.focus.R
import com.muaskar.focus.model.DayPulse
import kotlin.math.roundToInt

/**
 * 7-day vertical pulse equalizer bar chart matching desktop V6 Cockpit.
 */
class PulseBarsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var data: List<DayPulse> = emptyList()
    private var accentColor: Int = Color.parseColor("#8B5CF6")
    private var accent2Color: Int = Color.parseColor("#3B82F6")

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    fun setData(days: List<DayPulse>, theme: MoodTheme) {
        data = days
        accentColor = theme.accent
        accent2Color = theme.accent2
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val d = resources.displayMetrics.density
        val defaultH = (84f * d).roundToInt()
        setMeasuredDimension(
            resolveSize(widthMeasureSpec, widthMeasureSpec),
            resolveSize(defaultH, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (data.isEmpty()) return
        val d = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        val labelSpace = 20f * d
        val chartH = (h - labelSpace - 6f * d).coerceAtLeast(16f * d)
        val colW = w / data.size.toFloat()
        val barW = (colW * 0.44f).coerceIn(8f * d, 22f * d)
        val maxMin = (data.maxOfOrNull { it.minutes } ?: 1).coerceAtLeast(30)

        trackPaint.color = ContextCompat.getColor(context, R.color.dial_track)
        labelPaint.color = ContextCompat.getColor(context, R.color.text_3)
        labelPaint.textSize = 10.5f * d

        data.forEachIndexed { idx, day ->
            val cx = colW * idx + colW / 2f
            val left = cx - barW / 2f
            val right = cx + barW / 2f
            val topTrack = 4f * d
            val bottomTrack = topTrack + chartH
            rect.set(left, topTrack, right, bottomTrack)
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, trackPaint)

            if (day.minutes > 0) {
                val frac = (day.minutes.toFloat() / maxMin.toFloat()).coerceIn(0.12f, 1f)
                val barTop = bottomTrack - (chartH * frac)
                barPaint.shader = LinearGradient(
                    0f, barTop, 0f, bottomTrack,
                    accent2Color, accentColor, Shader.TileMode.CLAMP
                )
                rect.set(left, barTop, right, bottomTrack)
                canvas.drawRoundRect(rect, barW / 2f, barW / 2f, barPaint)
            }
            canvas.drawText(day.label, cx, h - 4f * d, labelPaint)
        }
    }
}
