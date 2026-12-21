package com.atmoq.workshop.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.atmoq.workshop.model.HistoryPoint
import com.atmoq.workshop.ui.theme.AtmoColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

enum class ChartMetric {
    AIR,
    NOISE
}

@Composable
fun AirNoiseChart(
    points: List<HistoryPoint>,
    metric: ChartMetric,
    airDangerAqi: Int,
    noiseDangerDb: Float,
    modifier: Modifier = Modifier,
    chartHeight: Dp = 156.dp
) {
    var selectedIndex by remember(points.size, metric) { mutableStateOf<Int?>(null) }
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    val lineColor = if (metric == ChartMetric.AIR) AtmoColors.SafeGreen else AtmoColors.ModerateBlue
    val activePoint = selectedIndex?.let { idx -> points.getOrNull(idx) }

    Column(modifier = modifier.fillMaxWidth()) {
        if (activePoint != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF0F172A).copy(alpha = 0.05f))
                    .border(0.75.dp, Color(0xFF0F172A).copy(alpha = 0.08f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = timeFormatter.format(Date(activePoint.timestampMs)),
                    style = MaterialTheme.typography.labelSmall,
                    color = AtmoColors.TextSecondary
                )
                Text(
                    text = if (metric == ChartMetric.AIR) {
                        "${activePoint.airQualityIndex} AQI · ${String.format("%.1f", activePoint.vocPpm)} ppm"
                    } else {
                        "${String.format("%.1f", activePoint.noiseDb)} dB SPL"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = AtmoColors.Obsidian
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (metric == ChartMetric.AIR) {
                        "Healthy norm < $airDangerAqi AQI"
                    } else {
                        "Healthy norm < ${noiseDangerDb.toInt()} dB"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = AtmoColors.TextMuted
                )
                Text(
                    text = "Drag to inspect",
                    style = MaterialTheme.typography.labelSmall,
                    color = AtmoColors.TextMuted
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(chartHeight)
        ) {
            if (points.size < 2) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Waiting for sensor samples…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AtmoColors.TextMuted
                    )
                }
            } else {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(points) {
                            detectTapGestures { offset ->
                                val idx = ((offset.x / size.width) * (points.size - 1))
                                    .roundToInt()
                                    .coerceIn(0, points.lastIndex)
                                selectedIndex = if (selectedIndex == idx) null else idx
                            }
                        }
                        .pointerInput(points) {
                            detectHorizontalDragGestures(
                                onDragEnd = { selectedIndex = null },
                                onDragCancel = { selectedIndex = null }
                            ) { change, _ ->
                                val idx = ((change.position.x / size.width) * (points.size - 1))
                                    .roundToInt()
                                    .coerceIn(0, points.lastIndex)
                                selectedIndex = idx
                            }
                        }
                ) {
                    val w = size.width
                    val h = size.height
                    val topPad = 10.dp.toPx()
                    val bottomPad = 10.dp.toPx()
                    val plotH = (h - topPad - bottomPad).coerceAtLeast(10f)

                    // Hairline studio grid
                    for (step in 0..2) {
                        val y = topPad + (plotH * step / 2f)
                        drawLine(
                            color = Color(0xFF111114).copy(alpha = 0.06f),
                            start = Offset(0f, y),
                            end = Offset(w, y),
                            strokeWidth = 1.dp.toPx()
                        )
                    }

                    val airMax = maxOf(
                        airDangerAqi * 1.2f,
                        points.maxOf { it.airQualityIndex }.toFloat() * 1.12f,
                        100f
                    )
                    val noiseMin = 30f
                    val noiseMax = maxOf(
                        noiseDangerDb + 12f,
                        points.maxOf { it.noiseDb } + 6f,
                        100f
                    )

                    fun valueY(pt: HistoryPoint): Float {
                        val norm = if (metric == ChartMetric.AIR) {
                            (pt.airQualityIndex / airMax).coerceIn(0f, 1f)
                        } else {
                            ((pt.noiseDb - noiseMin) / (noiseMax - noiseMin)).coerceIn(0f, 1f)
                        }
                        return topPad + plotH * (1f - norm)
                    }

                    val normY = if (metric == ChartMetric.AIR) {
                        topPad + plotH * (1f - (airDangerAqi / airMax).coerceIn(0f, 1f))
                    } else {
                        topPad + plotH * (1f - ((noiseDangerDb - noiseMin) / (noiseMax - noiseMin)).coerceIn(0f, 1f))
                    }

                    // Soft hazard zone band above healthy norm
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(AtmoColors.HazardRed.copy(alpha = 0.08f), Color.Transparent),
                            startY = 0f,
                            endY = normY.coerceAtLeast(topPad)
                        ),
                        size = Size(w, normY.coerceAtLeast(topPad))
                    )

                    // Dashed healthy norm line
                    drawLine(
                        color = AtmoColors.WarningOrange.copy(alpha = 0.72f),
                        start = Offset(0f, normY),
                        end = Offset(w, normY),
                        strokeWidth = 1.25.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                    )

                    val stepX = w / (points.size - 1).coerceAtLeast(1)
                    val coords = points.mapIndexed { i, pt -> Offset(i * stepX, valueY(pt)) }

                    val strokePath = Path().apply {
                        moveTo(coords.first().x, coords.first().y)
                        for (i in 0 until coords.lastIndex) {
                            val p0 = coords[i]
                            val p1 = coords[i + 1]
                            val cx = (p0.x + p1.x) / 2f
                            cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
                        }
                    }

                    val fillPath = Path().apply {
                        addPath(strokePath)
                        lineTo(coords.last().x, h - bottomPad)
                        lineTo(coords.first().x, h - bottomPad)
                        close()
                    }

                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(lineColor.copy(alpha = 0.20f), lineColor.copy(alpha = 0.01f))
                        )
                    )
                    drawPath(
                        path = strokePath,
                        color = lineColor,
                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )

                    selectedIndex?.let { idx ->
                        if (idx in coords.indices) {
                            val pt = coords[idx]
                            drawLine(
                                color = AtmoColors.Obsidian.copy(alpha = 0.28f),
                                start = Offset(pt.x, 0f),
                                end = Offset(pt.x, h),
                                strokeWidth = 1.dp.toPx()
                            )
                            drawCircle(Color.White, 6.dp.toPx(), pt)
                            drawCircle(lineColor, 4.dp.toPx(), pt)
                        }
                    }
                }
            }
        }
    }
}
