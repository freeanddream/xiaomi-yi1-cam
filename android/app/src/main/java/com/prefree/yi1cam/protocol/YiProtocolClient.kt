package com.prefree.yi1cam.protocol

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

class YiProtocolException(val rval: Int, message: String) : IOException(message)

/**
 * 샤오미 Yi 1세대(YDXJ01XY) TCP 7878 JSON 제어 클라이언트.
 */
class YiProtocolClient(
    private val host: String = DEFAULT_HOST,
    private val port: Int = DEFAULT_PORT,
    private val socketFactory: SocketFactory = SocketFactory.getDefault()
) {
    companion object {
        const val DEFAULT_HOST = "192.168.42.1"
        const val DEFAULT_PORT = 7878
        const val CONNECT_TIMEOUT_MS = 5000
        const val COMMAND_TIMEOUT_MS = 8000L
        const val MSG_GET_SETTING = 1
        const val MSG_SET_SETTING = 2
        const val MSG_GET_ALL_SETTINGS = 3
        const val MSG_FORMAT_SD = 4
        const val MSG_GET_SPACE = 5
        const val MSG_NOTIFICATION = 7
        const val MSG_GET_OPTIONS = 9
        const val MSG_GET_BATTERY = 13
        const val MSG_START_SESSION = 257
        const val MSG_STOP_SESSION = 258
        const val MSG_RESET_VF = 259
        const val MSG_STOP_VF = 260
        const val MSG_START_RECORD = 513
        const val MSG_STOP_RECORD = 514
        const val MSG_GET_RECORD_TIME = 515
        const val MSG_TAKE_PHOTO = 769
        const val MSG_STOP_TIMELAPSE_PHOTO = 770
        const val MSG_DELETE_FILE = 1281
        const val MSG_LIST_FILES = 1282
        const val MSG_CD = 1283

        private val CLOCK_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val commandMutex = Mutex()
    private val token = AtomicInteger(0)

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var outputStream: OutputStream? = null

    @Volatile
    private var readerJob: Job? = null

    @Volatile
    private var pendingMsgId: Int? = null

    @Volatile
    private var pendingResponse: CompletableDeferred<JSONObject>? = null

    private val _notifications = MutableSharedFlow<YiNotification>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val notifications: SharedFlow<YiNotification> = _notifications.asSharedFlow()

    private val _disconnected = MutableSharedFlow<String>(
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val disconnected: SharedFlow<String> = _disconnected.asSharedFlow()

    val isConnected: Boolean
        get() = socket?.let { it.isConnected && !it.isClosed } == true && token.get() > 0

    val rtspUrl: String
        get() = "rtsp://$host/live"

    fun fileHttpUrl(folder: String, fileName: String): String =
        "http://$host/DCIM/$folder/$fileName"

    suspend fun connect(): Int = withContext(Dispatchers.IO) {
        disconnectQuietly()
        val sock = socketFactory.createSocket()
        try {
            sock.tcpNoDelay = true
            sock.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            socket = sock
            outputStream = sock.getOutputStream()
            startReaderLoop(sock)

            val resp = sendCommandRaw(
                JSONObject()
                    .put("msg_id", MSG_START_SESSION)
                    .put("token", 0)
            )
            val rval = resp.optInt("rval", -1)
            if (rval != 0) {
                throw YiProtocolException(rval, YiErrorMapper.messageFor(rval))
            }
            val newToken = resp.optInt("param", 0)
            if (newToken <= 0) {
                throw YiProtocolException(-1, "유효한 세션 토큰을 받지 못했습니다.")
            }
            token.set(newToken)
            newToken
        } catch (e: Exception) {
            disconnectQuietly()
            throw e
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        val t = token.get()
        if (t > 0 && socket?.isClosed == false) {
            runCatching {
                sendCommandRaw(
                    JSONObject()
                        .put("msg_id", MSG_STOP_SESSION)
                        .put("token", t),
                    timeoutMs = 1500L
                )
            }
        }
        disconnectQuietly()
    }

    fun close() {
        disconnectQuietly()
        scope.cancel()
    }

    private fun disconnectQuietly() {
        token.set(0)
        readerJob?.cancel()
        readerJob = null
        pendingResponse?.cancel()
        pendingResponse = null
        pendingMsgId = null
        runCatching { outputStream?.close() }
        runCatching { socket?.close() }
        outputStream = null
        socket = null
    }

    private fun startReaderLoop(sock: Socket) {
        readerJob = scope.launch {
            val parser = YiJsonStreamParser()
            val input = BufferedInputStream(sock.getInputStream())
            val buf = ByteArray(4096)
            try {
                while (isActive && !sock.isClosed) {
                    val read = input.read(buf)
                    if (read < 0) break
                    val chunk = String(buf, 0, read, StandardCharsets.UTF_8)
                    val objects = parser.feed(chunk)
                    for (raw in objects) {
                        handleIncomingJson(raw)
                    }
                }
            } catch (e: Exception) {
                if (isActive && !sock.isClosed) {
                    pendingResponse?.completeExceptionally(e)
                    _disconnected.tryEmit(e.message ?: "카메라 연결이 끊어졌습니다.")
                }
            } finally {
                if (socket === sock) {
                    token.set(0)
                    pendingResponse?.completeExceptionally(IOException("카메라 연결이 종료되었습니다."))
                    _disconnected.tryEmit("카메라 연결이 종료되었습니다.")
                }
            }
        }
    }

    private fun handleIncomingJson(raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val msgId = json.optInt("msg_id", -1)
        if (msgId == MSG_NOTIFICATION) {
            val type = json.optString("type", "")
            val param = if (json.has("param")) json.opt("param")?.toString() else null
            if (type.isNotEmpty()) {
                _notifications.tryEmit(YiNotification(type, param))
            }
            return
        }

        val expected = pendingMsgId
        val deferred = pendingResponse
        if (deferred != null && !deferred.isCompleted && (expected == null || expected == msgId || msgId == 0)) {
            deferred.complete(json)
        }
    }

    private suspend fun sendCommandRaw(
        payload: JSONObject,
        timeoutMs: Long = COMMAND_TIMEOUT_MS
    ): JSONObject = commandMutex.withLock {
        val out = outputStream ?: throw IOException("카메라에 연결되어 있지 않습니다.")
        val deferred = CompletableDeferred<JSONObject>()
        pendingMsgId = payload.optInt("msg_id")
        pendingResponse = deferred
        try {
            val bytes = payload.toString().toByteArray(StandardCharsets.UTF_8)
            withContext(Dispatchers.IO) {
                out.write(bytes)
                out.flush()
            }
            withTimeout(timeoutMs) {
                deferred.await()
            }
        } finally {
            if (pendingResponse === deferred) {
                pendingResponse = null
                pendingMsgId = null
            }
        }
    }

    suspend fun sendCommand(
        msgId: Int,
        type: String? = null,
        param: Any? = null,
        timeoutMs: Long = COMMAND_TIMEOUT_MS,
        allowTokenRetry: Boolean = true
    ): JSONObject {
        val currentToken = token.get()
        if (currentToken <= 0) {
            throw IOException("세션이 열려 있지 않습니다.")
        }
        val payload = JSONObject()
            .put("msg_id", msgId)
            .put("token", currentToken)
        if (type != null) payload.put("type", type)
        if (param != null) payload.put("param", param)

        val resp = sendCommandRaw(payload, timeoutMs)
        val rval = resp.optInt("rval", 0)
        if (rval == -4 && allowTokenRetry) {
            // 세션 토큰 만료 시 자동 재발급 후 1회 재시도
            val renew = sendCommandRaw(
                JSONObject()
                    .put("msg_id", MSG_START_SESSION)
                    .put("token", 0)
            )
            if (renew.optInt("rval", -1) == 0 && renew.optInt("param", 0) > 0) {
                token.set(renew.optInt("param"))
                return sendCommand(msgId, type, param, timeoutMs, allowTokenRetry = false)
            }
        }
        if (rval != 0) {
            throw YiProtocolException(rval, YiErrorMapper.messageFor(rval))
        }
        return resp
    }

    suspend fun syncClock(now: LocalDateTime = LocalDateTime.now()) {
        val formatted = now.format(CLOCK_FORMATTER)
        setSetting("camera_clock", formatted)
    }

    suspend fun getAllSettings(): LinkedHashMap<String, String> {
        val resp = sendCommand(MSG_GET_ALL_SETTINGS)
        val map = LinkedHashMap<String, String>()
        val arr = resp.optJSONArray("param") ?: return map
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val keys = item.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = item.optString(k, "")
            }
        }
        return map
    }

    suspend fun getSetting(key: String): String {
        val resp = sendCommand(MSG_GET_SETTING, type = key)
        return resp.optString("param", "")
    }

    suspend fun setSetting(key: String, value: String) {
        sendCommand(MSG_SET_SETTING, type = key, param = value)
    }

    suspend fun getSettingOptions(key: String): YiSettingOptionInfo {
        val resp = sendCommand(MSG_GET_OPTIONS, param = key)
        val permission = resp.optString("permission", "settable")
        val options = mutableListOf<String>()
        val arr = resp.optJSONArray("options") ?: JSONArray()
        for (i in 0 until arr.length()) {
            options.add(arr.optString(i))
        }
        return YiSettingOptionInfo(key, permission, options)
    }

    suspend fun getBattery(timeoutMs: Long = 3000L): YiBattery {
        val resp = sendCommand(MSG_GET_BATTERY, timeoutMs = timeoutMs)
        val type = resp.optString("type", "battery")
        val rawLevel = resp.opt("param")?.toString()?.toIntOrNull() ?: 0
        return YiBattery(
            level = rawLevel.coerceIn(0, 100),
            charging = type.equals("adapter", ignoreCase = true)
        )
    }

    suspend fun getSdSpace(): YiSdSpace {
        val freeRaw = sendCommand(MSG_GET_SPACE, type = "free").optLong("param", 0L)
        val totalRaw = sendCommand(MSG_GET_SPACE, type = "total").optLong("param", 0L)
        // Ambarella A7LS(Yi 1세대)는 일반적으로 KB 단위를 반환한다.
        val multiplier = if (totalRaw in 1L..999_999_999L) 1024L else 1L
        return YiSdSpace(
            freeBytes = freeRaw * multiplier,
            totalBytes = totalRaw * multiplier
        )
    }

    suspend fun startLiveView() {
        // dual_stream 및 preview_status가 꺼져 있으면 RTSP가 나오지 않을 수 있어 먼저 시도
        runCatching { setSetting("preview_status", "on") }
        sendCommand(MSG_RESET_VF, param = "none_force")
    }

    suspend fun stopLiveView() {
        runCatching { sendCommand(MSG_STOP_VF) }
    }

    suspend fun startRecording() {
        sendCommand(MSG_START_RECORD, timeoutMs = 10000L)
    }

    suspend fun stopRecording() {
        sendCommand(MSG_STOP_RECORD, timeoutMs = 12000L)
    }

    suspend fun getRecordingTimeSeconds(): Int {
        val resp = sendCommand(MSG_GET_RECORD_TIME)
        return resp.optInt("param", 0)
    }

    suspend fun takePhoto() {
        sendCommand(MSG_TAKE_PHOTO, timeoutMs = 10000L)
    }

    suspend fun stopTimelapsePhoto() {
        sendCommand(MSG_STOP_TIMELAPSE_PHOTO, timeoutMs = 10000L)
    }

    suspend fun formatSdCard() {
        sendCommand(MSG_FORMAT_SD, param = "D", timeoutMs = 20000L)
    }

    suspend fun deleteFile(remotePath: String) {
        sendCommand(MSG_DELETE_FILE, param = remotePath)
    }

    /**
     * TCP 1283/1282 명령으로 /tmp/fuse_d/DCIM 하위 사진·동영상 목록을 조회한다.
     * 썸네일 보조 파일(_thm.mp4, .THM)은 목록에서 제외하되 동영상의 썸네일 URL로 매핑한다.
     */
    suspend fun listMediaFiles(): List<YiMediaFile> {
        sendCommand(MSG_CD, param = "/tmp/fuse_d/DCIM")
        val rootListing = sendCommand(MSG_LIST_FILES, param = " -D -S", timeoutMs = 12000L)
        val folders = parseListingEntries(rootListing.optJSONArray("listing"))
            .map { it.first }
            .filter { it.endsWith("/") }
            .map { it.removeSuffix("/") }
            .sortedDescending()

        val result = mutableListOf<YiMediaFile>()
        for (folder in folders) {
            sendCommand(MSG_CD, param = "/tmp/fuse_d/DCIM/$folder")
            val listingResp = sendCommand(MSG_LIST_FILES, param = " -D -S", timeoutMs = 15000L)
            val entries = parseListingEntries(listingResp.optJSONArray("listing"))
            val allNames = entries.map { it.first }.toSet()

            for ((name, meta) in entries) {
                if (name.endsWith("/")) continue
                val lower = name.lowercase()
                // 보조 썸네일 파일은 독립 항목으로 표시하지 않음
                if (lower.endsWith(".thm") || lower.endsWith("_thm.mp4") || lower.endsWith(".sec")) {
                    continue
                }
                val type = when {
                    lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> MediaType.PHOTO
                    lower.endsWith(".mp4") || lower.endsWith(".mov") -> MediaType.VIDEO
                    else -> continue
                }
                val (sizeBytes, dateTime) = parseListingMeta(meta)
                val stem = name.substringBeforeLast('.')
                val thumbName = when (type) {
                    MediaType.PHOTO -> name
                    MediaType.VIDEO -> listOf("${stem}.THM", "${stem}.thm", "${stem}_thm.jpg")
                        .firstOrNull { it in allNames }
                }
                result.add(
                    YiMediaFile(
                        folder = folder,
                        name = name,
                        remotePath = "/tmp/fuse_d/DCIM/$folder/$name",
                        httpUrl = fileHttpUrl(folder, name),
                        thumbnailUrl = thumbName?.let { fileHttpUrl(folder, it) },
                        sizeBytes = sizeBytes,
                        dateTime = dateTime,
                        type = type
                    )
                )
            }
            // 카메라 부하 완화
            delay(30)
        }
        return result.sortedWith(compareByDescending<YiMediaFile> { it.dateTime }.thenByDescending { it.name })
    }

    internal fun parseListingEntries(array: JSONArray?): List<Pair<String, String>> {
        if (array == null) return emptyList()
        val list = mutableListOf<Pair<String, String>>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val keys = obj.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                list.add(name to obj.optString(name, ""))
            }
        }
        return list
    }

    internal fun parseListingMeta(meta: String): Pair<Long, String> {
        // 예: "2834512 bytes|2026-12-28 19:10:00" 또는 "2026-12-28 19:10:00"
        val parts = meta.split("|")
        return if (parts.size >= 2) {
            val bytes = parts[0].trim().substringBefore(" ").toLongOrNull() ?: 0L
            val date = parts[1].trim()
            bytes to date
        } else {
            0L to meta.trim()
        }
    }
}
