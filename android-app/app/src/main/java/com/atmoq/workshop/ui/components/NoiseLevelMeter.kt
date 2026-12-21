package com.atmoq.workshop.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.atmoq.workshop.ui.theme.AtmoColors

@Composable
fun NoiseLevelMeter(
    noiseDb: Float,
    warnDb: Float,
    dangerDb: Float,
    modifier: Modifier = Modifier
) {
    val barCount = 10
    val normalized = ((noiseDb - 35f) / (105f - 35f)).coerceIn(0.05f, 1f)
    val animatedLevel by animateFloatAsState(
        targetValue = normalized,
        animationSpec = tween(durationMillis = 260),
        label = "noiseMeter"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(18.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        for (i in 0 until barCount) {
            val threshold = (i + 1) / barCount.toFloat()
            val active = animatedLevel >= threshold * 0.92f
            val barDb = 35f + threshold * 70f
            val activeColor = when {
                barDb >= dangerDb -> AtmoColors.HazardRed
                barDb >= warnDb -> AtmoColors.WarningOrange
                else -> AtmoColors.SafeGreen
            }
            val heightFraction = if (active) (0.45f + threshold * 0.55f) else 0.28f

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height((16 * heightFraction).dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(
                        if (active) activeColor
                        else Color(0xFF111114).copy(alpha = 0.08f)
                    )
            )
        }
    }
}
