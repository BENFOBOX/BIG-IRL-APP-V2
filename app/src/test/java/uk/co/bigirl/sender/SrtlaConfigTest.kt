package uk.co.bigirl.sender

import com.pedro.common.UrlParser
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SrtlaConfigTest {

    @Test
    fun choosesIpv6ForIpv6ReceiverAndPreservesIpv4PreferenceOtherwise() {
        val ipv4 = InetAddress.getByName("192.0.2.5")
        val ipv6 = InetAddress.getByName("2001:db8::5")
        val linkLocal = InetAddress.getByName("fe80::1")
        val addresses = listOf(linkLocal, ipv4, ipv6)

        assertEquals(ipv6.hostAddress, selectSrtlaUplinkAddress(addresses, "2001:db8::1"))
        assertEquals(ipv4.hostAddress, selectSrtlaUplinkAddress(addresses, "receiver.example"))
        assertNull(selectSrtlaUplinkAddress(listOf(ipv4, linkLocal), "2001:db8::1"))
    }

    @Test
    fun parsesReceiverAndEncodedStreamId() {
        val config = SrtlaConfig.parseEndpoint("srtla://receiver.example:10012?streamid=publish%3Amy%2Bkey")

        assertEquals("receiver.example", config?.host)
        assertEquals(10012, config?.port)
        assertEquals("publish:my+key", config?.streamId)
    }

    @Test
    fun localEndpointHasUsableAuthorityAndStreamId() {
        val config = SrtlaConfig("receiver.example", 10012, "live")
        val parsed = UrlParser.parse(config.localSrtEndpoint(12345), arrayOf("srt"))
        assertEquals("127.0.0.1", parsed.host)
        assertEquals(12345, parsed.port)
        assertEquals("live", parsed.getQuery("streamid"))
    }

    @Test
    fun localEndpointEscapesStreamIdWithoutChangingAuthority() {
        val config = SrtlaConfig("receiver.example", 10012, "a b+&=?")
        val endpoint = config.localSrtEndpoint(54321)
        val parsed = UrlParser.parse(endpoint, arrayOf("srt"))
        assertEquals("127.0.0.1", parsed.host)
        assertEquals(54321, parsed.port)
        assertEquals("a%20b%2B%26%3D%3F", parsed.getQuery("streamid"))
    }

    @Test
    fun rejectsInvalidOrAmbiguousEndpoints() {
        assertNull(SrtlaConfig.parseEndpoint("srt://receiver.example:10012?streamid=live"))
        assertNull(SrtlaConfig.parseEndpoint("srtla://receiver.example:0?streamid=live"))
        assertNull(SrtlaConfig.parseEndpoint("srtla://receiver.example:10012?streamid=one&streamid=two"))
        assertNull(SrtlaConfig.parseEndpoint("srtla://receiver.example:10012?streamid=live&passphrase=secret"))
    }
}
