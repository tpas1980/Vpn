package com.example.data.model

enum class VpnProtocol(val labelEn: String, val labelFa: String) {
    XRAY("Xray", "ایکس‌ری"),
    WIREGUARD("WireGuard", "وایرگارد"),
    WARP("WARP+", "وارپ"),
    OPENVPN("OpenVPN", "اوپن‌وی‌پی‌ان")
}

enum class BypassTier(val stepOrder: Int) {
    DIRECT(0),
    CLEAN_ENDPOINT_PORT_HOP(1),
    OBFUSCATED_HANDSHAKE(2),
    WG_OVER_XRAY(3),
    PROTOCOL_FALLBACK(4)
}

enum class DnsPreset(
    val labelEn: String,
    val labelFa: String,
    val primary: String,
    val secondary: String,
    val isDoH: Boolean = false,
    val dohUrl: String? = null
) {
    CLOUDFLARE("Cloudflare (1.1.1.1)", "کلودفلر (1.1.1.1)", "1.1.1.1", "1.0.0.1"),
    CLOUDFLARE_DOH("Cloudflare DoH", "کلودفلر امن (DoH)", "1.1.1.1", "1.0.0.1", true, "https://cloudflare-dns.com/dns-query"),
    GOOGLE("Google DNS", "دی‌ان‌اس گوگل", "8.8.8.8", "8.8.4.4"),
    QUAD9("Quad9 Security", "کوآد۹ امن", "9.9.9.9", "149.112.112.112"),
    CUSTOM("Custom DNS", "دی‌ان‌اس دلخواه", "1.1.1.1", "8.8.8.8")
}

enum class SplitTunnelMode {
    DISABLED,
    BYPASS_SELECTED,
    ONLY_SELECTED
}

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

enum class AppLanguage(val code: String) {
    PERSIAN("fa"),
    ENGLISH("en")
}
