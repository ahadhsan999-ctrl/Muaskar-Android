package com.muaskar.focus.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.muaskar.focus.R
import com.muaskar.focus.model.FocusScoring
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Premium interactive circular Focus Duration & Countdown Dial.
 * - Setup mode: drag smoothly around the ring (5..180 min, 5-min magnetic ticks + haptic click).
 *   Also gracefully renders custom durations above 180 min (up to 720 min) at full ring!
 * - Active mode: read-only live animated countdown ring showing remaining HH:MM:SS + finish time.
 */
class FocusTimerDialView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var interactive: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    var onMinutesChanged: ((Int) -> Unit)? = null

    private var setupMinutes: Int = 45
    private var activeRemainingSeconds: Int = 0
    private var activeTotalSeconds: Int = 1
    private var activeTitle: String = "الوقت المتبقي"
    private var isDragging: Boolean = false
    private var moodTheme: MoodTheme = MoodPalette.NEBULA

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val thumbOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val thumbInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val mainTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val finishPillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val finishTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val arcRect = RectF()
    private val pillRect = RectF()
    private var cx = 0f
    private var cy = 0f
    private var radius = 0f
    private var strokePx = 0f
    private var lastGradientRadius = -1f

    fun setMinutes(minutes: Int, notify: Boolean = false) {
        val clamped = minutes.coerceIn(1, 720)
        val changed = clamped != setupMinutes
        setupMinutes = clamped
        invalidate()
        if (changed && notify) {
            onMinutesChanged?.invoke(clamped)
        }
    }

    fun setMoodTheme(theme: MoodTheme) {
        moodTheme = theme
        lastGradientRadius = -1f
        invalidate()
    }

    fun getMinutes(): Int = setupMinutes

    fun setActiveCountdown(remainingSeconds: Int, totalSeconds: Int, title: String = "الوقت المتبقي") {
        activeRemainingSeconds = remainingSeconds.coerceAtLeast(0)
        activeTotalSeconds = totalSeconds.coerceAtLeast(1)
        activeTitle = title
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        val defaultSize = (232f * density).roundToInt()
        val w = resolveSize(defaultSize, widthMeasureSpec)
        val h = resolveSize(defaultSize, heightMeasureSpec)
        val size = w.coerceAtMost(h)
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val size = width.coerceAtMost(height).toFloat()
        if (size <= 0f) return

        cx = width / 2f
        cy = height / 2f
        strokePx = 14f * density
        radius = (size / 2f) - strokePx - (16f * density)
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        val colorAccent = moodTheme.accent
        val colorAccent2 = moodTheme.accent2
        val colorSuccess = ContextCompat.getColor(context, R.color.success)
        val colorTrack = ContextCompat.getColor(context, R.color.dial_track)
        val colorTick = ContextCompat.getColor(context, R.color.dial_tick)
        val colorText1 = ContextCompat.getColor(context, R.color.text_1)
        val colorText2 = ContextCompat.getColor(context, R.color.text_2)
        val colorSoft = moodTheme.accentSoft

        val progressFraction = if (interactive) {
            (setupMinutes.toFloat() / MAX_DIAL_MINUTES.toFloat()).coerceIn(0.02f, 1f)
        } else {
            (activeRemainingSeconds.toFloat() / activeTotalSeconds.toFloat()).coerceIn(0f, 1f)
        }
        val sweepAngle = progressFraction * 360f

        // 60 Outer Orbital Chronograph Ticks (lit ticks up to active duration/progress!)
        val tickOuter = radius + (15f * density)
        val tickInnerShort = radius + (10.5f * density)
        val tickInnerLong = radius + (8f * density)
        val litTicks = (progressFraction * 60f).roundToInt().coerceIn(0, 60)
        for (i in 0 until 60) {
            val deg = (i * 6.0) - 90.0
            val rad = deg * PI / 180.0
            val isMajor = i % 5 == 0
            val isLit = i <= litTicks && progressFraction > 0f
            tickPaint.color = if (isLit) (if (interactive) colorAccent else colorSuccess) else colorTick
            tickPaint.alpha = if (isLit) (if (isMajor) 255 else 185) else (if (isMajor) 140 else 80)
            tickPaint.strokeWidth = (if (isMajor) 2.2f else 1.2f) * density
            val inner = if (isMajor) tickInnerLong else tickInnerShort
            canvas.drawLine(
                cx + (cos(rad) * inner).toFloat(),
                cy + (sin(rad) * inner).toFloat(),
                cx + (cos(rad) * tickOuter).toFloat(),
                cy + (sin(rad) * tickOuter).toFloat(),
                tickPaint
            )
        }

        // Track ring
        trackPaint.color = colorTrack
        trackPaint.strokeWidth = strokePx
        canvas.drawArc(arcRect, 0f, 360f, false, trackPaint)

        // Refresh sweep gradient when size or mood changes
        if (lastGradientRadius != radius) {
            lastGradientRadius = radius
            progressPaint.shader = SweepGradient(
                cx,
                cy,
                intArrayOf(colorAccent, colorAccent2, colorSuccess, colorAccent),
                floatArrayOf(0f, 0.45f, 0.85f, 1f)
            )
        }

        // Breathing soft halo glow behind active arc
        glowPaint.color = if (interactive) moodTheme.dialGlow else colorSuccess
        glowPaint.alpha = 52
        glowPaint.strokeWidth = strokePx + (12f * density)
        if (sweepAngle > 0f) {
            canvas.save()
            canvas.rotate(-90f, cx, cy)
            canvas.drawArc(arcRect, 0f, sweepAngle, false, glowPaint)

            progressPaint.strokeWidth = strokePx
            canvas.drawArc(arcRect, 0f, sweepAngle, false, progressPaint)
            canvas.restore()
        }

        // Draggable thumb handle / comet head dot
        val angleRad = (sweepAngle - 90f) * PI / 180.0
        val tx = cx + (cos(angleRad) * radius).toFloat()
        val ty = cy + (sin(angleRad) * radius).toFloat()
        if (interactive) {
            thumbOuterPaint.color = if (isDragging) colorAccent2 else colorAccent
            canvas.drawCircle(tx, ty, (if (isDragging) 14.5f else 12.5f) * density, thumbOuterPaint)
            canvas.drawCircle(tx, ty, 5.2f * density, thumbInnerPaint)
        } else if (sweepAngle > 0f) {
            thumbOuterPaint.color = colorSuccess
            canvas.drawCircle(tx, ty, 7.5f * density, thumbOuterPaint)
            canvas.drawCircle(tx, ty, 3.2f * density, thumbInnerPaint)
        }

        // Center Typography
        if (interactive) {
            val displayMain = if (setupMinutes < 60) {
                "$setupMinutes د"
            } else {
                val h = setupMinutes / 60
                val m = setupMinutes % 60
                String.format("%d:%02d", h, m)
            }
            mainTextPaint.color = colorText1
            mainTextPaint.textSize = (if (setupMinutes < 60) 40f else 38f) * density
            canvas.drawText(displayMain, cx, cy - (6f * density), mainTextPaint)

            subTextPaint.color = colorText2
            subTextPaint.textSize = 12f * density
            val subLabel = if (setupMinutes > MAX_DIAL_MINUTES) {
                FocusScoring.formatCompactDuration(setupMinutes) + " · مدة مخصصة"
            } else {
                FocusScoring.formatArabicDurationLabel(setupMinutes)
            }
            canvas.drawText(subLabel, cx, cy + (18f * density), subTextPaint)

            val finishTime = FocusScoring.formatFinishTimeFromNow(setupMinutes * 60)
            if (finishTime.isNotBlank()) {
                val pillText = "ينتهي $finishTime"
                finishTextPaint.textSize = 11.5f * density
                val tw = finishTextPaint.measureText(pillText)
                val pw = tw + (22f * density)
                val ph = 24f * density
                val py = cy + (31f * density)
                pillRect.set(cx - pw / 2f, py, cx + pw / 2f, py + ph)
                finishPillPaint.color = colorSoft
                canvas.drawRoundRect(pillRect, ph / 2f, ph / 2f, finishPillPaint)
                finishTextPaint.color = colorAccent
                val textY = py + ph / 2f - ((finishTextPaint.descent() + finishTextPaint.ascent()) / 2f)
                canvas.drawText(pillText, cx, textY, finishTextPaint)
            }
        } else {
            subTextPaint.color = colorSuccess
            subTextPaint.textSize = 12f * density
            canvas.drawText(activeTitle, cx, cy - (34f * density), subTextPaint)

            mainTextPaint.color = colorText1
            mainTextPaint.textSize = 31f * density
            canvas.drawText(FocusScoring.formatClock(activeRemainingSeconds), cx, cy + (4f * density), mainTextPaint)

            val finishTime = FocusScoring.formatFinishTimeFromNow(activeRemainingSeconds)
            if (finishTime.isNotBlank()) {
                val pillText = "ينتهي $finishTime"
                finishTextPaint.textSize = 11.5f * density
                val tw = finishTextPaint.measureText(pillText)
                val pw = tw + (22f * density)
                val ph = 24f * density
                val py = cy + (24f * density)
                pillRect.set(cx - pw / 2f, py, cx + pw / 2f, py + ph)
                finishPillPaint.color = ContextCompat.getColor(context, R.color.success_soft)
                canvas.drawRoundRect(pillRect, ph / 2f, ph / 2f, finishPillPaint)
                finishTextPaint.color = colorSuccess
                val textY = py + ph / 2f - ((finishTextPaint.descent() + finishTextPaint.ascent()) / 2f)
                canvas.drawText(pillText, cx, textY, finishTextPaint)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!interactive) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val dist = hypot((event.x - cx).toDouble(), (event.y - cy).toDouble()).toFloat()
                if (dist > radius * 0.48f && dist < radius + strokePx * 2.2f) {
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    updateMinutesFromTouch(event.x, event.y)
                    return true
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging) {
                    updateMinutesFromTouch(event.x, event.y)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDragging) {
                    isDragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateMinutesFromTouch(x: Float, y: Float) {
        val rawDeg = Math.toDegrees(atan2((y - cy).toDouble(), (x - cx).toDouble()))
        val normalized = (rawDeg + 90.0 + 360.0) % 360.0
        val rawMin = ((normalized / 360.0) * MAX_DIAL_MINUTES).roundToInt()
        val snapped = ((rawMin + 2) / 5) * 5
        val finalMin = snapped.coerceIn(5, MAX_DIAL_MINUTES)
        if (finalMin != setupMinutes) {
            setupMinutes = finalMin
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onMinutesChanged?.invoke(finalMin)
            invalidate()
        }
    }

    companion object {
        const val MAX_DIAL_MINUTES = 180
    }
}
