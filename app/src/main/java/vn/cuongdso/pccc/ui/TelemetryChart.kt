package vn.cuongdso.pccc.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import vn.cuongdso.pccc.R
import vn.cuongdso.pccc.data.History
import vn.cuongdso.pccc.data.Reading
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
internal fun TelemetryChart(
    title: String, unit: String, readings: List<Reading>, range: History, compact: Boolean = false
) {
    val samples = remember(readings, range.from, range.to) {
        readings.mapNotNull { reading ->
            reading.value.toDoubleOrNull()
                ?.takeIf { it.isFinite() && reading.time in range.from..range.to }
                ?.let { ChartSample(reading.time, it) }
        }.sortedBy { it.time }
    }
    var selectedTime by remember { mutableStateOf<Long?>(null) }
    val selected = samples.firstOrNull { it.time == selectedTime }
    val current = selected ?: samples.lastOrNull()
    Block(title) {
        if (current == null || range.to <= range.from) {
            Text(stringResource(R.string.chart_empty))
            return@Block
        }
        val colors = MaterialTheme.colorScheme
        val labelStyle = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (selected == null) R.string.chart_latest else R.string.chart_selected),
                    style = labelStyle)
                Text(number(current.value.toString(), unit),
                    style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall,
                    color = colors.tertiary)
            }
            Spacer(Modifier.size(8.dp))
            Text(date(current.time), style = labelStyle)
        }

        val span = range.to - range.from
        val ticks = remember(samples, unit) { axisTicks(samples, unit == "°C") }
        val formatter = remember { NumberFormat.getNumberInstance().apply { maximumFractionDigits = 3 } }
        val measurer = rememberTextMeasurer()
        val yLabels = ticks.map { measurer.measure(formatter.format(it), labelStyle) }
        val timeLabels = remember(range.from, range.to) {
            val pattern = if (span > 86_400_000L) "dd/MM" else "HH:mm"
            val timeFormat = DateTimeFormatter.ofPattern(pattern).withZone(ZoneId.systemDefault())
            listOf(range.from, range.from + span / 2, range.to).map {
                timeFormat.format(Instant.ofEpochMilli(it))
            }
        }.map { measurer.measure(it, labelStyle) }
        val labelHeight = yLabels.first().size.height.toFloat()
        val left = yLabels.maxOf { it.size.width }.toFloat() + with(LocalDensity.current) { 8.dp.toPx() }
        val right = with(LocalDensity.current) { 4.dp.toPx() }
        val description = stringResource(R.string.chart_description, title, samples.size)
        fun select(x: Float, width: Int) {
            val position = ((x - left) / (width - left - right).coerceAtLeast(1f)).coerceIn(0f, 1f)
            val time = range.from + (position.toDouble() * span).toLong()
            selectedTime = samples.minByOrNull { abs(it.time - time) }?.time
        }

        Canvas(
            Modifier.fillMaxWidth().height(if (compact) 112.dp else 158.dp)
                .semantics { contentDescription = description }
                .pointerInput(samples, range.from, range.to, left, right) {
                    detectTapGestures { select(it.x, size.width) }
                }
                .pointerInput(samples, range.from, range.to, left, right) {
                    detectHorizontalDragGestures(onDragStart = { select(it.x, size.width) }) { event, _ ->
                        select(event.position.x, size.width)
                    }
                }
        ) {
            val endX = size.width - right
            val top = labelHeight / 2
            val bottom = size.height - timeLabels[0].size.height - 7.dp.toPx()
            val plotWidth = endX - left
            val plotHeight = bottom - top
            if (plotWidth <= 0 || plotHeight <= 0) return@Canvas
            fun y(value: Double) = bottom -
                ((value - ticks.first()) / (ticks.last() - ticks.first())).toFloat() * plotHeight
            fun position(sample: ChartSample) = Offset(
                left + ((sample.time - range.from).toDouble() / span).toFloat() * plotWidth, y(sample.value)
            )

            ticks.forEachIndexed { index, tick ->
                val height = y(tick)
                val label = yLabels[index]
                drawLine(colors.outlineVariant.copy(alpha = 0.6f), Offset(left, height), Offset(endX, height))
                drawText(label, topLeft = Offset(left - 8.dp.toPx() - label.size.width, height - labelHeight / 2))
            }
            timeLabels.forEachIndexed { index, label ->
                val anchor = when (index) {
                    0 -> left
                    1 -> left + (plotWidth - label.size.width) / 2
                    else -> endX - label.size.width
                }
                drawText(label, topLeft = Offset(anchor, bottom + 7.dp.toPx()))
            }

            val maxGap = span / 240 + 1_000L
            val line = Path()
            samples.forEachIndexed { index, sample ->
                val point = position(sample)
                val previous = samples.getOrNull(index - 1)
                if (previous != null && sample.time - previous.time <= maxGap) {
                    line.lineTo(point.x, point.y)
                } else {
                    line.moveTo(point.x, point.y)
                    val next = samples.getOrNull(index + 1)
                    if (next == null || next.time - sample.time > maxGap) {
                        drawCircle(colors.tertiary, 1.5.dp.toPx(), point)
                    }
                }
            }
            drawPath(line, colors.tertiary, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            selected?.let { sample ->
                val point = position(sample)
                drawLine(colors.tertiary.copy(alpha = 0.46f), Offset(point.x, top), Offset(point.x, bottom))
                drawCircle(colors.surface, 4.5.dp.toPx(), point)
                drawCircle(colors.tertiary, 2.8.dp.toPx(), point)
            }
        }
    }
}

private data class ChartSample(val time: Long, val value: Double)

private fun axisTicks(samples: List<ChartSample>, temperature: Boolean): List<Double> {
    val minimum = samples.minOf { it.value }
    val maximum = samples.maxOf { it.value }
    val span = (maximum - minimum).coerceAtLeast(if (temperature) 2.0 else 0.5)
    val targetStep = span / 3
    val magnitude = 10.0.pow(floor(log10(targetStep)))
    val step = listOf(1.0, 2.0, 2.5, 5.0, 10.0).first { it * magnitude >= targetStep } * magnitude
    val midpoint = minimum + (maximum - minimum) / 2
    val first = floor((midpoint - span / 2) / step)
    val last = ceil((midpoint + span / 2) / step)
    return List((last - first).roundToInt() + 1) { (first + it) * step }
}
