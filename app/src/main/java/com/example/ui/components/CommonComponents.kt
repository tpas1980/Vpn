package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.VpnProtocol
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.OpenVpnViolet
import com.example.ui.theme.WarpOrange
import com.example.ui.theme.WireGuardTeal
import com.example.ui.theme.XrayBlue

@Composable
fun ProtocolPill(
    protocol: VpnProtocol,
    isPersian: Boolean,
    modifier: Modifier = Modifier
) {
    val accent = when (protocol) {
        VpnProtocol.XRAY -> XrayBlue
        VpnProtocol.WIREGUARD -> WireGuardTeal
        VpnProtocol.WARP -> WarpOrange
        VpnProtocol.OPENVPN -> OpenVpnViolet
    }
    Surface(
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        shape = RoundedCornerShape(999.dp),
        modifier = modifier
    ) {
        Text(
            text = if (isPersian) protocol.labelFa else protocol.labelEn,
            color = accent,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun LatencyBadge(
    latencyMs: Int?,
    modifier: Modifier = Modifier
) {
    val color = when {
        latencyMs == null -> MaterialTheme.colorScheme.onSurfaceVariant
        latencyMs < 150 -> MaterialTheme.colorScheme.secondary
        latencyMs < 350 -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
    Surface(
        color = color.copy(alpha = 0.12f),
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = if (latencyMs != null) "${latencyMs}ms" else "--",
                color = color,
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

fun formatBytesPerSec(bytesPerSec: Long): String {
    return when {
        bytesPerSec >= 1_048_576 -> String.format("%.1f MB/s", bytesPerSec / 1_048_576f)
        bytesPerSec >= 1024 -> String.format("%.0f KB/s", bytesPerSec / 1024f)
        else -> "$bytesPerSec B/s"
    }
}

fun formatTotalBytes(bytes: Long): String {
    return when {
        bytes >= 1_073_741_824 -> String.format("%.2f GB", bytes / 1_073_741_824f)
        bytes >= 1_048_576 -> String.format("%.1f MB", bytes / 1_048_576f)
        bytes >= 1024 -> String.format("%.0f KB", bytes / 1024f)
        else -> "$bytes B"
    }
}

fun formatDuration(sinceMs: Long, nowMs: Long): String {
    val sec = ((nowMs - sinceMs) / 1000L).coerceAtLeast(0L)
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) String.format("%02d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
}
