package com.example.auraamikaxr.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VisionTransportTest {
    @Test
    fun derivesCameraSocketAndStatusUrlWithTheSameHostAndPort() {
        val endpoint = ServerEndpoint.parse("https://amika.example:8443/", allowLanHttp = false)
        assertEquals("wss://amika.example:8443/ws/camera", endpoint.cameraUrl.toString())
        assertEquals("https://amika.example:8443/api/vision", endpoint.visionUrl.toString())
    }

    @Test
    fun onlyReadsCurrentDescriptionAndLeavesMissingServiceUnknown() {
        val status = parseVisionStatus(
            """{"enabled":true,"service":{"feed_connected":true},"camera_clients":1,"description":"scene","description_age_s":0.3}""",
        )
        assertEquals(VisionStatus(true, true, 1, "scene", 0.3), status)
        val disabled = parseVisionStatus("""{"enabled":false,"service":null,"camera_clients":0,"last_description":"stale"}""")
        assertNull(disabled.feedConnected)
        assertEquals("", disabled.description)
    }
}
