package com.atmoq.workshop.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.atmoq.workshop.model.AtmoQUiState
import com.atmoq.workshop.model.ConnectionState
import com.atmoq.workshop.model.SafetyLevel
import com.atmoq.workshop.model.estimateSafeNoiseExposure
import com.atmoq.workshop.ui.components.AirNoiseChart
import com.atmoq.workshop.ui.components.ChartMetric
import com.atmoq.workshop.ui.components.NoiseLevelMeter
import com.atmoq.workshop.ui.theme.AtmoColors
import com.atmoq.workshop.ui.theme.GlassSecondaryButton
import com.atmoq.workshop.ui.theme.GlassSegmentedControl
import com.atmoq.workshop.ui.theme.GlassStatusPill
import com.atmoq.workshop.ui.theme.LiquidGlassCard

@Composable
fun DashboardScreen(
    state: AtmoQUiState,
    onAcknowledgeHazard: () -> Unit,
    onSnoozeBuzzer: () -> Unit,
    modifier: Modifier = Modifier
) {
    val sample = state.telemetry
    val cfg = state.deviceConfig
    var selectedChartTab by rememberSaveable { mutableIntStateOf(0) }

    val animatedAqi by animateIntAsState(
        targetValue = sample.airQualityIndex,
        animationSpec = tween(420),
        label = "aqiLive"
    )
    val animatedDb by animateFloatAsState(
        targetValue = sample.noiseDb,
        animationSpec = tween(320),
        label = "dbLive"
    )

    val statusDot = when (state.connectionState) {
        ConnectionState.CONNECTED -> AtmoColors.SafeGreen
        ConnectionState.CONNECTING -> AtmoColors.WarningOrange
        ConnectionState.ERROR, ConnectionState.DISCONNECTED -> AtmoColors.HazardRed
    }

    val isHazard = sample.overallLevel.severityRank >= SafetyLevel.WARNING.severityRank

    val headline = when {
        sample.airLevel == SafetyLevel.DANGER && sample.noiseLevel == SafetyLevel.DANGER ->
            "Ventilate & Wear Ear Protection"
        sample.airLevel.severityRank >= 2 -> "Ventilate Workshop"
        sample.noiseLevel.severityRank >= 2 -> "Too Loud"
        sample.overallLevel == SafetyLevel.MODERATE -> "Moderate Activity"
        else -> "All Clear"
    }

    val subline = when {
        sample.airLevel.severityRank >= 2 && sample.noiseLevel.severityRank >= 2 ->
            "Air and noise exceed healthy norms"
        sample.airLevel.severityRank >= 2 ->
            "Fumes elevated (${sample.airQualityIndex} AQI) — open vents"
        sample.noiseLevel.severityRank >= 2 ->
            "Noise at ${String.format("%.0f", sample.noiseDb)} dB — put on hearing protection"
        else ->
            "Air quality and sound are within healthy norms"
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Minimal Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = cfg.deviceName,
                    style = MaterialTheme.typography.headlineLarge,
                    color = AtmoColors.TextPrimary
                )
                GlassStatusPill(
                    text = state.connectionState.label,
                    dotColor = statusDot
                )
            }
        }

        // Conditional Hazard Banner
        item {
            AnimatedVisibility(
                visible = isHazard && !state.activeHazardAcknowledged,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                val hazardColor = AtmoColors.accentFor(sample.overallLevel)
                LiquidGlassCard(tintColor = hazardColor) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = hazardColor,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Healthy Norms Exceeded",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = AtmoColors.TextPrimary
                            )
                            Text(
                                text = if (sample.buzzerActive) "Piezo buzzer sounding · Phone alerted"
                                else "Phone alert triggered",
                                style = MaterialTheme.typography.labelSmall,
                                color = AtmoColors.TextSecondary
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GlassSecondaryButton(
                            label = "Silence Buzzer 5m",
                            icon = Icons.Rounded.NotificationsOff,
                            onClick = onSnoozeBuzzer,
                            modifier = Modifier.weight(1f)
                        )
                        GlassSecondaryButton(
                            label = "Dismiss",
                            onClick = onAcknowledgeHazard,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Single At-a-Glance Hero Card (Solid White Non-Glass)
        item {
            val overallAccent = AtmoColors.accentFor(sample.overallLevel)
            LiquidGlassCard(
                tintColor = if (sample.overallLevel.severityRank >= 2) overallAccent else null
            ) {
                Text(
                    text = headline,
                    style = MaterialTheme.typography.headlineMedium,
                    color = if (sample.overallLevel.severityRank >= 2) overallAccent else AtmoColors.TextPrimary
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subline,
                    style = MaterialTheme.typography.bodyMedium,
                    color = AtmoColors.TextSecondary
                )

                Spacer(Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Air Quality Solid Tile
                    val airAccent = AtmoColors.accentFor(sample.airLevel)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color(0xFFF8F9FB))
                            .border(1.dp, Color(0xFFECEEF3), RoundedCornerShape(18.dp))
                            .padding(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Air Quality",
                                style = MaterialTheme.typography.labelMedium,
                                color = AtmoColors.TextSecondary
                            )
                            Text(
                                text = sample.airLevel.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = airAccent
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                text = "$animatedAqi",
                                style = MaterialTheme.typography.displayLarge,
                                color = AtmoColors.TextPrimary
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "AQI",
                                style = MaterialTheme.typography.labelMedium,
                                color = AtmoColors.TextMuted,
                                modifier = Modifier.padding(bottom = 7.dp)
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (sample.warmingUp) "Warming up (${sample.warmupSecRemaining}s)"
                            else "${String.format("%.1f", sample.vocPpm)} ppm · Norm < ${cfg.airDangerAqi}",
                            style = MaterialTheme.typography.labelSmall,
                            color = AtmoColors.TextMuted
                        )
                    }

                    // Noise Solid Tile
                    val noiseAccent = AtmoColors.accentFor(sample.noiseLevel)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color(0xFFF8F9FB))
                            .border(1.dp, Color(0xFFECEEF3), RoundedCornerShape(18.dp))
                            .padding(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Noise",
                                style = MaterialTheme.typography.labelMedium,
                                color = AtmoColors.TextSecondary
                            )
                            Text(
                                text = sample.noiseLevel.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = noiseAccent
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                text = String.format("%.0f", animatedDb),
                                style = MaterialTheme.typography.displayLarge,
                                color = AtmoColors.TextPrimary
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "dB",
                                style = MaterialTheme.typography.labelMedium,
                                color = AtmoColors.TextMuted,
                                modifier = Modifier.padding(bottom = 7.dp)
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        NoiseLevelMeter(
                            noiseDb = sample.noiseDb,
                            warnDb = cfg.noiseWarningDb,
                            dangerDb = cfg.noiseDangerDb
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = estimateSafeNoiseExposure(sample.noiseDb),
                            style = MaterialTheme.typography.labelSmall,
                            color = AtmoColors.TextMuted
                        )
                    }
                }
            }
        }

        // Single Clean Live Graph Card
        item {
            LiquidGlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Live Trend",
                        style = MaterialTheme.typography.titleLarge,
                        color = AtmoColors.TextPrimary
                    )
                    Box(modifier = Modifier.width(150.dp)) {
                        GlassSegmentedControl(
                            options = listOf("Air", "Noise"),
                            selectedIndex = selectedChartTab,
                            onSelect = { selectedChartTab = it }
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                AirNoiseChart(
                    points = state.history,
                    metric = if (selectedChartTab == 0) ChartMetric.AIR else ChartMetric.NOISE,
                    airDangerAqi = cfg.airDangerAqi,
                    noiseDangerDb = cfg.noiseDangerDb,
                    chartHeight = 160.dp
                )
            }
        }
    }
}
