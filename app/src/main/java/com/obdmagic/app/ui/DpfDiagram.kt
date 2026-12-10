package com.obdmagic.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import kotlin.math.sin
import kotlin.random.Random

/** One temperature measuring point along the exhaust (x = 0..1 across the drawing). */
data class ExhaustSensor(val label: String, val celsius: Double?, val x: Float)

private val TEMP_STOPS = listOf(
    0.0 to Color(0xFF5DADE2),   // cold – blue
    150.0 to Color(0xFF2ECC71), // warm – green
    300.0 to Color(0xFFF4D03F), // hot – yellow
    450.0 to Color(0xFFFF8C00), // very hot – orange
    600.0 to Color(0xFFE74C3C), // regen – red
)

/** Colour scale used for every temperature in the diagram. */
fun temperatureColor(c: Double?): Color {
    if (c == null) return Palette.Muted
    if (c <= TEMP_STOPS.first().first) return TEMP_STOPS.first().second
    for (i in 1 until TEMP_STOPS.size) {
        val (t1, c1) = TEMP_STOPS[i]
        val (t0, c0) = TEMP_STOPS[i - 1]
        if (c <= t1) return lerp(c0, c1, ((c - t0) / (t1 - t0)).toFloat())
    }
    return TEMP_STOPS.last().second
}

fun sootColor(pct: Double?): Color = when {
    pct == null -> Palette.Muted
    pct >= 90 -> Palette.Error
    pct >= 70 -> Palette.Likely
    else -> Palette.Ok
}

private class Particle(val fx: Float, val fy: Float, val r: Float, val phase: Float)

/**
 * Stylised exhaust after-treatment: inlet → DOC → DPF → tailpipe.
 * The DPF fills with soot particles according to [sootPct]; during a regeneration they glow
 * and flicker. Temperatures are drawn at their sensor positions, coloured by value.
 */
@Composable
fun DpfDiagram(
    sootPct: Double?,
    sensors: List<ExhaustSensor>,
    deltaPkPa: Double?,
    inletPkPa: Double?,
    outletPkPa: Double?,
    regenerating: Boolean,
    engineRunning: Boolean,
    modifier: Modifier = Modifier,
) {
    val tm = rememberTextMeasurer()
    val particles = remember {
        val rnd = Random(42)
        List(MAX_PARTICLES) { Particle(rnd.nextFloat(), rnd.nextFloat(), 0.6f + rnd.nextFloat() * 0.8f, rnd.nextFloat()) }
            // fill from the inlet side's back wall first, like real soot cake build-up
            .sortedBy { it.fx * 0.3f + it.phase * 0.7f }
    }
    val anim = rememberInfiniteTransition(label = "dpf")
    val flow by anim.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "flow")
    val flicker by anim.animateFloat(0f, 1f, infiniteRepeatable(tween(600, easing = LinearEasing), RepeatMode.Reverse), label = "flicker")

    Canvas(modifier.fillMaxWidth().aspectRatio(2.2f)) {
        val w = size.width
        val h = size.height
        val cy = h * 0.52f
        val pipeH = h * 0.13f
        val docL = w * 0.13f; val docR = w * 0.29f; val docH = h * 0.38f
        val dpfL = w * 0.36f; val dpfR = w * 0.80f; val dpfH = h * 0.56f
        val steel = Color(0xFF3B4652)
        val steelLight = Color(0xFF59687A)

        // ---- pipe tinted by gas temperature along its length
        val known = sensors.filter { it.celsius != null }.sortedBy { it.x }
        val pipeBrush = if (known.size >= 2) Brush.horizontalGradient(
            *known.map { it.x to temperatureColor(it.celsius).copy(alpha = 0.55f) }.toTypedArray(),
            startX = 0f, endX = w,
        ) else Brush.horizontalGradient(listOf(steel, steel))
        drawRect(steel, Offset(0f, cy - pipeH / 2), Size(w, pipeH))
        drawRect(pipeBrush, Offset(0f, cy - pipeH / 2), Size(w, pipeH))

        // ---- moving exhaust gas
        if (engineRunning) {
            for (i in 0 until 14) {
                val x = ((i / 14f + flow) % 1f) * w
                val inCan = (x in docL..docR) || (x in dpfL..dpfR)
                if (!inCan) drawCircle(Color.White.copy(alpha = 0.35f), radius = pipeH * 0.12f,
                    center = Offset(x, cy + sin((x / w) * 25f) * pipeH * 0.15f))
            }
        }

        // ---- DOC (catalyst)
        can(docL, docR, cy, docH, pipeH, steelLight)
        for (i in 1 until 8) {
            val y = cy - docH / 2 + docH * i / 8f
            drawLine(Color(0xFF8E9AA6).copy(alpha = 0.5f), Offset(docL + 6f, y), Offset(docR - 6f, y), strokeWidth = 1.5f)
        }
        label(tm, "DOC", Offset((docL + docR) / 2, cy + docH / 2 + h * 0.06f), Palette.Muted, 11.sp, center = true)

        // ---- DPF body
        can(dpfL, dpfR, cy, dpfH, pipeH, steelLight)
        val innerL = dpfL + w * 0.012f; val innerR = dpfR - w * 0.012f
        val innerT = cy - dpfH / 2 + h * 0.035f; val innerB = cy + dpfH / 2 - h * 0.035f
        val channels = 9
        val chH = (innerB - innerT) / channels
        // wall-flow channels with alternating plugs
        for (i in 0..channels) {
            val y = innerT + i * chH
            drawLine(Color(0xFF9AA5B1).copy(alpha = 0.35f), Offset(innerL, y), Offset(innerR, y), strokeWidth = 1.2f)
        }
        for (i in 0 until channels) {
            val y = innerT + i * chH
            val plugW = w * 0.012f
            val x = if (i % 2 == 0) innerR - plugW else innerL
            drawRect(Color(0xFF6C7A89), Offset(x, y + 1f), Size(plugW, chH - 2f))
        }

        // soot particles
        val pct = (sootPct ?: 0.0).coerceIn(0.0, 100.0)
        val count = (MAX_PARTICLES * pct / 100.0).toInt()
        val baseR = chH * 0.16f
        for (k in 0 until count) {
            val p = particles[k]
            val x = innerL + w * 0.015f + p.fx * (innerR - innerL - w * 0.03f)
            val y = innerT + baseR + p.fy * (innerB - innerT - 2 * baseR)
            val color = if (regenerating) {
                val glow = ((flicker + p.phase) % 1f)
                lerp(Color(0xFFFF4500), Color(0xFFFFD27F), glow).copy(alpha = 0.55f + 0.45f * glow)
            } else Color(0xFF151515).copy(alpha = 0.85f)
            drawCircle(color, radius = baseR * p.r, center = Offset(x, y))
        }
        if (regenerating) {
            drawRoundRect(
                Brush.verticalGradient(listOf(Color(0x00FF6D00), Color(0x55FF6D00), Color(0x00FF6D00))),
                Offset(dpfL, cy - dpfH / 2), Size(dpfR - dpfL, dpfH), CornerRadius(h * 0.06f),
            )
        }

        // soot percentage + Δp under the DPF
        val sootText = sootPct?.let { "Soot ${it.toInt()} %" } ?: "Soot —"
        label(tm, sootText, Offset((dpfL + dpfR) / 2, cy + dpfH / 2 + h * 0.03f), sootColor(sootPct), 15.sp, center = true, bold = true)
        // Title above the DPF, with the differential pressure across it.
        val title = deltaPkPa?.let { "DPF  ·  Δp %.2f kPa".format(it) } ?: "DPF"
        label(tm, title, Offset((dpfL + dpfR) / 2, cy - dpfH / 2 - h * 0.12f),
            if (deltaPkPa != null) PRESSURE else Palette.Muted, if (deltaPkPa != null) 13.sp else 11.sp, center = true, bold = deltaPkPa != null)

        // Pressure gauges below the pipe at the DPF inlet and outlet.
        inletPkPa?.let { gauge(tm, it, x = w * 0.325f, cy = cy, pipeH = pipeH, h = h, alignRight = true) }
        outletPkPa?.let { gauge(tm, it, x = w * 0.855f, cy = cy, pipeH = pipeH, h = h, alignRight = false) }

        // flow arrow at the tailpipe
        val ax = w * 0.975f
        val arrow = Path().apply {
            moveTo(ax, cy); lineTo(ax - pipeH * 0.6f, cy - pipeH * 0.35f); lineTo(ax - pipeH * 0.6f, cy + pipeH * 0.35f); close()
        }
        drawPath(arrow, Color.White.copy(alpha = 0.6f))

        // ---- sensors: probe on the pipe + coloured temperature tag above it
        sensors.forEachIndexed { i, s ->
            val x = s.x * w
            val c = temperatureColor(s.celsius)
            val tagY = if (i % 2 == 0) h * 0.02f else h * 0.13f // stagger to avoid overlaps
            drawLine(c.copy(alpha = 0.7f), Offset(x, cy - pipeH / 2), Offset(x, tagY + h * 0.1f), strokeWidth = 2f)
            drawCircle(c, radius = pipeH * 0.22f, center = Offset(x, cy - pipeH / 2))
            val txt = s.celsius?.let { "${it.toInt()}°" } ?: "—"
            label(tm, txt, Offset(x, tagY), c, 15.sp, center = true, bold = true)
            label(tm, s.label, Offset(x, tagY + h * 0.075f), Palette.Muted, 9.sp, center = true)
        }
    }
}

private const val MAX_PARTICLES = 260
private val PRESSURE = Color(0xFF7FB3FF)

/** Small dial gauge hanging under the pipe, with the value next to it. */
private fun DrawScope.gauge(tm: TextMeasurer, kPa: Double, x: Float, cy: Float, pipeH: Float, h: Float, alignRight: Boolean) {
    val top = cy + pipeH / 2
    val r = h * 0.055f
    val c = Offset(x, top + h * 0.1f + r)
    drawLine(PRESSURE.copy(alpha = 0.7f), Offset(x, top), Offset(x, c.y - r), strokeWidth = 2f)
    drawCircle(Color(0xFF1B2631), r, c)
    drawCircle(PRESSURE, r, c, style = Stroke(width = 2.5f))
    // needle: 0 kPa at 225°, full scale (150 kPa) at -45°
    val frac = (kPa / 150.0).coerceIn(0.0, 1.0)
    val ang = Math.toRadians(225.0 - 270.0 * frac)
    drawLine(PRESSURE, c, Offset(c.x + (r * 0.8f * kotlin.math.cos(ang)).toFloat(), c.y - (r * 0.8f * kotlin.math.sin(ang)).toFloat()),
        strokeWidth = 2.5f)
    drawCircle(PRESSURE, r * 0.15f, c)
    val layout = tm.measure("%.1f kPa".format(kPa), TextStyle(color = PRESSURE, fontSize = 13.sp, fontWeight = FontWeight.Bold))
    val tx = if (alignRight) x - r - 6f - layout.size.width else x + r + 6f
    drawText(layout, topLeft = Offset(tx.coerceIn(0f, (size.width - layout.size.width).coerceAtLeast(0f)), c.y - layout.size.height / 2f))
}

private fun DrawScope.can(l: Float, r: Float, cy: Float, bodyH: Float, pipeH: Float, color: Color) {
    val cone = (r - l) * 0.12f
    val path = Path().apply {
        moveTo(l - cone, cy - pipeH / 2)
        lineTo(l, cy - bodyH / 2); lineTo(r, cy - bodyH / 2)
        lineTo(r + cone, cy - pipeH / 2); lineTo(r + cone, cy + pipeH / 2)
        lineTo(r, cy + bodyH / 2); lineTo(l, cy + bodyH / 2)
        lineTo(l - cone, cy + pipeH / 2); close()
    }
    drawPath(path, Color(0xFF242C35))
    drawPath(path, color, style = Stroke(width = 3f))
}

private fun DrawScope.label(
    tm: TextMeasurer, text: String, pos: Offset, color: Color, fontSize: TextUnit,
    center: Boolean = false, bold: Boolean = false,
) {
    val layout = tm.measure(text, TextStyle(color = color, fontSize = fontSize, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal))
    val x = if (center) pos.x - layout.size.width / 2f else pos.x
    drawText(layout, topLeft = Offset(x.coerceIn(0f, (size.width - layout.size.width).coerceAtLeast(0f)), pos.y))
}
