package com.lxg.lihome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lxg.lihome.core.HistoryPoint
import com.lxg.lihome.ui.theme.L4
import com.lxg.lihome.ui.theme.OnSurface
import com.lxg.lihome.ui.theme.OnSurfaceVariant
import kotlin.math.roundToInt

@Composable
fun TrendChart(
    points: List<HistoryPoint>,
    unit: String,
    decimals: Int,
    labelOf: (Long) -> String,
) {
    var selected by remember(points) { mutableIntStateOf(-1) }
    val density = LocalDensity.current

    if (points.isEmpty()) {
        Box(
            Modifier.fillMaxWidth().height(160.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("暂无采样数据", color = OnSurfaceVariant, fontSize = 13.sp)
        }
        return
    }

    BoxWithConstraints(Modifier.fillMaxWidth().height(176.dp)) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val padPx = with(density) { 12.dp.toPx() }
        val bottomPx = with(density) { 24.dp.toPx() }
        val plotW = (widthPx - padPx * 2).coerceAtLeast(1f)
        val plotH = (heightPx - padPx - bottomPx).coerceAtLeast(1f)
        val min = points.minOf { it.v }
        val max = points.maxOf { it.v }
        val span = (max - min).coerceAtLeast(if (decimals > 0) 0.2 else 1.0)
        val lo = min - span * 0.2
        val hi = max + span * 0.2

        fun xOf(i: Int) = padPx + if (points.size <= 1) plotW / 2 else i * plotW / (points.size - 1)
        fun yOf(v: Double) = padPx + ((hi - v) / (hi - lo) * plotH).toFloat()
        fun nearest(x: Float): Int {
            var best = 0
            var distance = Float.MAX_VALUE
            points.indices.forEach { i ->
                val d = kotlin.math.abs(xOf(i) - x)
                if (d < distance) {
                    distance = d
                    best = i
                }
            }
            return best
        }

        // Resolve theme colours in composition; Canvas draw lambdas are not @Composable.
        val accentColor = MaterialTheme.colorScheme.primary
        val gridColor = L4
        val guideColor = OnSurfaceVariant.copy(alpha = 0.55f)

        androidx.compose.foundation.Canvas(
            Modifier
                .matchParentSize()
                .pointerInput(points) {
                    detectTapGestures { offset -> selected = nearest(offset.x) }
                }
                .pointerInput(points) {
                    detectHorizontalDragGestures(
                        onDragEnd = { selected = -1 },
                    ) { change, _ -> selected = nearest(change.position.x) }
                },
        ) {
            for (step in 0..2) {
                val gy = padPx + step * plotH / 2
                drawLine(gridColor, Offset(padPx, gy), Offset(padPx + plotW, gy), strokeWidth = 1f)
            }
            val coords = points.mapIndexed { i, p -> Offset(xOf(i), yOf(p.v)) }
            val line = Path().apply {
                moveTo(coords.first().x, coords.first().y)
                coords.drop(1).forEach { lineTo(it.x, it.y) }
            }
            val area = Path().apply {
                addPath(line)
                lineTo(coords.last().x, padPx + plotH)
                lineTo(coords.first().x, padPx + plotH)
                close()
            }
            drawPath(area, color = accentColor.copy(alpha = 0.10f))
            drawPath(line, color = accentColor, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
            drawCircle(accentColor, radius = 4.dp.toPx(), center = coords.first())
            drawCircle(accentColor, radius = 4.dp.toPx(), center = coords.last())

            if (selected in coords.indices) {
                val c = coords[selected]
                drawLine(
                    color = guideColor,
                    start = Offset(c.x, padPx),
                    end = Offset(c.x, padPx + plotH),
                    strokeWidth = 1f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)),
                )
                drawCircle(Color.White, radius = 6.5.dp.toPx(), center = c)
                drawCircle(accentColor, radius = 4.5.dp.toPx(), center = c)
            }
        }

        Text(
            labelOf(points.first().t),
            color = OnSurfaceVariant,
            fontSize = 10.sp,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 8.dp),
        )
        Text(
            labelOf(points[points.size / 2].t),
            color = OnSurfaceVariant,
            fontSize = 10.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        Text(
            labelOf(points.last().t),
            color = OnSurfaceVariant,
            fontSize = 10.sp,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp),
        )

        if (selected in points.indices) {
            val p = points[selected]
            val bubbleW = with(density) { 112.dp.toPx() }
            val left = (xOf(selected) - bubbleW / 2).coerceIn(0f, widthPx - bubbleW)
            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .offset(x = with(density) { left.toDp() }, y = 0.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(OnSurface.copy(alpha = 0.92f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    "%s %s".format(p.v.roundTo(decimals), unit),
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(labelOf(p.t), color = Color(0xFFC6CDD8), fontSize = 10.sp)
            }
        }
    }
}

fun Double.roundTo(decimals: Int): String = "%.${decimals}f".format(this)

@Composable
fun ChartStats(points: List<HistoryPoint>, unit: String, decimals: Int) {
    if (points.isEmpty()) return
    val min = points.minOf { it.v }
    val max = points.maxOf { it.v }
    val avg = points.map { it.v }.average()
    Spacer(Modifier.height(6.dp))
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
    ) {
        Text("最低 ${min.roundTo(decimals)}", color = OnSurfaceVariant, fontSize = 11.sp)
        Text("均值 ${avg.roundTo(decimals)}", color = OnSurfaceVariant, fontSize = 11.sp)
        Text("最高 ${max.roundTo(decimals)} $unit", color = OnSurfaceVariant, fontSize = 11.sp)
    }
}
