import com.v2ray.ang.util.DnsQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fabricated packets only. Proves the Mod5 DNS Test query
 *  builder and answer parser (compression pointers, A records,
 *  malformed input never throws). */
class DnsQueryTest {

    @Test
    fun buildQueryShape() {
        val q = DnsQuery.buildQuery("discord.com", 0x1234)
        assertEquals(0x12, q[0].toInt() and 0xFF)
        assertEquals(0x34, q[1].toInt() and 0xFF)
        assertEquals(0x01, q[2].toInt() and 0xFF) // RD
        assertEquals(1, q[5].toInt() and 0xFF)    // QDCOUNT
        assertEquals(7, q[12].toInt() and 0xFF)   // "discord"
        assertEquals(3, q[20].toInt() and 0xFF)   // "com"
        assertEquals(0, q[24].toInt() and 0xFF)   // root
        assertEquals(1, q[26].toInt() and 0xFF)   // QTYPE A
        assertEquals(1, q[28].toInt() and 0xFF)   // QCLASS IN
        assertEquals(29, q.size)
    }

    @Test
    fun parseAnswerWithPointer() {
        val query = DnsQuery.buildQuery("discord.com", 0x1234)
        // Header: response, RD+RA, QD=1, AN=2; then the question,
        // then two A answers using a compression pointer to offset 12.
        val header = byteArrayOf(
            0x12, 0x34, 0x81.toByte(), 0x80.toByte(),
            0, 1, 0, 2, 0, 0, 0, 0
        )
        val question = query.copyOfRange(12, query.size)
        fun answer(a: Int, b: Int, c: Int, d: Int) = byteArrayOf(
            0xC0.toByte(), 0x0C,          // name pointer
            0, 1, 0, 1,                   // A, IN
            0, 0, 0, 60,                  // TTL
            0, 4,                         // RDLEN
            a.toByte(), b.toByte(), c.toByte(), d.toByte()
        )
        val packet = header + question + answer(203, 0, 113, 7) + answer(198, 51, 100, 9)
        val (ips, rcode) = DnsQuery.parseAnswers(packet, packet.size)
        assertEquals(0, rcode)
        assertEquals(listOf("203.0.113.7", "198.51.100.9"), ips)
    }

    @Test
    fun parseMalformedNeverThrows() {
        assertEquals(emptyList<String>(), DnsQuery.parseAnswers(ByteArray(0), 0).first)
        assertEquals(emptyList<String>(), DnsQuery.parseAnswers(ByteArray(12), 12).first)
        val junk = ByteArray(64) { 0xFF.toByte() }
        DnsQuery.parseAnswers(junk, junk.size) // must not throw
    }

    @Test
    fun domainValidation() {
        assertTrue(DnsQuery.isValidDomain("discord.com"))
        assertTrue(DnsQuery.isValidDomain("a-b.example.co.uk"))
        assertFalse(DnsQuery.isValidDomain(""))
        assertFalse(DnsQuery.isValidDomain("-bad.com"))
        assertFalse(DnsQuery.isValidDomain("bad..com"))
        assertFalse(DnsQuery.isValidDomain("bad_domain.com"))
    }
}
