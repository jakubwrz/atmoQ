package com.atmoq.workshop.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.atmoq.workshop.model.AtmoQUiState
import com.atmoq.workshop.model.HistoryRange
import com.atmoq.workshop.ui.components.AirNoiseChart
import com.atmoq.workshop.ui.components.ChartMetric
import com.atmoq.workshop.ui.theme.AtmoColors
import com.atmoq.workshop.ui.theme.GlassSegmentedControl
import com.atmoq.workshop.ui.theme.LiquidGlassCard
import kotlin.math.roundToInt

@Composable
fun GraphsScreen(
    state: AtmoQUiState,
    onSelectRange: (HistoryRange) -> Unit,
    modifier: Modifier = Modifier
) {
    val cfg = state.deviceConfig
    val points = state.history
    val ranges = HistoryRange.entries

    val airAvg = if (points.isNotEmpty()) points.map { it.airQualityIndex }.average().roundToInt()
    else state.telemetry.airQualityIndex
    val airPeak = points.maxOfOrNull { it.airQualityIndex } ?: state.telemetry.airQualityIndex

    val noiseAvg = if (points.isNotEmpty()) points.map { it.noiseDb.toDouble() }.average().toFloat()
    else state.telemetry.noiseDb
    val noisePeak = points.maxOfOrNull { it.noiseDb } ?: state.telemetry.noiseDb

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                text = "History",
                style = MaterialTheme.typography.headlineLarge,
                color = AtmoColors.TextPrimary
            )
            Spacer(Modifier.height(10.dp))
            GlassSegmentedControl(
                options = ranges.map { it.label },
                selectedIndex = ranges.indexOf(state.selectedRange).coerceAtLeast(0),
                onSelect = { idx -> onSelectRange(ranges[idx]) }
            )
        }

        item {
            LiquidGlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Air Quality",
                            style = MaterialTheme.typography.titleLarge,
                            color = AtmoColors.TextPrimary
                        )
                        Text(
                            text = "Avg $airAvg · Peak $airPeak AQI",
                            style = MaterialTheme.typography.labelSmall,
                            color = AtmoColors.TextMuted
                        )
                    }
                    Text(
                        text = "${state.telemetry.airQualityIndex} AQI",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = AtmoColors.SafeGreen
                    )
                }
                Spacer(Modifier.height(10.dp))
                AirNoiseChart(
                    points = points,
                    metric = ChartMetric.AIR,
                    airDangerAqi = cfg.airDangerAqi,
                    noiseDangerDb = cfg.noiseDangerDb,
                    chartHeight = 175.dp
                )
            }
        }

        item {
            LiquidGlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Noise Level",
                            style = MaterialTheme.typography.titleLarge,
                            color = AtmoColors.TextPrimary
                        )
                        Text(
                            text = "Avg ${String.format("%.1f", noiseAvg)} · Peak ${String.format("%.1f", noisePeak)} dB",
                            style = MaterialTheme.typography.labelSmall,
                            color = AtmoColors.TextMuted
                        )
                    }
                    Text(
                        text = "${String.format("%.1f", state.telemetry.noiseDb)} dB",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = AtmoColors.ModerateBlue
                    )
                }
                Spacer(Modifier.height(10.dp))
                AirNoiseChart(
                    points = points,
                    metric = ChartMetric.NOISE,
                    airDangerAqi = cfg.airDangerAqi,
                    noiseDangerDb = cfg.noiseDangerDb,
                    chartHeight = 175.dp
                )
            }
        }
    }
}
