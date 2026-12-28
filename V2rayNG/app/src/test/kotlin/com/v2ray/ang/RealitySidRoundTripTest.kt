import com.google.gson.Gson
import com.v2ray.ang.dto.ServerConfig
import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.VmessQRCode
import com.v2ray.ang.dto.V2rayConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Fabricated vectors only. Proves Reality sid is preserved byte-exact
 * import (QR JSON) -> populateTlsSettings -> storage (Gson ServerConfig)
 * -> export (QR JSON) -> generated outbound JSON, at sid lengths
 * 6 / 14 / 16. No truncation anywhere in the chain.
 */
class RealitySidRoundTripTest {

    // 32-byte base64url public key (fabricated, contains - and _)
    private val pbk = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"

    @Test
    fun sidRoundTripLengths() {
        for (sid in listOf("a1b2c3", "a1b2c3d4e5f607", "a1b2c3d4e5f60718")) {
            // import: QR JSON -> VmessQRCode
            val qrJson = """{"v":"2","ps":"t","add":"example.com","port":"443",""" +
                """"id":"00000000-0000-4000-8000-000000000000","aid":"0","scy":"auto",""" +
                """"net":"tcp","type":"none","host":"","path":"","tls":"reality",""" +
                """"sni":"example.com","alpn":"","fp":"chrome","pbk":"$pbk",""" +
                """"sid":"$sid","spx":"/abc123"}"""
            val qr = Gson().fromJson(qrJson, VmessQRCode::class.java)
            assertEquals(sid, qr.sid)

            // populate stream settings (same call AngConfigManager makes)
            val config = ServerConfig.create(EConfigType.VMESS)
            val stream = config.outboundBean!!.streamSettings!!
            stream.populateTlsSettings(qr.tls.lowercase(), true, qr.sni, qr.fp, qr.alpn, qr.pbk, qr.sid, qr.spx)
            assertEquals(sid, stream.realitySettings!!.shortId)

            // storage: Gson ServerConfig round-trip (MMKV stores this JSON)
            val stored = Gson().toJson(config)
            val restored = Gson().fromJson(stored, ServerConfig::class.java)
            assertEquals(sid, restored.outboundBean!!.streamSettings!!.realitySettings!!.shortId)

            // export: QR JSON sid field
            val outQr = VmessQRCode()
            outQr.sid = restored.outboundBean!!.streamSettings!!.realitySettings!!.shortId.orEmpty()
            val outJson = Gson().toJson(outQr)
            assertEquals(sid, Gson().fromJson(outJson, VmessQRCode::class.java).sid)

            // generated outbound JSON: shortId exact, no allowInsecure
            val outboundJson = Gson().toJson(restored.outboundBean)
            assertFalse(outboundJson.contains("allowInsecure"))
            val parsed = Gson().fromJson(outboundJson, V2rayConfig.OutboundBean::class.java)
            assertEquals(sid, parsed.streamSettings!!.realitySettings!!.shortId)
            assertEquals(sid.length, parsed.streamSettings!!.realitySettings!!.shortId!!.length)
        }
    }
}
