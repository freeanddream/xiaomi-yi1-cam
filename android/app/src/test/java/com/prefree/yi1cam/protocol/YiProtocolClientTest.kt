package com.prefree.yi1cam.protocol

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import kotlin.concurrent.thread

class YiProtocolClientTest {

    @Test
    fun jsonStreamParser_handlesBackToBackAndSplitChunks() {
        val parser = YiJsonStreamParser()
        val chunk1 = """{"msg_id":7,"type":"vf_stop"}{"rval":0,"msg_id":257,"pa"""
        val chunk2 = """ram":1}{"msg_id":7,"type":"photo_taken","param":"/tmp/\"a}b\".jpg"}"""

        val res1 = parser.feed(chunk1)
        assertEquals(1, res1.size)
        assertEquals("""{"msg_id":7,"type":"vf_stop"}""", res1[0])

        val res2 = parser.feed(chunk2)
        assertEquals(2, res2.size)
        assertEquals("""{"rval":0,"msg_id":257,"param":1}""", res2[0])
        assertEquals("""{"msg_id":7,"type":"photo_taken","param":"/tmp/\"a}b\".jpg"}""", res2[1])
    }

    @Test
    fun protocolClient_fullSessionLifecycleAgainstMockCamera() = runBlocking {
        val server = ServerSocket(0)
        val port = server.localPort
        var lastClockSet: String? = null
        var tokenCounter = 1
        var expiredOnce = false

        val serverThread = thread(isDaemon = true) {
            server.use { srv ->
                val sock = srv.accept()
                sock.use { s ->
                    val input = BufferedInputStream(s.getInputStream())
                    val output = s.getOutputStream()
                    val parser = YiJsonStreamParser()
                    val buf = ByteArray(4096)
                    var currentDir = "/tmp/fuse_d/DCIM"

                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        val objs = parser.feed(String(buf, 0, n, StandardCharsets.UTF_8))
                        for (raw in objs) {
                            val req = JSONObject(raw)
                            val msgId = req.getInt("msg_id")
                            val respStr = when (msgId) {
                                257 -> {
                                    // 실제 Yi 1세대처럼 알림 + 응답을 개행 없이 연달아 전송
                                    val t = tokenCounter++
                                    """{"msg_id":7,"type":"vf_stop"}{"rval":0,"msg_id":257,"param":$t}"""
                                }
                                258 -> """{"rval":0,"msg_id":258}"""
                                2 -> {
                                    val key = req.getString("type")
                                    val value = req.getString("param")
                                    if (key == "camera_clock") lastClockSet = value
                                    """{"rval":0,"msg_id":2,"type":"$key","param":"$value"}"""
                                }
                                3 -> {
                                    if (!expiredOnce) {
                                        expiredOnce = true
                                        """{"rval":-4,"msg_id":3}"""
                                    } else {
                                        JSONObject()
                                            .put("rval", 0)
                                            .put("msg_id", 3)
                                            .put(
                                                "param",
                                                JSONArray()
                                                    .put(JSONObject().put("video_resolution", "1920x1080 60P 16:9"))
                                                    .put(JSONObject().put("system_mode", "record"))
                                                    .put(JSONObject().put("camera_clock", lastClockSet ?: "2015-01-01 00:00:00"))
                                            )
                                            .toString()
                                    }
                                }
                                5 -> {
                                    val freeOrTotal = req.getString("type")
                                    val kb = if (freeOrTotal == "free") 10_000_000L else 30_000_000L
                                    """{"rval":0,"msg_id":5,"param":$kb}"""
                                }
                                9 -> {
                                    """{"rval":0,"msg_id":9,"param":"video_resolution","permission":"settable","options":["1920x1080 60P 16:9","1920x1080 30P 16:9"]}"""
                                }
                                13 -> """{"rval":0,"msg_id":13,"type":"adapter","param":"88"}"""
                                259 -> """{"rval":0,"msg_id":259}{"msg_id":7,"type":"vf_start"}"""
                                769 -> """{"rval":0,"msg_id":769}{"msg_id":7,"type":"photo_taken","param":"/tmp/fuse_d/DCIM/100MEDIA/YDXJ0001.jpg"}"""
                                1283 -> {
                                    currentDir = req.getString("param")
                                    """{"rval":0,"msg_id":1283}"""
                                }
                                1282 -> {
                                    if (currentDir == "/tmp/fuse_d/DCIM") {
                                        """{"rval":0,"msg_id":1282,"listing":[{"100MEDIA/":"2026-12-28 19:00:00"}]}"""
                                    } else {
                                        """{"rval":0,"msg_id":1282,"listing":[
                                            {"YDXJ0001.jpg":"2048000 bytes|2026-12-28 19:01:00"},
                                            {"YDXJ0002.mp4":"52428800 bytes|2026-12-28 19:02:00"},
                                            {"YDXJ0002.THM":"12000 bytes|2026-12-28 19:02:00"},
                                            {"YDXJ0002_thm.mp4":"1024000 bytes|2026-12-28 19:02:00"}
                                        ]}"""
                                    }
                                }
                                1281 -> """{"rval":0,"msg_id":1281}"""
                                else -> """{"rval":0,"msg_id":$msgId}"""
                            }
                            output.write(respStr.toByteArray(StandardCharsets.UTF_8))
                            output.flush()
                            if (msgId == 258) break
                        }
                    }
                }
            }
        }

        val client = YiProtocolClient(host = "127.0.0.1", port = port)
        try {
            val token = client.connect()
            assertEquals(1, token)

            val targetTime = LocalDateTime.of(2026, 12, 28, 19, 30, 0)
            client.syncClock(targetTime)
            assertEquals("2026-12-28 19:30:00", lastClockSet)

            // 첫 번째 msg_id=3 요청에서 rval=-4 반환 -> 자동 토큰 재발급 후 성공 검증
            val settings = client.getAllSettings()
            assertEquals("1920x1080 60P 16:9", settings["video_resolution"])
            assertEquals("2026-12-28 19:30:00", settings["camera_clock"])

            val bat = client.getBattery()
            assertEquals(88, bat.level)
            assertTrue(bat.charging)

            val space = client.getSdSpace()
            assertEquals(10_000_000L * 1024L, space.freeBytes)
            assertEquals(30_000_000L * 1024L, space.totalBytes)

            val options = client.getSettingOptions("video_resolution")
            assertEquals(2, options.options.size)

            val photoNoteDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                kotlinx.coroutines.withTimeout(5000L) {
                    client.notifications.first { it.type == "photo_taken" }
                }
            }
            client.takePhoto()
            val photoNote = photoNoteDeferred.await()
            assertEquals("/tmp/fuse_d/DCIM/100MEDIA/YDXJ0001.jpg", photoNote.param)

            val files = client.listMediaFiles()
            assertEquals(2, files.size)
            assertEquals("YDXJ0002.mp4", files[0].name)
            assertEquals("http://127.0.0.1/DCIM/100MEDIA/YDXJ0002.THM", files[0].thumbnailUrl)
            assertEquals("YDXJ0001.jpg", files[1].name)

            client.deleteFile(files[1].remotePath)
            client.disconnect()
        } finally {
            client.close()
            serverThread.join(2000)
        }
    }

    @Test
    fun captureCategory_andDateFolder_classification() {
        assertEquals(CaptureCategory.PHOTO, CaptureCategory.infer("YDXJ0001.jpg", MediaType.PHOTO))
        assertEquals(CaptureCategory.TIMELAPSE_PHOTO, CaptureCategory.infer("YIAC0002.jpg", MediaType.PHOTO))
        assertEquals(CaptureCategory.BURST, CaptureCategory.infer("YIBR0003.jpg", MediaType.PHOTO))
        assertEquals(CaptureCategory.VIDEO, CaptureCategory.infer("YDXJ0004.mp4", MediaType.VIDEO))
        assertEquals(
            CaptureCategory.TIMELAPSE_VIDEO,
            CaptureCategory.infer("YDXJ0005.mp4", MediaType.VIDEO, CaptureCategory.TIMELAPSE_VIDEO)
        )
        assertEquals("2026-12-29", YiMediaFile.extractDateFolder("2026-12-29 14:30:00"))
        assertEquals("2026-12-29", YiMediaFile.extractDateFolder("2026/12/29 09:00:00"))
    }
}
