package com.example.vpn

import android.net.Uri
import android.util.Base64
import com.example.data.local.ServerProfileEntity
import com.example.data.model.DnsPreset
import com.example.data.model.VpnProtocol
import com.example.data.model.WarpAccountState
import com.tim.openvpn.OpenVPNConfig
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

data class ParsedWireGuardExtras(
    val cleanConfText: String,
    val endpointHost: String,
    val endpointPort: Int,
    val reservedBytes: List<Int>? = null,
    val mtu: Int = 1420
)

object ConfigParser {

    fun parseBulkInput(
        rawText: String,
        isFreeFeed: Boolean = false,
        subscriptionId: Long? = null
    ): List<ServerProfileEntity> {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return emptyList()

        // Detect full WireGuard INI config
        if (trimmed.contains("[Interface]", ignoreCase = true) && trimmed.contains("[Peer]", ignoreCase = true)) {
            parseWireGuardConf(trimmed)?.let { return listOf(it) }
        }

        // Detect full OpenVPN config
        if (trimmed.contains("remote ", ignoreCase = true) &&
            (trimmed.contains("dev tun", ignoreCase = true) || trimmed.contains("<ca>", ignoreCase = true))
        ) {
            parseOpenVpnProfile(trimmed)?.let { return listOf(it) }
        }

        // Detect single raw Xray JSON config
        if (trimmed.startsWith("{") && trimmed.contains("outbounds")) {
            val hostPort = extractHostPortFromXrayJson(trimmed)
            return listOf(
                ServerProfileEntity(
                    name = "Xray JSON (${hostPort.first})",
                    protocol = VpnProtocol.XRAY,
                    host = hostPort.first,
                    port = hostPort.second,
                    rawConfig = trimmed,
                    transportLabel = "JSON",
                    isFreeNode = isFreeFeed,
                    subscriptionId = subscriptionId
                )
            )
        }

        // Decode Base64 subscription payload if applicable
        val decodedText = if (!trimmed.contains("://")) {
            decodeBase64Safe(trimmed) ?: trimmed
        } else {
            trimmed
        }

        val lines = decodedText.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }

        val results = mutableListOf<ServerProfileEntity>()
        for (line in lines) {
            parseSingleShareUri(line, isFreeFeed, subscriptionId)?.let { results.add(it) }
        }
        return results.distinctBy { "${it.protocol}:${it.host}:${it.port}:${it.rawConfig.take(80)}" }
    }

    fun parseSingleShareUri(
        uriString: String,
        isFreeFeed: Boolean = false,
        subscriptionId: Long? = null
    ): ServerProfileEntity? {
        val clean = uriString.trim()
        return when {
            clean.startsWith("vless://", ignoreCase = true) -> parseVlessUri(clean, isFreeFeed, subscriptionId)
            clean.startsWith("vmess://", ignoreCase = true) -> parseVmessUri(clean, isFreeFeed, subscriptionId)
            clean.startsWith("trojan://", ignoreCase = true) -> parseTrojanUri(clean, isFreeFeed, subscriptionId)
            clean.startsWith("ss://", ignoreCase = true) -> parseShadowsocksUri(clean, isFreeFeed, subscriptionId)
            clean.startsWith("wireguard://", ignoreCase = true) -> parseWireGuardUri(clean)
            else -> null
        }
    }

    private fun parseVlessUri(uri: String, isFree: Boolean, subId: Long?): ServerProfileEntity? {
        return runCatching {
            val parsed = Uri.parse(uri)
            val host = parsed.host ?: return null
            val port = parsed.port.takeIf { it > 0 } ?: 443
            val remark = decodeUrl(parsed.fragment ?: "").ifBlank { "$host:$port" }
            val netType = (parsed.getQueryParameter("type") ?: "tcp").uppercase()
            val sec = (parsed.getQueryParameter("security") ?: "none").uppercase()
            ServerProfileEntity(
                name = remark,
                protocol = VpnProtocol.XRAY,
                host = host,
                port = port,
                rawConfig = uri,
                transportLabel = "VLESS • $netType/$sec",
                countryCode = guessCountryCode(remark),
                isFreeNode = isFree,
                subscriptionId = subId
            )
        }.getOrNull()
    }

    private fun parseVmessUri(uri: String, isFree: Boolean, subId: Long?): ServerProfileEntity? {
        return runCatching {
            val payload = decodeBase64Safe(uri.removePrefix("vmess://")) ?: return null
            val json = JSONObject(payload)
            val host = json.optString("add")
            if (host.isBlank()) return null
            val port = json.optInt("port", 443)
            val remark = json.optString("ps").ifBlank { "$host:$port" }
            val net = json.optString("net", "tcp").uppercase()
            val tls = json.optString("tls", "").ifBlank { "none" }.uppercase()
            ServerProfileEntity(
                name = remark,
                protocol = VpnProtocol.XRAY,
                host = host,
                port = port,
                rawConfig = uri,
                transportLabel = "VMess • $net/$tls",
                countryCode = guessCountryCode(remark),
                isFreeNode = isFree,
                subscriptionId = subId
            )
        }.getOrNull()
    }

    private fun parseTrojanUri(uri: String, isFree: Boolean, subId: Long?): ServerProfileEntity? {
        return runCatching {
            val parsed = Uri.parse(uri)
            val host = parsed.host ?: return null
            val port = parsed.port.takeIf { it > 0 } ?: 443
            val remark = decodeUrl(parsed.fragment ?: "").ifBlank { "$host:$port" }
            val netType = (parsed.getQueryParameter("type") ?: "tcp").uppercase()
            ServerProfileEntity(
                name = remark,
                protocol = VpnProtocol.XRAY,
                host = host,
                port = port,
                rawConfig = uri,
                transportLabel = "Trojan • $netType/TLS",
                countryCode = guessCountryCode(remark),
                isFreeNode = isFree,
                subscriptionId = subId
            )
        }.getOrNull()
    }

    private fun parseShadowsocksUri(uri: String, isFree: Boolean, subId: Long?): ServerProfileEntity? {
        return runCatching {
            val withoutScheme = uri.removePrefix("ss://")
            val remark = decodeUrl(withoutScheme.substringAfter("#", "")).ifBlank { "Shadowsocks" }
            val body = withoutScheme.substringBefore("#")
            val hostPortPart = if (body.contains("@")) {
                body.substringAfter("@")
            } else {
                val decoded = decodeBase64Safe(body) ?: return null
                decoded.substringAfter("@")
            }
            val cleanHostPort = hostPortPart.substringBefore("?").substringBefore("/")
            val lastColon = cleanHostPort.lastIndexOf(':')
            if (lastColon <= 0) return null
            val host = cleanHostPort.substring(0, lastColon).removeSurrounding("[", "]")
            val port = cleanHostPort.substring(lastColon + 1).toIntOrNull() ?: return null
            ServerProfileEntity(
                name = if (remark == "Shadowsocks") "$host:$port" else remark,
                protocol = VpnProtocol.XRAY,
                host = host,
                port = port,
                rawConfig = uri,
                transportLabel = "Shadowsocks",
                countryCode = guessCountryCode(remark),
                isFreeNode = isFree,
                subscriptionId = subId
            )
        }.getOrNull()
    }

    fun parseWireGuardConf(confText: String, nameOverride: String? = null): ServerProfileEntity? {
        return runCatching {
            var endpoint = ""
            var hasPrivateKey = false
            var hasPublicKey = false
            for (rawLine in confText.lines()) {
                val line = rawLine.trim()
                if (line.startsWith("#") || !line.contains("=")) continue
                val key = line.substringBefore("=").trim().lowercase()
                val value = line.substringAfter("=").trim()
                when (key) {
                    "privatekey" -> hasPrivateKey = value.isNotBlank()
                    "publickey" -> hasPublicKey = value.isNotBlank()
                    "endpoint" -> endpoint = value
                }
            }
            if (!hasPrivateKey || !hasPublicKey || endpoint.isBlank()) return null
            val (host, port) = splitHostPort(endpoint, 51820)
            ServerProfileEntity(
                name = nameOverride ?: "WireGuard ($host)",
                protocol = VpnProtocol.WIREGUARD,
                host = host,
                port = port,
                rawConfig = confText.trim(),
                transportLabel = "WireGuard UDP"
            )
        }.getOrNull()
    }

    private fun parseWireGuardUri(uri: String): ServerProfileEntity? {
        return runCatching {
            val parsed = Uri.parse(uri)
            val host = parsed.host ?: return null
            val port = parsed.port.takeIf { it > 0 } ?: 51820
            val privKey = decodeUrl(parsed.userInfo ?: "")
            val pubKey = parsed.getQueryParameter("publickey") ?: return null
            val addr = parsed.getQueryParameter("address") ?: "10.0.0.2/32"
            val mtu = parsed.getQueryParameter("mtu") ?: "1420"
            val reserved = parsed.getQueryParameter("reserved")
            val remark = decodeUrl(parsed.fragment ?: "").ifBlank { "WireGuard ($host)" }
            val conf = buildString {
                appendLine("[Interface]")
                appendLine("PrivateKey = $privKey")
                appendLine("Address = $addr")
                appendLine("MTU = $mtu")
                appendLine()
                appendLine("[Peer]")
                appendLine("PublicKey = $pubKey")
                appendLine("Endpoint = $host:$port")
                appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
                appendLine("PersistentKeepalive = 25")
                if (!reserved.isNullOrBlank()) {
                    appendLine("# Reserved = $reserved")
                }
            }
            ServerProfileEntity(
                name = remark,
                protocol = VpnProtocol.WIREGUARD,
                host = host,
                port = port,
                rawConfig = conf,
                transportLabel = "WireGuard URI"
            )
        }.getOrNull()
    }

    fun parseOpenVpnProfile(ovpnText: String, nameOverride: String? = null): ServerProfileEntity? {
        return runCatching {
            var host = ""
            var port = 1194
            var proto = "udp"
            for (line in ovpnText.lines()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) continue
                val parts = trimmed.split(Regex("\\s+"))
                when (parts[0].lowercase()) {
                    "remote" -> {
                        if (parts.size >= 2) host = parts[1]
                        if (parts.size >= 3) port = parts[2].toIntOrNull() ?: 1194
                    }
                    "proto" -> {
                        if (parts.size >= 2) proto = parts[1].lowercase()
                    }
                }
            }
            if (host.isBlank()) return null
            val protoTag = if (proto.contains("tcp")) "TCP" else "UDP"
            ServerProfileEntity(
                name = nameOverride ?: "OpenVPN ($host)",
                protocol = VpnProtocol.OPENVPN,
                host = host,
                port = port,
                rawConfig = ovpnText.trim(),
                transportLabel = "OpenVPN $protoTag"
            )
        }.getOrNull()
    }

    fun toOpenVpnSdkConfig(profile: ServerProfileEntity): OpenVPNConfig {
        val text = profile.rawConfig
        var host = profile.host
        var port = profile.port
        var proto = "udp"
        var cipher: String? = null
        var auth: String? = null

        for (line in text.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) continue
            val parts = trimmed.split(Regex("\\s+"))
            when (parts[0].lowercase()) {
                "remote" -> {
                    if (parts.size >= 2) host = parts[1]
                    if (parts.size >= 3) port = parts[2].toIntOrNull() ?: port
                }
                "proto" -> if (parts.size >= 2) proto = if (parts[1].contains("tcp", true)) "tcp" else "udp"
                "cipher" -> if (parts.size >= 2) cipher = parts[1]
                "auth" -> if (parts.size >= 2) auth = parts[1]
            }
        }

        return OpenVPNConfig(
            name = profile.name,
            host = host,
            port = port,
            type = proto,
            cipher = cipher ?: "AES-256-GCM",
            auth = auth ?: "SHA256",
            ca = extractXmlBlock(text, "ca"),
            key = extractXmlBlock(text, "key"),
            cert = extractXmlBlock(text, "cert"),
            tlsCrypt = extractXmlBlock(text, "tls-crypt") ?: extractXmlBlock(text, "tls-auth")
        )
    }

    fun buildWireGuardConfWithOverrides(
        baseConf: String,
        endpointOverride: String? = null,
        dnsPrimary: String,
        dnsSecondary: String,
        mtuOverride: Int? = null,
        keepaliveSeconds: Int? = null
    ): ParsedWireGuardExtras {
        val cleanLines = mutableListOf<String>()
        var endpointHost = ""
        var endpointPort = 51820
        var mtu = mtuOverride ?: 1420

        var inInterface = false
        var hasDnsLine = false
        var hasMtuLine = false
        var hasKeepalive = false

        for (rawLine in baseConf.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line.equals("[Interface]", ignoreCase = true)) {
                inInterface = true
                cleanLines.add("[Interface]")
                continue
            }
            if (line.equals("[Peer]", ignoreCase = true)) {
                if (inInterface) {
                    if (!hasDnsLine) cleanLines.add("DNS = $dnsPrimary, $dnsSecondary")
                    if (!hasMtuLine) cleanLines.add("MTU = $mtu")
                }
                inInterface = false
                cleanLines.add("[Peer]")
                continue
            }
            val key = line.substringBefore("=").trim().lowercase()
            val value = line.substringAfter("=").trim()
            when (key) {
                "dns" -> {
                    hasDnsLine = true
                    cleanLines.add("DNS = $dnsPrimary, $dnsSecondary")
                }
                "mtu" -> {
                    hasMtuLine = true
                    mtu = mtuOverride ?: value.toIntOrNull() ?: 1420
                    cleanLines.add("MTU = $mtu")
                }
                "endpoint" -> {
                    val chosen = endpointOverride ?: value
                    val hp = splitHostPort(chosen, 51820)
                    endpointHost = hp.first
                    endpointPort = hp.second
                    cleanLines.add("Endpoint = $endpointHost:$endpointPort")
                }
                "persistentkeepalive" -> {
                    hasKeepalive = true
                    val ka = keepaliveSeconds ?: value.toIntOrNull() ?: 25
                    cleanLines.add("PersistentKeepalive = $ka")
                }
                // Strip AmneziaWG-only keys before passing to standard WireGuard GoBackend
                "jc", "jmin", "jmax", "s1", "s2", "h1", "h2", "h3", "h4" -> Unit
                else -> cleanLines.add(line)
            }
        }
        if (!hasKeepalive && keepaliveSeconds != null) {
            cleanLines.add("PersistentKeepalive = $keepaliveSeconds")
        }
        return ParsedWireGuardExtras(
            cleanConfText = cleanLines.joinToString("\n"),
            endpointHost = endpointHost,
            endpointPort = endpointPort,
            mtu = mtu
        )
    }

    fun buildWarpWireGuardConf(warp: WarpAccountState, endpointOverride: String? = null): String {
        val ep = endpointOverride ?: warp.endpoint
        return buildString {
            appendLine("[Interface]")
            appendLine("PrivateKey = ${warp.privateKey}")
            appendLine("Address = ${warp.addressV4}, ${warp.addressV6}")
            appendLine("DNS = 1.1.1.1, 1.0.0.1")
            appendLine("MTU = 1280")
            appendLine()
            appendLine("[Peer]")
            appendLine("PublicKey = ${warp.peerPublicKey}")
            appendLine("Endpoint = $ep")
            appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
            appendLine("PersistentKeepalive = 15")
        }
    }

    fun buildXrayConfigJson(
        profile: ServerProfileEntity,
        dnsPreset: DnsPreset,
        customDnsPrimary: String,
        customDnsSecondary: String,
        tunMode: Boolean = true,
        localSocksPort: Int = 10808,
        warpOverlay: WarpAccountState? = null
    ): String {
        val trimmed = profile.rawConfig.trim()
        if (trimmed.startsWith("{") && trimmed.contains("outbounds") && warpOverlay == null) {
            val obj = JSONObject(trimmed)
            injectTunInboundIfNeeded(obj, tunMode, localSocksPort)
            return obj.toString()
        }

        val primaryOutbound = parseUriToXrayOutbound(trimmed, tag = if (warpOverlay != null) "xray-relay" else "proxy")
            ?: throw IllegalArgumentException("Unsupported Xray share link")

        val outbounds = JSONArray()
        if (warpOverlay != null && warpOverlay.isRegistered) {
            val wgOutbound = buildXrayWireGuardOutbound(
                warp = warpOverlay,
                dialerProxyTag = "xray-relay"
            )
            outbounds.put(wgOutbound)
            outbounds.put(primaryOutbound)
        } else {
            outbounds.put(primaryOutbound)
        }
        outbounds.put(JSONObject().put("protocol", "freedom").put("tag", "direct"))
        outbounds.put(JSONObject().put("protocol", "blackhole").put("tag", "block"))

        val dnsServers = JSONArray().apply {
            when (dnsPreset) {
                DnsPreset.CLOUDFLARE_DOH -> put("https://cloudflare-dns.com/dns-query")
                DnsPreset.CUSTOM -> {
                    put(customDnsPrimary.ifBlank { "1.1.1.1" })
                    if (customDnsSecondary.isNotBlank()) put(customDnsSecondary)
                }
                else -> {
                    put(dnsPreset.primary)
                    put(dnsPreset.secondary)
                }
            }
        }

        val root = JSONObject()
        root.put("log", JSONObject().put("loglevel", "warning"))
        root.put("dns", JSONObject().put("servers", dnsServers))

        val inbounds = JSONArray()
        if (tunMode) {
            inbounds.put(
                JSONObject()
                    .put("tag", "tun")
                    .put("port", 0)
                    .put("protocol", "dokodemo-door")
                    .put(
                        "settings",
                        JSONObject()
                            .put("network", "tcp,udp")
                            .put("followRedirect", true)
                    )
                    .put(
                        "sniffing",
                        JSONObject()
                            .put("enabled", true)
                            .put("destOverride", JSONArray().put("http").put("tls").put("quic"))
                    )
            )
        }
        inbounds.put(
            JSONObject()
                .put("tag", "socks-in")
                .put("listen", "127.0.0.1")
                .put("port", localSocksPort)
                .put("protocol", "socks")
                .put("settings", JSONObject().put("auth", "noauth").put("udp", true))
                .put(
                    "sniffing",
                    JSONObject()
                        .put("enabled", true)
                        .put("destOverride", JSONArray().put("http").put("tls"))
                )
        )
        root.put("inbounds", inbounds)
        root.put("outbounds", outbounds)
        root.put(
            "routing",
            JSONObject()
                .put("domainStrategy", "IPIfNonMatch")
                .put(
                    "rules",
                    JSONArray().put(
                        JSONObject()
                            .put("type", "field")
                            .put("ip", JSONArray().put("geoip:private"))
                            .put("outboundTag", "direct")
                    )
                )
        )
        return root.toString()
    }

    fun buildWireGuardOverXrayJson(
        wgConfText: String,
        xrayRelayProfile: ServerProfileEntity,
        dnsPreset: DnsPreset,
        customDnsPrimary: String,
        customDnsSecondary: String
    ): String {
        val relayOutbound = parseUriToXrayOutbound(xrayRelayProfile.rawConfig.trim(), tag = "xray-relay")
            ?: throw IllegalArgumentException("Invalid Xray relay node")
        val wgOutbound = parseWireGuardConfToXrayOutbound(wgConfText, dialerProxyTag = "xray-relay")
            ?: throw IllegalArgumentException("Invalid WireGuard profile for tunnel wrapping")

        val outbounds = JSONArray()
            .put(wgOutbound)
            .put(relayOutbound)
            .put(JSONObject().put("protocol", "freedom").put("tag", "direct"))

        val dnsServers = JSONArray().apply {
            if (dnsPreset == DnsPreset.CUSTOM) {
                put(customDnsPrimary.ifBlank { "1.1.1.1" })
            } else {
                put(dnsPreset.primary)
            }
        }

        return JSONObject()
            .put("log", JSONObject().put("loglevel", "warning"))
            .put("dns", JSONObject().put("servers", dnsServers))
            .put(
                "inbounds",
                JSONArray().put(
                    JSONObject()
                        .put("tag", "socks-in")
                        .put("listen", "127.0.0.1")
                        .put("port", 10808)
                        .put("protocol", "socks")
                        .put("settings", JSONObject().put("auth", "noauth").put("udp", true))
                )
            )
            .put("outbounds", outbounds)
            .toString()
    }

    private fun buildXrayWireGuardOutbound(
        warp: WarpAccountState,
        dialerProxyTag: String
    ): JSONObject {
        val reservedArr = JSONArray()
        decodeBase64Bytes(warp.clientIdBase64)?.take(3)?.forEach { reservedArr.put(it.toInt() and 0xFF) }

        val peerObj = JSONObject()
            .put("publicKey", warp.peerPublicKey)
            .put("endpoint", warp.endpoint)

        val settings = JSONObject()
            .put("secretKey", warp.privateKey)
            .put("address", JSONArray().put(warp.addressV4).put(warp.addressV6))
            .put("peers", JSONArray().put(peerObj))
            .put("mtu", 1280)
        if (reservedArr.length() == 3) {
            settings.put("reserved", reservedArr)
        }

        return JSONObject()
            .put("tag", "proxy")
            .put("protocol", "wireguard")
            .put("settings", settings)
            .put("streamSettings", JSONObject().put("sockopt", JSONObject().put("dialerProxy", dialerProxyTag)))
    }

    private fun parseWireGuardConfToXrayOutbound(confText: String, dialerProxyTag: String): JSONObject? {
        var privKey = ""
        var pubKey = ""
        var endpoint = ""
        val addresses = JSONArray()
        var mtu = 1280

        for (rawLine in confText.lines()) {
            val line = rawLine.trim()
            if (line.startsWith("#") || !line.contains("=")) continue
            val k = line.substringBefore("=").trim().lowercase()
            val v = line.substringAfter("=").trim()
            when (k) {
                "privatekey" -> privKey = v
                "publickey" -> pubKey = v
                "endpoint" -> endpoint = v
                "address" -> v.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { addresses.put(it) }
                "mtu" -> mtu = v.toIntOrNull()?.coerceAtMost(1320) ?: 1280
            }
        }
        if (privKey.isBlank() || pubKey.isBlank() || endpoint.isBlank()) return null
        if (addresses.length() == 0) addresses.put("10.0.0.2/32")

        return JSONObject()
            .put("tag", "proxy")
            .put("protocol", "wireguard")
            .put(
                "settings",
                JSONObject()
                    .put("secretKey", privKey)
                    .put("address", addresses)
                    .put("mtu", mtu)
                    .put(
                        "peers",
                        JSONArray().put(
                            JSONObject()
                                .put("publicKey", pubKey)
                                .put("endpoint", endpoint)
                        )
                    )
            )
            .put("streamSettings", JSONObject().put("sockopt", JSONObject().put("dialerProxy", dialerProxyTag)))
    }

    private fun parseUriToXrayOutbound(uri: String, tag: String): JSONObject? {
        return when {
            uri.startsWith("vless://", true) -> vlessToOutbound(uri, tag)
            uri.startsWith("vmess://", true) -> vmessToOutbound(uri, tag)
            uri.startsWith("trojan://", true) -> trojanToOutbound(uri, tag)
            uri.startsWith("ss://", true) -> ssToOutbound(uri, tag)
            else -> null
        }
    }

    private fun vlessToOutbound(uri: String, tag: String): JSONObject? {
        val parsed = Uri.parse(uri)
        val uuid = parsed.userInfo ?: return null
        val host = parsed.host ?: return null
        val port = parsed.port.takeIf { it > 0 } ?: 443
        val flow = parsed.getQueryParameter("flow") ?: ""

        val userObj = JSONObject()
            .put("id", uuid)
            .put("encryption", parsed.getQueryParameter("encryption") ?: "none")
        if (flow.isNotBlank()) userObj.put("flow", flow)

        val vnext = JSONObject()
            .put("address", host)
            .put("port", port)
            .put("users", JSONArray().put(userObj))

        val stream = buildStreamSettings(
            network = parsed.getQueryParameter("type") ?: "tcp",
            security = parsed.getQueryParameter("security") ?: "none",
            sni = parsed.getQueryParameter("sni") ?: host,
            fp = parsed.getQueryParameter("fp") ?: "chrome",
            pbk = parsed.getQueryParameter("pbk") ?: "",
            sid = parsed.getQueryParameter("sid") ?: "",
            spx = parsed.getQueryParameter("spx") ?: "/",
            wsPath = parsed.getQueryParameter("path") ?: "/",
            wsHost = parsed.getQueryParameter("host") ?: "",
            grpcServiceName = parsed.getQueryParameter("serviceName") ?: "",
            alpn = parsed.getQueryParameter("alpn") ?: ""
        )

        return JSONObject()
            .put("tag", tag)
            .put("protocol", "vless")
            .put("settings", JSONObject().put("vnext", JSONArray().put(vnext)))
            .put("streamSettings", stream)
    }

    private fun vmessToOutbound(uri: String, tag: String): JSONObject? {
        val decoded = decodeBase64Safe(uri.removePrefix("vmess://")) ?: return null
        val j = JSONObject(decoded)
        val host = j.optString("add")
        if (host.isBlank()) return null
        val port = j.optInt("port", 443)
        val uuid = j.optString("id")
        val alterId = j.optInt("aid", 0)
        val scy = j.optString("scy", "auto").ifBlank { "auto" }

        val userObj = JSONObject()
            .put("id", uuid)
            .put("alterId", alterId)
            .put("security", scy)

        val vnext = JSONObject()
            .put("address", host)
            .put("port", port)
            .put("users", JSONArray().put(userObj))

        val stream = buildStreamSettings(
            network = j.optString("net", "tcp"),
            security = j.optString("tls", "none").ifBlank { "none" },
            sni = j.optString("sni").ifBlank { j.optString("host").ifBlank { host } },
            fp = j.optString("fp", "chrome").ifBlank { "chrome" },
            pbk = "",
            sid = "",
            spx = "/",
            wsPath = j.optString("path", "/").ifBlank { "/" },
            wsHost = j.optString("host", ""),
            grpcServiceName = j.optString("path", ""),
            alpn = j.optString("alpn", "")
        )

        return JSONObject()
            .put("tag", tag)
            .put("protocol", "vmess")
            .put("settings", JSONObject().put("vnext", JSONArray().put(vnext)))
            .put("streamSettings", stream)
    }

    private fun trojanToOutbound(uri: String, tag: String): JSONObject? {
        val parsed = Uri.parse(uri)
        val password = decodeUrl(parsed.userInfo ?: "")
        val host = parsed.host ?: return null
        val port = parsed.port.takeIf { it > 0 } ?: 443

        val serverObj = JSONObject()
            .put("address", host)
            .put("port", port)
            .put("password", password)

        val stream = buildStreamSettings(
            network = parsed.getQueryParameter("type") ?: "tcp",
            security = parsed.getQueryParameter("security") ?: "tls",
            sni = parsed.getQueryParameter("sni") ?: host,
            fp = parsed.getQueryParameter("fp") ?: "chrome",
            pbk = parsed.getQueryParameter("pbk") ?: "",
            sid = parsed.getQueryParameter("sid") ?: "",
            spx = "/",
            wsPath = parsed.getQueryParameter("path") ?: "/",
            wsHost = parsed.getQueryParameter("host") ?: "",
            grpcServiceName = parsed.getQueryParameter("serviceName") ?: "",
            alpn = parsed.getQueryParameter("alpn") ?: ""
        )

        return JSONObject()
            .put("tag", tag)
            .put("protocol", "trojan")
            .put("settings", JSONObject().put("servers", JSONArray().put(serverObj)))
            .put("streamSettings", stream)
    }

    private fun ssToOutbound(uri: String, tag: String): JSONObject? {
        val withoutScheme = uri.removePrefix("ss://").substringBefore("#")
        val methodPass: String
        val hostPort: String
        if (withoutScheme.contains("@")) {
            methodPass = decodeBase64Safe(withoutScheme.substringBefore("@"))
                ?: decodeUrl(withoutScheme.substringBefore("@"))
            hostPort = withoutScheme.substringAfter("@").substringBefore("?").substringBefore("/")
        } else {
            val decoded = decodeBase64Safe(withoutScheme) ?: return null
            methodPass = decoded.substringBefore("@")
            hostPort = decoded.substringAfter("@")
        }
        val method = methodPass.substringBefore(":")
        val password = methodPass.substringAfter(":")
        val (host, port) = splitHostPort(hostPort, 8388)

        val serverObj = JSONObject()
            .put("address", host)
            .put("port", port)
            .put("method", method)
            .put("password", password)

        return JSONObject()
            .put("tag", tag)
            .put("protocol", "shadowsocks")
            .put("settings", JSONObject().put("servers", JSONArray().put(serverObj)))
    }

    private fun buildStreamSettings(
        network: String,
        security: String,
        sni: String,
        fp: String,
        pbk: String,
        sid: String,
        spx: String,
        wsPath: String,
        wsHost: String,
        grpcServiceName: String,
        alpn: String
    ): JSONObject {
        val stream = JSONObject()
            .put("network", network)
            .put("security", security)

        when (security.lowercase()) {
            "tls" -> {
                val tls = JSONObject()
                    .put("serverName", sni)
                    .put("fingerprint", fp)
                    .put("allowInsecure", false)
                if (alpn.isNotBlank()) {
                    val alpnArr = JSONArray()
                    alpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { alpnArr.put(it) }
                    tls.put("alpn", alpnArr)
                }
                stream.put("tlsSettings", tls)
            }
            "reality" -> {
                stream.put(
                    "realitySettings",
                    JSONObject()
                        .put("serverName", sni)
                        .put("fingerprint", fp)
                        .put("publicKey", pbk)
                        .put("shortId", sid)
                        .put("spiderX", spx)
                )
            }
        }

        when (network.lowercase()) {
            "ws" -> {
                val ws = JSONObject().put("path", decodeUrl(wsPath).ifBlank { "/" })
                if (wsHost.isNotBlank()) {
                    ws.put("headers", JSONObject().put("Host", wsHost))
                }
                stream.put("wsSettings", ws)
            }
            "grpc" -> {
                stream.put(
                    "grpcSettings",
                    JSONObject().put("serviceName", grpcServiceName)
                )
            }
            "xhttp", "splithttp" -> {
                stream.put(
                    "xhttpSettings",
                    JSONObject().put("path", decodeUrl(wsPath).ifBlank { "/" }).apply {
                        if (wsHost.isNotBlank()) put("host", wsHost)
                    }
                )
            }
        }
        return stream
    }

    private fun injectTunInboundIfNeeded(root: JSONObject, tunMode: Boolean, localSocksPort: Int) {
        val inbounds = root.optJSONArray("inbounds") ?: JSONArray()
        var hasSocks = false
        for (i in 0 until inbounds.length()) {
            if (inbounds.optJSONObject(i)?.optString("protocol") == "socks") {
                hasSocks = true
            }
        }
        if (!hasSocks) {
            inbounds.put(
                JSONObject()
                    .put("tag", "socks-in")
                    .put("listen", "127.0.0.1")
                    .put("port", localSocksPort)
                    .put("protocol", "socks")
                    .put("settings", JSONObject().put("auth", "noauth").put("udp", true))
            )
        }
        root.put("inbounds", inbounds)
    }

    private fun extractHostPortFromXrayJson(json: String): Pair<String, Int> {
        return runCatching {
            val obj = JSONObject(json)
            val outbound = obj.optJSONArray("outbounds")?.optJSONObject(0) ?: return "xray-node" to 443
            val settings = outbound.optJSONObject("settings") ?: return "xray-node" to 443
            val vnext = settings.optJSONArray("vnext")?.optJSONObject(0)
            if (vnext != null) {
                return vnext.optString("address", "xray-node") to vnext.optInt("port", 443)
            }
            val server = settings.optJSONArray("servers")?.optJSONObject(0)
            if (server != null) {
                return server.optString("address", "xray-node") to server.optInt("port", 443)
            }
            "xray-node" to 443
        }.getOrDefault("xray-node" to 443)
    }

    private fun extractXmlBlock(text: String, tag: String): String? {
        val regex = Regex("<$tag>(.*?)</$tag>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        return regex.find(text)?.groupValues?.getOrNull(1)?.trim()
    }

    private fun splitHostPort(endpoint: String, defaultPort: Int): Pair<String, Int> {
        val trimmed = endpoint.trim()
        val lastColon = trimmed.lastIndexOf(':')
        return if (lastColon > 0 && !trimmed.endsWith("]")) {
            val h = trimmed.substring(0, lastColon).removeSurrounding("[", "]")
            val p = trimmed.substring(lastColon + 1).toIntOrNull() ?: defaultPort
            h to p
        } else {
            trimmed.removeSurrounding("[", "]") to defaultPort
        }
    }

    private fun decodeBase64Safe(input: String): String? {
        return runCatching {
            val normalized = input.trim().replace('-', '+').replace('_', '/')
            val pad = (4 - normalized.length % 4) % 4
            val padded = normalized + "=".repeat(pad)
            String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun decodeBase64Bytes(input: String): ByteArray? {
        if (input.isBlank()) return null
        return runCatching {
            Base64.decode(input.trim(), Base64.DEFAULT)
        }.getOrNull()
    }

    private fun decodeUrl(value: String): String {
        return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }

    private fun guessCountryCode(remark: String): String {
        val upper = remark.uppercase()
        return when {
            "DE" in upper || "GERMANY" in upper || "FRANKFURT" in upper -> "DE"
            "US" in upper || "USA" in upper || "AMERICA" in upper -> "US"
            "NL" in upper || "NETHERLANDS" in upper || "AMSTERDAM" in upper -> "NL"
            "GB" in upper || "UK" in upper || "LONDON" in upper -> "GB"
            "FR" in upper || "FRANCE" in upper || "PARIS" in upper -> "FR"
            "FI" in upper || "FINLAND" in upper || "HELSINKI" in upper -> "FI"
            "SG" in upper || "SINGAPORE" in upper -> "SG"
            "JP" in upper || "JAPAN" in upper || "TOKYO" in upper -> "JP"
            "TR" in upper || "TURKEY" in upper -> "TR"
            "AE" in upper || "UAE" in upper || "DUBAI" in upper -> "AE"
            else -> "GL"
        }
    }
}
