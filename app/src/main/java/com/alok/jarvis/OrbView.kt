package com.alok.jarvis

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Tejas orb: a glowing core of light with flowing rings and orbiting sparks.
 * Gold = ready · Sky = listening · Violet = thinking · Bright gold = speaking · Red = recording a meeting.
 */
class OrbView(context: Context) : View(context) {
    var state: String = "off"
        set(v) { field = v; invalidate() }
    var recording = false
        set(v) { field = v; invalidate() }
    var onCore: (() -> Unit)? = null

    private var ms = 0f
    private var pressed = false
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { maskFilter = BlurMaskFilter(60f, BlurMaskFilter.Blur.NORMAL) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init { setLayerType(LAYER_TYPE_SOFTWARE, null) }   // needed for the blur glow

    private val anim = ValueAnimator.ofFloat(0f, 1_000_000f).apply {
        duration = 1_000_000L; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { ms = it.animatedValue as Float; invalidate() }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

    private fun colors(): Pair<Int, Int> = when {
        state == "off" -> Ui.OFF to Color.parseColor("#22222A")
        recording && state == "idle" -> Ui.RED to Color.parseColor("#7A1420")
        state == "listening" -> Ui.SKY to Color.parseColor("#1B5C9E")
        state == "thinking" -> Ui.VIOLET to Color.parseColor("#3D2A8C")
        state == "error" -> Ui.RED to Color.parseColor("#5C1018")
        state == "speaking" -> Color.parseColor("#FFD27A") to Ui.FLAME
        else -> Ui.GOLD to Ui.FLAME
    }
    private fun speed() = when (state) {
        "idle" -> 0.5f; "listening" -> 1.5f; "thinking" -> 2.6f; "speaking" -> 1.8f; "error" -> 0.4f; else -> 0.12f
    }

    override fun onDraw(cv: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val R = min(width, height) * 0.36f
        val (c1, c2) = colors()
        val t = ms / 1000f * speed()
        val d = Ui.dp(context, 1f).toFloat()
        val beat = (sin(ms / 1000f * (if (state == "speaking") 9f else if (recording) 4f else 2.2f)) + 1f) / 2f
        val alive = state != "off"

        // outer glow
        glow.color = Ui.alpha(c1, if (alive) (70 + 40 * beat).toInt() else 25)
        cv.drawCircle(cx, cy, R * (0.92f + 0.05f * beat), glow)

        // core sphere: bright centre fading to deep edge
        fill.shader = RadialGradient(cx - R * 0.18f, cy - R * 0.22f, R * 1.05f,
            intArrayOf(Color.WHITE, c1, c2, Ui.alpha(c2, 0)), floatArrayOf(0f, 0.28f, 0.72f, 1f), Shader.TileMode.CLAMP)
        fill.alpha = if (pressed) 255 else 235
        cv.drawCircle(cx, cy, R * (0.62f + (if (alive) 0.04f else 0f) * beat), fill)
        fill.shader = null

        // flowing rings (sweep gradient so they fade along their length)
        for (k in 0 until 3) {
            val rr = R * (0.86f + k * 0.14f)
            val rot = t * (40f + k * 22f) * (if (k % 2 == 0) 1 else -1)
            ring.strokeWidth = d * (2.2f - k * 0.5f)
            ring.shader = SweepGradient(cx, cy, intArrayOf(Ui.alpha(c1, 0), Ui.alpha(c1, 200 - k * 50), Ui.alpha(c1, 0)),
                floatArrayOf(0f, 0.25f, 0.5f))
            cv.save(); cv.rotate(rot, cx, cy)
            rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
            cv.drawArc(rect, 0f, 180f + 40f * sin(t + k), false, ring)
            cv.restore()
        }
        ring.shader = null

        // orbiting sparks
        if (alive) for (k in 0 until 6) {
            val a = t * (0.9f + k * 0.13f) + k * 1.05f
            val rr = R * (1.05f + 0.12f * sin(t * 0.7f + k))
            dot.color = Ui.alpha(c1, (120 + 100 * ((sin(t * 2 + k) + 1) / 2)).toInt())
            cv.drawCircle(cx + cos(a) * rr, cy + sin(a) * rr, d * (1.4f + (k % 3) * 0.6f), dot)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val inside = hypot(e.x - width / 2f, e.y - height / 2f) < min(width, height) * 0.45f
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { pressed = inside; invalidate() }
            MotionEvent.ACTION_UP -> { if (pressed && inside) { onCore?.invoke(); performClick() }; pressed = false; invalidate() }
            MotionEvent.ACTION_CANCEL -> { pressed = false; invalidate() }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}
package com.alok.jarvis

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** Minimal orb: soft core + two thin rotating arcs. Tap = talk. */
class OrbView(context: Context) : View(context) {
    var state: String = "off"
        set(v) { field = v; invalidate() }
    var onCore: (() -> Unit)? = null

    private var ms = 0f
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private var pressed = false

    private val anim = ValueAnimator.ofFloat(0f, 1_000_000f).apply {
        duration = 1_000_000L; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { ms = it.animatedValue as Float; invalidate() }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

    private fun color() = when (state) {
        "idle" -> Ui.CYAN; "listening" -> Ui.GREEN; "thinking" -> Ui.AMBER
        "speaking" -> Ui.CYAN; "error" -> Ui.RED; else -> Ui.OFF
    }
    private fun speed() = when (state) {
        "idle" -> 0.6f; "listening" -> 1.6f; "thinking" -> 2.4f; "speaking" -> 1.6f; else -> 0.15f
    }

    override fun onDraw(cv: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val R = min(width, height) * 0.40f
        val c = color()
        val t = ms / 1000f * speed()
        val d = Ui.dp(context, 1f).toFloat()
        val pulse = (sin(t * 3f) + 1f) / 2f
        val active = state == "listening" || state == "speaking"

        // soft halo
        fill.color = Ui.alpha(c, if (active) 40 else 22)
        cv.drawCircle(cx, cy, R * (0.78f + 0.06f * pulse), fill)

        // core
        fill.color = Ui.alpha(c, if (pressed) 255 else 225)
        cv.drawCircle(cx, cy, R * (0.48f + (if (active) 0.05f else 0.02f) * pulse), fill)

        // two thin arcs
        stroke.strokeWidth = d * 1.5f
        stroke.color = Ui.alpha(c, 170)
        rect.set(cx - R, cy - R, cx + R, cy + R)
        cv.drawArc(rect, t * 40f, 110f, false, stroke)
        cv.drawArc(rect, t * 40f + 180f, 60f, false, stroke)
        stroke.color = Ui.alpha(c, 90)
        val r2 = R * 0.9f
        rect.set(cx - r2, cy - r2, cx + r2, cy + r2)
        cv.drawArc(rect, -t * 55f, 80f, false, stroke)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val inside = hypot(e.x - width / 2f, e.y - height / 2f) < min(width, height) * 0.45f
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { pressed = inside; invalidate() }
            MotionEvent.ACTION_UP -> { if (pressed && inside) { onCore?.invoke(); performClick() }; pressed = false; invalidate() }
            MotionEvent.ACTION_CANCEL -> { pressed = false; invalidate() }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}
