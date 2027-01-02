package com.muaskar.focus.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.muaskar.focus.R
import kotlin.math.roundToInt

/**
 * Circular Rank Ladder progress ring matching desktop V6 Cockpit.
 */
class RankRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var pct: Int = 0
    private var centerEmoji: String = "🌱"
    private var accentColor: Int = Color.parseColor("#8B5CF6")
    private var accent2Color: Int = Color.parseColor("#3B82F6")

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val emojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val pctPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val rect = RectF()
    private var cachedRadius = -1f
    private var cachedAccent = 0

    fun setState(progressPct: Int, emoji: String, theme: MoodTheme) {
        pct = progressPct.coerceIn(0, 100)
        centerEmoji = emoji
        accentColor = theme.accent
        accent2Color = theme.accent2
        cachedRadius = -1f
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val d = resources.displayMetrics.density
        val size = (86f * d).roundToInt()
        setMeasuredDimension(resolveSize(size, widthMeasureSpec), resolveSize(size, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val size = width.coerceAtMost(height).toFloat()
        if (size <= 0f) return
        val cx = width / 2f
        val cy = height / 2f
        val stroke = 7.5f * d
        val r = (size / 2f) - stroke - 3f * d
        rect.set(cx - r, cy - r, cx + r, cy + r)

        trackPaint.color = ContextCompat.getColor(context, R.color.dial_track)
        trackPaint.strokeWidth = stroke
        canvas.drawArc(rect, 0f, 360f, false, trackPaint)

        if (cachedRadius != r || cachedAccent != accentColor) {
            cachedRadius = r
            cachedAccent = accentColor
            progressPaint.shader = SweepGradient(cx, cy, intArrayOf(accentColor, accent2Color, accentColor), null)
        }
        val sweep = (pct / 100f) * 360f
        if (sweep > 0f) {
            canvas.save()
            canvas.rotate(-90f, cx, cy)
            progressPaint.strokeWidth = stroke
            canvas.drawArc(rect, 0f, sweep, false, progressPaint)
            canvas.restore()
        }

        emojiPaint.textSize = 22f * d
        canvas.drawText(centerEmoji, cx, cy - 2f * d, emojiPaint)

        pctPaint.color = ContextCompat.getColor(context, R.color.text_1)
        pctPaint.textSize = 11.5f * d
        canvas.drawText("$pct%", cx, cy + 18f * d, pctPaint)
    }
}
