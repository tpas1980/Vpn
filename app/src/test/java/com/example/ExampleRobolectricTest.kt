package com.example

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.DnsPreset
import com.example.data.model.VpnProtocol
import com.example.vpn.ConfigParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
class ExampleRobolectricTest {

    @Test
    fun `app name matches AegisNet on Android 6 and modern Android`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("AegisNet", appName)
    }

    @Test
    fun `parse base64 xray subscription and generate wireguard over xray json`() {
        val vless = "vless://11111111-1111-1111-1111-111111111111@example.com:443?security=reality&sni=google.com&pbk=abc&sid=12&type=tcp#DE-Reality"
        val subPayload = Base64.encodeToString(vless.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        val parsed = ConfigParser.parseBulkInput(subPayload, isFreeFeed = true)
        assertEquals(1, parsed.size)
        assertEquals(VpnProtocol.XRAY, parsed.first().protocol)
        assertEquals("DE", parsed.first().countryCode)

        val wgConf = """
            [Interface]
            PrivateKey = cGFzc3dvcmRwYXNzd29yZHBhc3N3b3JkcGFzc3dvcmQ=
            Address = 172.16.0.2/32
            [Peer]
            PublicKey = bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=
            Endpoint = 162.159.192.1:2408
        """.trimIndent()

        val chainedJson = ConfigParser.buildWireGuardOverXrayJson(
            wgConfText = wgConf,
            xrayRelayProfile = parsed.first(),
            dnsPreset = DnsPreset.CLOUDFLARE_DOH,
            customDnsPrimary = "1.1.1.1",
            customDnsSecondary = "1.0.0.1"
        )
        val jsonObj = JSONObject(chainedJson)
        val outbounds = jsonObj.getJSONArray("outbounds")
        assertEquals("wireguard", outbounds.getJSONObject(0).getString("protocol"))
        assertEquals("vless", outbounds.getJSONObject(1).getString("protocol"))
        assertEquals(
            "xray-relay",
            outbounds.getJSONObject(0).getJSONObject("streamSettings").getJSONObject("sockopt").getString("dialerProxy")
        )
    }

    @Test
    fun `parse wireguard and openvpn profiles accurately`() {
        val wg = ConfigParser.parseWireGuardConf(
            """
            [Interface]
            PrivateKey = priv123=
            Address = 10.0.0.2/32
            [Peer]
            PublicKey = pub123=
            Endpoint = 1.2.3.4:51820
            """.trimIndent()
        )
        assertNotNull(wg)
        assertEquals(VpnProtocol.WIREGUARD, wg?.protocol)
        assertEquals(51820, wg?.port)

        val ovpn = ConfigParser.parseOpenVpnProfile(
            """
            client
            dev tun
            proto tcp
            remote vpn.example.net 443
            cipher AES-256-GCM
            <ca>
            TEST_CA
            </ca>
            """.trimIndent()
        )
        assertNotNull(ovpn)
        assertEquals(VpnProtocol.OPENVPN, ovpn?.protocol)
        assertTrue(ovpn?.transportLabel?.contains("TCP") == true)
        val sdkOvpn = ConfigParser.toOpenVpnSdkConfig(ovpn!!)
        assertEquals("vpn.example.net", sdkOvpn.host)
        assertEquals(443, sdkOvpn.port)
        assertEquals("tcp", sdkOvpn.type)
    }
}
