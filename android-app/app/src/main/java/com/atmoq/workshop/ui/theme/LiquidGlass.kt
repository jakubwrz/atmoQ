package com.atmoq.workshop.ui.theme

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.atmoq.workshop.model.SafetyLevel
import org.intellij.lang.annotations.Language

/**
 * Captures the scrolling white UI layer so ONLY the floating bottom dock
 * samples, blurs, and subtly refracts live content passing underneath it.
 */
class AtmoBackdropState(
    val contentLayer: GraphicsLayer,
    val frameTick: State<Float>
)

val LocalAtmoBackdrop = compositionLocalOf<AtmoBackdropState?> { null }

private class CoordsRef(var value: LayoutCoordinates? = null)

/**
 * Flat Liquid Glass AGSL shader for the bottom dock:
 * - Completely flat, clean frosted interior (zero puffy 3D dome or dark inner cushion shadow)
 * - Subtle optical micro-refraction strictly along the thin 6dp outer edge bevel
 * - Clean vibrancy lift so colors scrolling underneath stay crisp, never muddy grey
 */
@Language("AGSL")
private const val FLAT_DOCK_LIQUID_GLASS_AGSL = """
uniform shader backdrop;
uniform float2 uSize;
uniform float uCornerRadius;
uniform float uBezelWidth;
uniform float uRefractionPx;
uniform float4 uTintColor;

float sdRoundBox(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r, r);
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0, 0.0))) - r;
}

half4 main(float2 fragCoord) {
    float2 halfSize = max(uSize * 0.5, float2(1.0, 1.0));
    float r = min(uCornerRadius, min(halfSize.x, halfSize.y));
    float2 p = fragCoord - halfSize;

    float d = sdRoundBox(p, halfSize, r);
    float shapeAlpha = 1.0 - smoothstep(-1.0, 0.5, d);
    if (shapeAlpha <= 0.001) {
        return half4(0.0);
    }

    float eps = 1.0;
    float dx = sdRoundBox(p + float2(eps, 0.0), halfSize, r) - sdRoundBox(p - float2(eps, 0.0), halfSize, r);
    float dy = sdRoundBox(p + float2(0.0, eps), halfSize, r) - sdRoundBox(p - float2(0.0, eps), halfSize, r);
    float2 g = float2(dx, dy);
    float gLen = length(g);
    float2 n2 = (gLen > 0.0001) ? (g / gLen) : float2(0.0, -1.0);

    // Thin, flat edge micro-refraction only within the outer ~6dp rim
    float distInward = max(-d, 0.0);
    float bezel = max(uBezelWidth, 1.5);
    float edgeT = clamp(1.0 - distInward / bezel, 0.0, 1.0);
    float curve = edgeT * edgeT;
    float2 offset = -n2 * curve * uRefractionPx;

    float2 minBound = float2(1.0, 1.0);
    float2 maxBound = max(uSize - float2(1.0, 1.0), minBound);

    // Delicate 3% RGB dispersion at the very rim
    float2 uvR = clamp(fragCoord + offset * 1.04, minBound, maxBound);
    float2 uvG = clamp(fragCoord + offset, minBound, maxBound);
    float2 uvB = clamp(fragCoord + offset * 0.96, minBound, maxBound);

    half4 sR = backdrop.eval(uvR);
    half4 sG = backdrop.eval(uvG);
    half4 sB = backdrop.eval(uvB);

    float3 col = float3(float(sR.r), float(sG.g), float(sB.b));

    // Vibrancy lift so blurred text/charts stay clean and bright on white
    float luma = dot(col, float3(0.2126, 0.7152, 0.0722));
    col = clamp(mix(float3(luma), col, 1.22) * 1.01, 0.0, 1.0);

    // Flat translucent white glass veil
    col = mix(col, uTintColor.rgb, uTintColor.a);

    // Hairline specular catchlight strictly on the outer 1.5px rim (no 3D dome!)
    float rimLine = smoothstep(1.8, 0.0, distInward) * 0.32;
    col = clamp(col + float3(rimLine), 0.0, 1.0);

    return half4(half3(col * shapeAlpha), half(shapeAlpha));
}
"""

@Composable
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun rememberFlatDockShaderOrNull(): RuntimeShader? {
    return remember {
        runCatching { RuntimeShader(FLAT_DOCK_LIQUID_GLASS_AGSL) }.getOrNull()
    }
}

/**
 * Pure, clean white canvas. No colored background shapes or gradients.
 */
@Composable
fun LiquidGlassBackdrop(
    @Suppress("UNUSED_PARAMETER") safetyLevel: SafetyLevel,
    modifier: Modifier = Modifier,
    content: @Composable (AtmoBackdropState) -> Unit
) {
    val contentLayer = rememberGraphicsLayer()

    // Lightweight draw-phase clock used strictly by the bottom dock Canvas so live scroll
    // refraction updates smoothly without recomposing any screen.
    val infiniteTransition = rememberInfiniteTransition(label = "dockSync")
    val tickState = infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "dockTick"
    )

    val backdropState = remember(contentLayer) {
        AtmoBackdropState(
            contentLayer = contentLayer,
            frameTick = tickState
        )
    }

    CompositionLocalProvider(LocalAtmoBackdrop provides backdropState) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.White)
        ) {
            content(backdropState)
        }
    }
}

/**
 * Clean, solid white, non-glass card for all main screen elements.
 */
@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    tintColor: Color? = null,
    padding: Dp = 18.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (onClick != null && isPressed) 0.982f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 460f),
        label = "cardScale"
    )

    val fillColor = if (tintColor != null) {
        // Opaque very pale semantic surface on white (zero transparency)
        Color(
            red = 1f * 0.93f + tintColor.red * 0.07f,
            green = 1f * 0.93f + tintColor.green * 0.07f,
            blue = 1f * 0.93f + tintColor.blue * 0.07f,
            alpha = 1f
        )
    } else {
        Color.White
    }

    val borderColor = if (tintColor != null) {
        tintColor.copy(alpha = 0.28f)
    } else {
        Color(0xFFECEEF3)
    }

    Column(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = 5.dp,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = 0.05f),
                spotColor = Color.Black.copy(alpha = 0.05f)
            )
            .clip(shape)
            .background(fillColor)
            .border(1.dp, borderColor, shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onClick
                    )
                } else {
                    Modifier
                }
            )
            .padding(padding),
        content = content
    )
}

data class GlassTabItem(
    val label: String,
    val icon: ImageVector
)

/**
 * The ONLY glass element in the app: a flat, clean Liquid Glass bottom dock
 * that frosts and subtly refracts the scrolling white cards, text, and charts underneath.
 */
@Composable
fun FloatingGlassTabBar(
    items: List<GlassTabItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val barShape = RoundedCornerShape(28.dp)
    val backdropState = LocalAtmoBackdrop.current
    val coordsRef = remember { CoordsRef() }
    val density = LocalDensity.current

    val cornerPx = with(density) { 28.dp.toPx() }
    val bezelPx = with(density) { 6.dp.toPx() }
    val refractPx = with(density) { 7.dp.toPx() }
    val blurPx = with(density) { 15.dp.toPx() }

    val dockShader = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        rememberFlatDockShaderOrNull()
    } else {
        null
    }

    val fallbackTick = remember { mutableFloatStateOf(0f) }
    val tickState = backdropState?.frameTick ?: fallbackTick

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 10.dp)
            .onGloballyPositioned { coordsRef.value = it }
            .shadow(
                elevation = 12.dp,
                shape = barShape,
                ambientColor = Color.Black.copy(alpha = 0.09f),
                spotColor = Color.Black.copy(alpha = 0.08f)
            )
            .clip(barShape)
    ) {
        // Live backdrop blur + flat edge micro-refraction
        Canvas(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    clip = true
                    shape = barShape
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && dockShader != null && size.width > 1f && size.height > 1f) {
                        dockShader.setFloatUniform("uSize", size.width, size.height)
                        dockShader.setFloatUniform("uCornerRadius", cornerPx)
                        dockShader.setFloatUniform("uBezelWidth", bezelPx)
                        dockShader.setFloatUniform("uRefractionPx", refractPx)
                        dockShader.setFloatUniform("uTintColor", 1f, 1f, 1f, 0.56f)

                        val shaderEffect = AndroidRenderEffect.createRuntimeShaderEffect(dockShader, "backdrop")
                        val blurEffect = AndroidRenderEffect.createBlurEffect(
                            blurPx,
                            blurPx,
                            Shader.TileMode.CLAMP
                        )
                        renderEffect = AndroidRenderEffect.createChainEffect(shaderEffect, blurEffect)
                            .asComposeRenderEffect()
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        renderEffect = AndroidRenderEffect.createBlurEffect(
                            blurPx,
                            blurPx,
                            Shader.TileMode.CLAMP
                        ).asComposeRenderEffect()
                    }
                }
        ) {
            val unusedTick = tickState.value
            if (unusedTick.isNaN()) return@Canvas

            drawRect(Color.White)

            val layer = backdropState?.contentLayer
            val pos = coordsRef.value?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero
            if (layer != null) {
                translate(left = -pos.x, top = -pos.y) {
                    drawLayer(layer)
                }
            }

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || dockShader == null) {
                drawRect(Color.White.copy(alpha = 0.68f))
            }
        }

        // Flat, subtle glass border + inner tab content
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    BorderStroke(
                        0.75.dp,
                        Color(0xFF0F172A).copy(alpha = 0.08f)
                    ),
                    barShape
                )
                .padding(5.dp)
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                val tabWidth = maxWidth / items.size
                val indicatorOffset by animateDpAsState(
                    targetValue = tabWidth * selectedIndex,
                    animationSpec = spring(
                        dampingRatio = 0.72f,
                        stiffness = Spring.StiffnessMediumLow
                    ),
                    label = "tabPillOffset"
                )

                // Flat translucent active tab pill inside the glass dock
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(tabWidth)
                        .fillMaxHeight()
                        .padding(1.5.dp)
                        .clip(RoundedCornerShape(23.dp))
                        .background(Color.White.copy(alpha = 0.78f))
                        .border(
                            0.75.dp,
                            Color(0xFF0F172A).copy(alpha = 0.06f),
                            RoundedCornerShape(23.dp)
                        )
                )

                Row(modifier = Modifier.fillMaxSize()) {
                    items.forEachIndexed { index, item ->
                        val selected = index == selectedIndex
                        val tint by animateColorAsState(
                            targetValue = if (selected) AtmoColors.Obsidian else AtmoColors.TextMuted,
                            animationSpec = tween(200),
                            label = "tabTint"
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(23.dp))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { onSelect(index) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = item.label,
                                tint = tint,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = tint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GlassSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0xFFF3F4F7))
            .padding(3.dp)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
        ) {
            val itemWidth = maxWidth / options.size
            val offset by animateDpAsState(
                targetValue = itemWidth * selectedIndex,
                animationSpec = spring(dampingRatio = 0.74f, stiffness = 380f),
                label = "segOffset"
            )
            Box(
                modifier = Modifier
                    .offset(x = offset)
                    .width(itemWidth)
                    .fillMaxHeight()
                    .shadow(2.dp, RoundedCornerShape(13.dp), ambientColor = Color.Black.copy(alpha = 0.06f))
                    .clip(RoundedCornerShape(13.dp))
                    .background(Color.White)
                    .border(0.5.dp, Color(0xFFE6E8EE), RoundedCornerShape(13.dp))
            )

            Row(modifier = Modifier.fillMaxSize()) {
                options.forEachIndexed { index, title ->
                    val selected = index == selectedIndex
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { onSelect(index) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) AtmoColors.Obsidian else AtmoColors.TextSecondary,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun GlassPrimaryButton(
    label: String,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(18.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.975f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 460f),
        label = "btnScale"
    )

    Row(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.45f
            }
            .clip(shape)
            .background(AtmoColors.Obsidian)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = Color.White
        )
    }
}

@Composable
fun GlassSecondaryButton(
    label: String,
    icon: ImageVector? = null,
    textColor: Color = AtmoColors.Obsidian,
    selected: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(16.dp)
    val bg = if (selected) AtmoColors.Obsidian else Color(0xFFF5F6F9)
    val fg = if (selected) Color.White else textColor

    Row(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(1.dp, Color(0xFFE8EAEF), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun GlassStatusPill(
    text: String,
    dotColor: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(Color(0xFFF6F7F9))
            .border(1.dp, Color(0xFFEAECEF), CircleShape)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = AtmoColors.TextPrimary,
            maxLines = 1
        )
    }
}

@Composable
fun GlassSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = AtmoColors.TextPrimary
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = AtmoColors.TextMuted
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = AtmoColors.SafeGreen,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = Color(0xFFE2E5EC),
                uncheckedBorderColor = Color.Transparent
            )
        )
    }
}

@Composable
fun GlassSliderRow(
    title: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    accentColor: Color = AtmoColors.Obsidian,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)? = null
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = AtmoColors.TextPrimary
            )
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = accentColor
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = accentColor,
                inactiveTrackColor = Color(0xFFE5E8EF)
            )
        )
    }
}
