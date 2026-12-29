package io.github.muserooms.ha

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.TypedValue
import android.view.View
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Pure helpers for Unicode block sparklines, trend direction, and min/max calculation. */
object HaSparkline {
    private const val BLOCKS = "▁▂▃▄▅▆▇█"
    private const val MID_BLOCK_INDEX = 3 // '▄'
    const val DEFAULT_RECENT_POINTS = 12

    /**
     * Resamples [values] to [width] points and renders them with Unicode block characters (`▁`..`█`).
     * Constant series use the middle block (`▄`). Empty input or non-positive [width] returns `""`.
     */
    fun blocks(values: List<Double>, width: Int = 12): String {
        if (width <= 0) return ""
        val clean = values.filter { it.isFinite() }
        if (clean.isEmpty()) return ""

        val resampled = resample(clean, width)
        val (min, max) = minMax(resampled) ?: return ""
        val span = max - min
        if (span < 1e-9) {
            return BLOCKS[MID_BLOCK_INDEX].toString().repeat(width)
        }
        val sb = StringBuilder(width)
        val maxIdx = BLOCKS.length - 1
        for (v in resampled) {
            val norm = ((v - min) / span).coerceIn(0.0, 1.0)
            val idx = (norm * maxIdx).roundToInt().coerceIn(0, maxIdx)
            sb.append(BLOCKS[idx])
        }
        return sb.toString()
    }

    private fun resample(values: List<Double>, width: Int): List<Double> {
        val n = values.size
        if (n == width) return values
        if (n == 1) return List(width) { values[0] }
        if (width == 1) return listOf(values.average())
        if (n > width) {
            return List(width) { i ->
                val start = (i * n) / width
                val end = (((i + 1) * n) / width).coerceAtLeast(start + 1).coerceAtMost(n)
                var sum = 0.0
                for (k in start until end) sum += values[k]
                sum / (end - start)
            }
        }
        return List(width) { i ->
            val pos = i.toDouble() * (n - 1) / (width - 1)
            val lo = floor(pos).toInt().coerceIn(0, n - 1)
            val hi = ceil(pos).toInt().coerceIn(0, n - 1)
            val frac = pos - lo
            values[lo] + (values[hi] - values[lo]) * frac
        }
    }

    /**
     * Computes trend direction (`+1` rising, `0` steady, `-1` falling) by comparing the last hour
     * (last 12 points at 5-minute buckets, or the second half when fewer than 13 points are present)
     * against the preceding points.
     */
    fun trend(values: List<Double>, threshold: Double = 0.3): Int {
        val clean = values.filter { it.isFinite() }
        if (clean.size < 2) return 0
        val split = if (clean.size > DEFAULT_RECENT_POINTS) {
            clean.size - DEFAULT_RECENT_POINTS
        } else {
            clean.size / 2
        }
        if (split <= 0 || split >= clean.size) return 0
        return trend(clean.subList(0, split), clean.subList(split, clean.size), threshold)
    }

    /** Computes trend direction (`+1`, `0`, `-1`) comparing [recent] average against [earlier] average. */
    fun trend(earlier: List<Double>, recent: List<Double>, threshold: Double = 0.3): Int {
        val e = earlier.filter { it.isFinite() }
        val r = recent.filter { it.isFinite() }
        if (e.isEmpty() || r.isEmpty()) return 0
        val diff = r.average() - e.average()
        val thr = threshold.coerceAtLeast(0.0)
        return when {
            diff > thr -> 1
            diff < -thr -> -1
            else -> 0
        }
    }

    /** Maps a trend value (`+1` / `0` / `-1`) to `"↑"` / `"→"` / `"↓"`. */
    fun arrow(t: Int): String = when {
        t > 0 -> "↑"
        t < 0 -> "↓"
        else -> "→"
    }

    /** Returns `(min, max)` of finite values in [values], or null when empty. */
    fun minMax(values: List<Double>): Pair<Double, Double>? {
        var min = Double.POSITIVE_INFINITY
        var max = Double.NEGATIVE_INFINITY
        var any = false
        for (v in values) {
            if (!v.isFinite()) continue
            if (v < min) min = v
            if (v > max) max = v
            any = true
        }
        return if (any) min to max else null
    }
}

/**
 * Compact sparkline chart View showing a temperature polyline, an optional semi-transparent
 * humidity polyline, and min/max value labels.
 */
class HaSparklineView(context: Context) : View(context) {
    private var tempSamples: List<HaSample> = emptyList()
    private var humSamples: List<HaSample> = emptyList()
    private var palette: HaPalette = HaTheme.DARK
    private var textScale: Float = 1.0f

    private val density = context.resources.displayMetrics.density
    private val tempPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.sparkTemp
        strokeWidth = 2f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val humPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.sparkHum
        strokeWidth = 1.5f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.sparkTemp
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.textMuted
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            BASE_LABEL_SP,
            context.resources.displayMetrics,
        )
    }
    private val path = Path()

    fun setPalette(next: HaPalette) {
        if (palette == next) return
        palette = next
        tempPaint.color = next.sparkTemp
        humPaint.color = next.sparkHum
        dotPaint.color = next.sparkTemp
        labelPaint.color = next.textMuted
        invalidate()
    }

    /** Applies an absolute text-scale multiplier (never cumulative) to the min/max labels. */
    fun setTextScale(multiplier: Float) {
        val clamped = multiplier.coerceIn(1.0f, 1.6f)
        if (textScale == clamped) return
        textScale = clamped
        labelPaint.textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            BASE_LABEL_SP * textScale,
            context.resources.displayMetrics,
        )
        invalidate()
    }

    fun setData(temp: List<HaSample>, hum: List<HaSample> = emptyList()) {
        tempSamples = temp.sortedBy { it.atMs }
        humSamples = hum.sortedBy { it.atMs }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (tempSamples.isEmpty() && humSamples.isEmpty()) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padH = 4f * density
        val padV = 4f * density
        val labelWidth = 34f * textScale * density
        val chartLeft = padH
        val chartRight = (w - labelWidth - padH).coerceAtLeast(chartLeft + 1f)
        val chartTop = padV
        val chartBottom = (h - padV).coerceAtLeast(chartTop + 1f)

        val allTimes = (tempSamples.asSequence() + humSamples.asSequence()).map { it.atMs }
        val minT = allTimes.minOrNull() ?: return
        val maxT = allTimes.maxOrNull() ?: return
        val timeSpan = (maxT - minT).coerceAtLeast(1L).toDouble()

        if (humSamples.isNotEmpty()) {
            drawSeries(canvas, humSamples, minT, timeSpan, chartLeft, chartRight, chartTop, chartBottom, humPaint, false)
        }
        if (tempSamples.isNotEmpty()) {
            drawSeries(canvas, tempSamples, minT, timeSpan, chartLeft, chartRight, chartTop, chartBottom, tempPaint, true)
        }

        val primary = if (tempSamples.isNotEmpty()) tempSamples else humSamples
        val unit = if (tempSamples.isNotEmpty()) "°" else "%"
        val mm = HaSparkline.minMax(primary.map { it.value }) ?: return
        val maxText = formatVal(mm.second, tempSamples.isNotEmpty()) + unit
        val minText = formatVal(mm.first, tempSamples.isNotEmpty()) + unit
        val labelX = chartRight + 3f * density
        val fm = labelPaint.fontMetrics
        canvas.drawText(maxText, labelX, chartTop - fm.ascent, labelPaint)
        canvas.drawText(minText, labelX, chartBottom - fm.descent, labelPaint)
    }

    private fun drawSeries(
        canvas: Canvas,
        samples: List<HaSample>,
        minT: Long,
        timeSpan: Double,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
        paint: Paint,
        drawSingleDot: Boolean,
    ) {
        val mm = HaSparkline.minMax(samples.map { it.value }) ?: return
        val span = mm.second - mm.first
        val chartW = right - left
        val chartH = bottom - top

        fun mapX(atMs: Long): Float =
            if (samples.size == 1) left + chartW * 0.5f
            else left + (((atMs - minT) / timeSpan).toFloat().coerceIn(0f, 1f) * chartW)

        fun mapY(v: Double): Float =
            if (span < 1e-9) top + chartH * 0.5f
            else bottom - (((v - mm.first) / span).toFloat().coerceIn(0f, 1f) * chartH)

        if (samples.size == 1) {
            if (drawSingleDot) {
                canvas.drawCircle(mapX(samples[0].atMs), mapY(samples[0].value), 2.5f * density, dotPaint)
            }
            return
        }
        path.reset()
        samples.forEachIndexed { i, s ->
            val x = mapX(s.atMs)
            val y = mapY(s.value)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, paint)
    }

    private fun formatVal(v: Double, isTemp: Boolean): String =
        if (isTemp) String.format(Locale.US, "%.1f", v)
        else v.roundToInt().toString()

    companion object {
        private const val BASE_LABEL_SP = 9.5f
    }
}
