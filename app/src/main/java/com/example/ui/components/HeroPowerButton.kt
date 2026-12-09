package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.model.ConnectionUiState

@Composable
fun HeroPowerButton(
    connectionState: ConnectionUiState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isConnected = connectionState is ConnectionUiState.Connected
    val isActiveBusy = connectionState is ConnectionUiState.Connecting ||
        connectionState is ConnectionUiState.BypassProbing

    val targetColor = when (connectionState) {
        is ConnectionUiState.Connected -> MaterialTheme.colorScheme.secondary
        is ConnectionUiState.Connecting, is ConnectionUiState.BypassProbing -> MaterialTheme.colorScheme.tertiary
        is ConnectionUiState.Disconnected, is ConnectionUiState.Error -> MaterialTheme.colorScheme.primary
    }

    val coreColor by animateColorAsState(
        targetValue = targetColor,
        animationSpec = tween(durationMillis = 360),
        label = "power_core_color"
    )

    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.93f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "power_press_scale"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "power_halo")
    val pulseRadius by infiniteTransition.animateFloat(
        initialValue = 0.72f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_radius"
    )
    val sweepRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sweep_rotation"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(216.dp)
            .scale(pressScale)
    ) {
        // GPU-friendly 2D Canvas radial halo & orbital ring (no API 31+ blurs for Android 6 60fps!)
        Canvas(modifier = Modifier.size(216.dp)) {
            val maxR = size.minDimension / 2f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = if (isConnected) 0.28f else 0.16f),
                        coreColor.copy(alpha = 0.04f),
                        Color.Transparent
                    )
                ),
                radius = maxR * pulseRadius
            )

            // Outer subtle guide track
            drawCircle(
                color = coreColor.copy(alpha = 0.18f),
                radius = maxR * 0.74f,
                style = Stroke(width = 2.5.dp.toPx())
            )

            // Animated connecting/probing orbital sweep
            if (isActiveBusy) {
                drawArc(
                    color = coreColor,
                    startAngle = sweepRotation,
                    sweepAngle = 110f,
                    useCenter = false,
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                )
            } else if (isConnected) {
                drawCircle(
                    color = coreColor.copy(alpha = 0.55f),
                    radius = maxR * 0.78f,
                    style = Stroke(width = 3.dp.toPx())
                )
            }
        }

        // Tactile circular ExpressVPN-style button
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(138.dp)
                .shadow(
                    elevation = if (isConnected) 16.dp else 10.dp,
                    shape = CircleShape,
                    ambientColor = coreColor,
                    spotColor = coreColor
                )
                .clip(CircleShape)
                .background(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            coreColor,
                            coreColor.copy(alpha = 0.86f)
                        )
                    )
                )
                .clickable(
                    interactionSource = interactionSource,
                    indication = androidx.compose.material3.ripple(color = Color.White),
                    onClick = onClick
                )
                .testTag("hero_power_button")
        ) {
            Icon(
                imageVector = if (isConnected) Icons.Rounded.Shield else Icons.Rounded.PowerSettingsNew,
                contentDescription = if (isConnected) "Disconnect VPN" else "Connect VPN",
                tint = Color.White,
                modifier = Modifier.size(54.dp)
            )
        }
    }
}
