package com.prefree.yi1cam.viewmodel

import android.content.Context
import android.os.Build
import com.prefree.yi1cam.network.YiWifiBinder
import com.prefree.yi1cam.protocol.CaptureCategory
import com.prefree.yi1cam.protocol.YiBattery
import com.prefree.yi1cam.protocol.YiMediaFile
import com.prefree.yi1cam.protocol.YiProtocolClient
import com.prefree.yi1cam.protocol.YiSdSpace
import com.prefree.yi1cam.protocol.YiSettingLabels
import com.prefree.yi1cam.protocol.YiSettingOptionInfo
import com.prefree.yi1cam.protocol.YiShootMode
import com.prefree.yi1cam.service.YiForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

enum class ConnectionStatus {
    DISCONNECTED,
    CONNECTING_WIFI,
    CONNECTING_CAMERA,
    CONNECTED
}

data class YiUiState(
    val host: String = YiProtocolClient.DEFAULT_HOST,
    val wifiPassword: String = "1234567890",
    val status: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val battery: YiBattery? = null,
    val sdSpace: YiSdSpace? = null,
    val settings: Map<String, String> = emptyMap(),
    val timelapseVideoOptions: List<String> = listOf("0.5", "1", "2", "5", "10", "30", "60"),
    val timelapsePhotoOptions: List<String> = listOf("0.5 sec", "1.0 sec", "2.0 sec", "5.0 sec", "10.0 sec", "30.0 sec", "60.0 sec"),
    val isRecording: Boolean = false,
    val isTimelapsePhotoRunning: Boolean = false,
    val isPhotoCapturing: Boolean = false,
    val isSavingMedia: Boolean = false,
    val recordSeconds: Int = 0,
    val liveViewActive: Boolean = false,
    val liveViewNonce: Int = 0,
    val rtspUrl: String = "rtsp://192.168.42.1/live",
    val mediaFiles: List<YiMediaFile> = emptyList(),
    val isLoadingMedia: Boolean = false,
    val galleryDirty: Boolean = true,
    val pendingGalleryRefresh: Boolean = false,
    val downloadProgress: Map<String, Float> = emptyMap(),
    val activeOptionKey: String? = null,
    val activeOptions: YiSettingOptionInfo? = null,
    val isLoadingOptions: Boolean = false,
    val isBusy: Boolean = false,
    val bannerMessage: String? = null,
    val errorMessage: String? = null,
    val supportsAutoWifi: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
) {
    /** 촬영(녹화/타임랩스) 또는 SD카드 저장 진행 중 여부 */
    val isCaptureOrSaving: Boolean
        get() = isRecording || isTimelapsePhotoRunning || isPhotoCapturing || isSavingMedia

    val currentShootMode: YiShootMode
        get() {
            val sys = settings["system_mode"] ?: "record"
            val cap = settings["capture_mode"] ?: "precise quality"
            val tlVideo = settings["timelapse_video"] ?: "off"
            val recMode = settings["rec_mode"] ?: settings["record_mode"] ?: ""
            return if (sys == "record") {
                val isTl = (tlVideo.isNotBlank() && !tlVideo.equals("off", ignoreCase = true)) ||
                    recMode.contains("timelapse", ignoreCase = true)
                if (isTl) YiShootMode.TIMELAPSE_VIDEO else YiShootMode.VIDEO
            } else {
                when {
                    cap.contains("cont", ignoreCase = true) -> YiShootMode.TIMELAPSE_PHOTO
                    cap.contains("burst", ignoreCase = true) -> YiShootMode.BURST
                    cap.contains("self", ignoreCase = true) -> YiShootMode.TIMER
                    else -> YiShootMode.PHOTO
                }
            }
        }
}

/**
 * 프로세스 수명 주기 동안 카메라 연결, 포그라운드 서비스, 촬영 상태,
 * SD카드 저장 보호 및 유형·날짜별 다운로드를 유지하는 싱글톤 세션 매니저.
 */
class YiCameraSessionManager private constructor(private val appContext: Context) {

    companion object {
        @Volatile
        private var instance: YiCameraSessionManager? = null

        fun getInstance(context: Context): YiCameraSessionManager {
            return instance ?: synchronized(this) {
                instance ?: YiCameraSessionManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val wifiBinder = YiWifiBinder(appContext)
    private var client: YiProtocolClient? = null
    private var heartbeatJob: Job? = null
    private var recordTimerJob: Job? = null
    private var eventCollectorJob: Job? = null
    private var photoSaveGuardJob: Job? = null
    private var videoSaveGuardJob: Job? = null

    /** 세션 중 촬영된 파일명별 촬영 유형 기억 (타임랩스 동영상 등 정확 분류용) */
    private val capturedCategoryByFile = ConcurrentHashMap<String, CaptureCategory>()

    @Volatile
    private var lastStartedRecordCategory: CaptureCategory = CaptureCategory.VIDEO

    private val _uiState = MutableStateFlow(YiUiState())
    val uiState: StateFlow<YiUiState> = _uiState.asStateFlow()

    fun updateHost(newHost: String) {
        val trimmed = newHost.trim()
        _uiState.update {
            it.copy(
                host = trimmed,
                rtspUrl = "rtsp://$trimmed/live"
            )
        }
    }

    fun updateWifiPassword(password: String) {
        _uiState.update { it.copy(wifiPassword = password) }
    }

    fun clearBanner() {
        _uiState.update { it.copy(bannerMessage = null, errorMessage = null) }
    }

    private fun refreshServiceNotification() {
        val st = _uiState.value
        if (st.status != ConnectionStatus.CONNECTED) return
        val text = when {
            st.isRecording -> "● 녹화 중 ${YiSettingLabels.formatDuration(st.recordSeconds)} · 백그라운드 유지 중"
            st.isTimelapsePhotoRunning -> "● 타임랩스 촬영 중 · 백그라운드 유지 중"
            st.isPhotoCapturing || st.isSavingMedia -> "촬영 파일 SD카드 저장 중..."
            st.downloadProgress.isNotEmpty() -> {
                val pct = ((st.downloadProgress.values.average()) * 100).toInt().coerceIn(0, 100)
                "파일 다운로드 중 ($pct%) · 백그라운드 유지 중"
            }
            else -> {
                val bat = st.battery?.let { " · 배터리 ${it.level}%" }.orEmpty()
                "카메라 연결됨$bat · 백그라운드 유지 중"
            }
        }
        YiForegroundService.updateStatus(appContext, text)
    }

    fun connectWithAutoWifi() {
        scope.launch {
            _uiState.update {
                it.copy(
                    status = ConnectionStatus.CONNECTING_WIFI,
                    errorMessage = null,
                    bannerMessage = "YDXJ_ 카메라 Wi-Fi를 찾는 중..."
                )
            }
            try {
                wifiBinder.requestYiWifiNetwork(_uiState.value.wifiPassword)
                delay(400)
                connectCameraInternal()
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        status = ConnectionStatus.DISCONNECTED,
                        bannerMessage = null,
                        errorMessage = e.message ?: "Wi-Fi 자동 연결에 실패했습니다."
                    )
                }
            }
        }
    }

    fun connectCameraDirect() {
        scope.launch {
            wifiBinder.bindExistingWifiIfPresent()
            connectCameraInternal()
        }
    }

    private suspend fun connectCameraInternal() {
        val host = _uiState.value.host.ifBlank { YiProtocolClient.DEFAULT_HOST }
        _uiState.update {
            it.copy(
                status = ConnectionStatus.CONNECTING_CAMERA,
                rtspUrl = "rtsp://$host/live",
                errorMessage = null,
                bannerMessage = "카메라($host)에 연결하는 중..."
            )
        }

        cleanupSession(releaseWifi = false, stopService = false)
        val newClient = YiProtocolClient(
            host = host,
            socketFactory = wifiBinder.currentSocketFactory()
        )
        client = newClient

        try {
            newClient.connect()
            observeCameraEvents(newClient)

            runCatching { YiForegroundService.start(appContext, "카메라 연결 및 동기화 중...") }
            runCatching { newClient.syncClock() }

            val allSettings = runCatching { newClient.getAllSettings() }.getOrDefault(linkedMapOf())
            val battery = runCatching { newClient.getBattery() }.getOrNull()
            val sdSpace = runCatching { newClient.getSdSpace() }.getOrNull()
            val isRec = allSettings["app_status"] == "record"
            val isTlPhoto = allSettings["precise_cont_capturing"] == "on"

            // 타임랩스 영상/사진 허용 간격 옵션을 카메라에서 동적으로 미리 읽어둔다.
            val tlVideoOpts = fetchTimelapseVideoOptions(newClient)
            val tlPhotoOpts = fetchTimelapsePhotoOptions(newClient)

            val vfOk = runCatching { newClient.startLiveView() }.isSuccess

            _uiState.update {
                it.copy(
                    status = ConnectionStatus.CONNECTED,
                    settings = allSettings,
                    timelapseVideoOptions = tlVideoOpts,
                    timelapsePhotoOptions = tlPhotoOpts,
                    battery = battery,
                    sdSpace = sdSpace,
                    isRecording = isRec,
                    isTimelapsePhotoRunning = isTlPhoto,
                    isPhotoCapturing = false,
                    isSavingMedia = false,
                    galleryDirty = true,
                    pendingGalleryRefresh = false,
                    liveViewActive = vfOk,
                    liveViewNonce = it.liveViewNonce + 1,
                    bannerMessage = "카메라 연결 및 시간 동기화 완료 (백그라운드 유지 활성화)"
                )
            }
            refreshServiceNotification()

            startHeartbeat(newClient)
            if (isRec) {
                val secs = runCatching { newClient.getRecordingTimeSeconds() }.getOrDefault(0)
                startRecordTimer(secs)
            }
        } catch (e: Exception) {
            cleanupSession(releaseWifi = false, stopService = true)
            _uiState.update {
                it.copy(
                    status = ConnectionStatus.DISCONNECTED,
                    liveViewActive = false,
                    bannerMessage = null,
                    errorMessage = "카메라 연결 실패: ${e.message ?: "Wi-Fi(YDXJ_*) 연결을 확인하세요."}"
                )
            }
        }
    }

    private suspend fun fetchTimelapseVideoOptions(active: YiProtocolClient): List<String> {
        val fromCam = runCatching { active.getSettingOptions("timelapse_video").options }
            .getOrDefault(emptyList())
            .filter { !it.equals("off", ignoreCase = true) && it.isNotBlank() }
        return if (fromCam.isNotEmpty()) fromCam else listOf("0.5", "1", "2", "5", "10", "30", "60")
    }

    private suspend fun fetchTimelapsePhotoOptions(active: YiProtocolClient): List<String> {
        val fromCam = runCatching { active.getSettingOptions("precise_cont_time").options }
            .getOrDefault(emptyList())
            .filter { it.isNotBlank() }
        return if (fromCam.isNotEmpty()) {
            fromCam
        } else {
            listOf("0.5 sec", "1.0 sec", "2.0 sec", "5.0 sec", "10.0 sec", "30.0 sec", "60.0 sec")
        }
    }

    fun disconnect() {
        scope.launch {
            val active = client
            if (active != null) {
                runCatching { active.disconnect() }
            }
            cleanupSession(releaseWifi = true, stopService = true)
            _uiState.update {
                it.copy(
                    status = ConnectionStatus.DISCONNECTED,
                    liveViewActive = false,
                    isRecording = false,
                    isTimelapsePhotoRunning = false,
                    isPhotoCapturing = false,
                    isSavingMedia = false,
                    pendingGalleryRefresh = false,
                    recordSeconds = 0,
                    bannerMessage = "카메라 연결이 해제되었습니다."
                )
            }
        }
    }

    private fun observeCameraEvents(activeClient: YiProtocolClient) {
        eventCollectorJob?.cancel()
        eventCollectorJob = scope.launch {
            launch {
                activeClient.notifications.collect { note ->
                    when (note.type) {
                        "vf_start" -> {
                            _uiState.update {
                                it.copy(
                                    liveViewActive = true,
                                    liveViewNonce = it.liveViewNonce + 1
                                )
                            }
                        }
                        "vf_stop" -> {
                            _uiState.update { it.copy(liveViewActive = false) }
                        }
                        "start_video_record" -> {
                            val st = _uiState.value
                            lastStartedRecordCategory = if (st.currentShootMode == YiShootMode.TIMELAPSE_VIDEO) {
                                CaptureCategory.TIMELAPSE_VIDEO
                            } else {
                                CaptureCategory.VIDEO
                            }
                            _uiState.update {
                                it.copy(
                                    isRecording = true,
                                    isSavingMedia = false,
                                    bannerMessage = "녹화를 시작했습니다."
                                )
                            }
                            startRecordTimer(0)
                            refreshServiceNotification()
                        }
                        "video_record_complete" -> {
                            note.param?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let { fname ->
                                capturedCategoryByFile[fname] = lastStartedRecordCategory
                            }
                            onVideoRecordSaved()
                        }
                        "start_photo_capture" -> {
                            // 타임랩스 사진 진행 중에는 중지 버튼을 막지 않도록 isPhotoCapturing을 켜지 않는다!
                            if (!_uiState.value.isTimelapsePhotoRunning) {
                                _uiState.update { it.copy(isPhotoCapturing = true) }
                                refreshServiceNotification()
                            }
                        }
                        "photo_taken" -> {
                            val fname = note.param?.substringAfterLast('/')
                            if (!fname.isNullOrBlank()) {
                                val cat = when (_uiState.value.currentShootMode) {
                                    YiShootMode.TIMELAPSE_PHOTO -> CaptureCategory.TIMELAPSE_PHOTO
                                    YiShootMode.BURST -> CaptureCategory.BURST
                                    else -> CaptureCategory.PHOTO
                                }
                                capturedCategoryByFile[fname] = cat
                            }
                            if (_uiState.value.isTimelapsePhotoRunning) {
                                _uiState.update {
                                    it.copy(
                                        galleryDirty = true,
                                        bannerMessage = if (fname != null) "타임랩스 촬영 저장: $fname" else "타임랩스 촬영 중..."
                                    )
                                }
                            } else {
                                onPhotoSaved(note.param)
                            }
                        }
                        "precise_cont_complete" -> {
                            _uiState.update {
                                it.copy(
                                    isTimelapsePhotoRunning = false,
                                    isPhotoCapturing = false,
                                    isBusy = false,
                                    galleryDirty = true,
                                    bannerMessage = "타임랩스 사진 촬영이 저장·종료되었습니다."
                                )
                            }
                            refreshServiceNotification()
                            refreshSpace()
                            maybeRunPendingGalleryRefresh()
                        }
                        "card_removed" -> {
                            _uiState.update { it.copy(errorMessage = "SD카드가 분리되었습니다.") }
                        }
                        "card_insert" -> {
                            _uiState.update {
                                it.copy(
                                    galleryDirty = true,
                                    bannerMessage = "SD카드가 인식되었습니다."
                                )
                            }
                            refreshSpace()
                        }
                    }
                }
            }
            launch {
                activeClient.disconnected.collect { reason ->
                    if (client === activeClient) {
                        cleanupSession(releaseWifi = false, stopService = true)
                        _uiState.update {
                            it.copy(
                                status = ConnectionStatus.DISCONNECTED,
                                liveViewActive = false,
                                isRecording = false,
                                isTimelapsePhotoRunning = false,
                                isPhotoCapturing = false,
                                isSavingMedia = false,
                                pendingGalleryRefresh = false,
                                recordSeconds = 0,
                                errorMessage = reason
                            )
                        }
                    }
                }
            }
        }
    }

    private fun onPhotoSaved(path: String?) {
        photoSaveGuardJob?.cancel()
        photoSaveGuardJob = null
        val fileName = path?.substringAfterLast('/')
        _uiState.update {
            it.copy(
                isPhotoCapturing = false,
                isBusy = false,
                galleryDirty = true,
                bannerMessage = if (fileName != null) "사진 저장 완료: $fileName" else "사진이 SD카드에 저장되었습니다."
            )
        }
        refreshServiceNotification()
        refreshSpace()
        maybeRunPendingGalleryRefresh()
    }

    private fun onVideoRecordSaved() {
        videoSaveGuardJob?.cancel()
        videoSaveGuardJob = null
        stopRecordTimer()
        _uiState.update {
            it.copy(
                isRecording = false,
                isSavingMedia = false,
                isBusy = false,
                recordSeconds = 0,
                galleryDirty = true,
                bannerMessage = "녹화가 SD카드에 안전하게 저장되었습니다."
            )
        }
        refreshServiceNotification()
        refreshStatusAndRestartVf()
        maybeRunPendingGalleryRefresh()
    }

    private fun maybeRunPendingGalleryRefresh() {
        if (!_uiState.value.pendingGalleryRefresh) return
        if (_uiState.value.isCaptureOrSaving) return
        scope.launch {
            delay(450)
            if (!_uiState.value.isCaptureOrSaving && _uiState.value.pendingGalleryRefresh) {
                _uiState.update { it.copy(pendingGalleryRefresh = false) }
                refreshGalleryInternal()
            }
        }
    }

    private fun startHeartbeat(activeClient: YiProtocolClient) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && client === activeClient && activeClient.isConnected) {
                delay(15_000L)
                if (_uiState.value.isPhotoCapturing || _uiState.value.isSavingMedia) continue
                runCatching { activeClient.getBattery(timeoutMs = 3000L) }.onSuccess { bat ->
                    _uiState.update { it.copy(battery = bat) }
                    refreshServiceNotification()
                }
            }
        }
    }

    private fun startRecordTimer(initialSeconds: Int) {
        recordTimerJob?.cancel()
        _uiState.update { it.copy(recordSeconds = initialSeconds) }
        recordTimerJob = scope.launch {
            while (isActive && _uiState.value.isRecording) {
                delay(1000L)
                _uiState.update { it.copy(recordSeconds = it.recordSeconds + 1) }
                refreshServiceNotification()
            }
        }
    }

    private fun stopRecordTimer() {
        recordTimerJob?.cancel()
        recordTimerJob = null
    }

    fun restartLiveView() {
        val active = client ?: return
        if (_uiState.value.isPhotoCapturing || _uiState.value.isSavingMedia) return
        scope.launch {
            runCatching { active.startLiveView() }
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            liveViewActive = true,
                            liveViewNonce = it.liveViewNonce + 1,
                            bannerMessage = "라이브뷰를 다시 연결했습니다."
                        )
                    }
                }
                .onFailure { e ->
                    _uiState.update { it.copy(errorMessage = "라이브뷰 시작 실패: ${e.message}") }
                }
        }
    }

    /**
     * 카메라에 rec_mode 또는 record_mode 키가 있으면 타임랩스/일반 동영상 모드를 맞춰 준다.
     */
    private suspend fun configureRecModeIfSupported(active: YiProtocolClient, timelapse: Boolean) {
        for (key in listOf("rec_mode", "record_mode")) {
            val info = runCatching { active.getSettingOptions(key) }.getOrNull() ?: continue
            if (info.permission != "settable" || info.options.isEmpty()) continue
            val chosen = if (timelapse) {
                info.options.firstOrNull { it.contains("timelapse", ignoreCase = true) }
            } else {
                info.options.firstOrNull { it.equals("record", ignoreCase = true) }
                    ?: info.options.firstOrNull { !it.contains("timelapse", ignoreCase = true) && !it.contains("loop", ignoreCase = true) }
            }
            if (chosen != null) {
                runCatching { active.setSetting(key, chosen) }
            }
        }
    }

    fun selectShootMode(mode: YiShootMode) {
        val active = client ?: return
        if (_uiState.value.isCaptureOrSaving) {
            _uiState.update { it.copy(errorMessage = "촬영 또는 저장 중에는 모드를 변경할 수 없습니다.") }
            return
        }
        scope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null) }
            try {
                active.setSetting("system_mode", mode.systemMode)
                when (mode) {
                    YiShootMode.VIDEO -> {
                        configureRecModeIfSupported(active, timelapse = false)
                        runCatching { active.setSetting("timelapse_video", "off") }
                    }
                    YiShootMode.TIMELAPSE_VIDEO -> {
                        // 루프 녹화가 켜져 있으면 타임랩스 영상 설정이 -14로 거부될 수 있어 먼저 끈다.
                        runCatching { active.setSetting("loop_record", "off") }
                        runCatching { active.setSetting("loop_rec", "off") }
                        configureRecModeIfSupported(active, timelapse = true)

                        val options = fetchTimelapseVideoOptions(active)
                        val current = _uiState.value.settings["timelapse_video"]
                        val target = if (!current.isNullOrBlank() && !current.equals("off", ignoreCase = true) && current in options) {
                            current
                        } else {
                            options.firstOrNull { it == "1" || it.startsWith("1 ") || it.startsWith("1.") }
                                ?: options.firstOrNull()
                                ?: "1"
                        }
                        active.setSetting("timelapse_video", target)
                        _uiState.update { it.copy(timelapseVideoOptions = options) }
                    }
                    YiShootMode.TIMELAPSE_PHOTO -> {
                        mode.captureMode?.let { active.setSetting("capture_mode", it) }
                        val photoOpts = fetchTimelapsePhotoOptions(active)
                        _uiState.update { it.copy(timelapsePhotoOptions = photoOpts) }
                    }
                    else -> {
                        mode.captureMode?.let { active.setSetting("capture_mode", it) }
                    }
                }
                val updated = active.getAllSettings()
                runCatching { active.startLiveView() }
                _uiState.update {
                    it.copy(
                        settings = updated,
                        isBusy = false,
                        liveViewActive = true,
                        liveViewNonce = it.liveViewNonce + 1,
                        bannerMessage = "${mode.labelKo} 모드로 전환했습니다."
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isBusy = false, errorMessage = e.message ?: "모드 전환 실패")
                }
            }
        }
    }

    /**
     * 타임랩스 영상 간격(timelapse_video)을 카메라 선행 조건(system_mode, loop_record, rec_mode)과 함께 안전하게 설정.
     */
    fun setTimelapseVideoInterval(interval: String) {
        val active = client ?: return
        if (_uiState.value.isCaptureOrSaving) {
            _uiState.update { it.copy(errorMessage = "촬영 중에는 간격을 변경할 수 없습니다.") }
            return
        }
        scope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null) }
            try {
                runCatching { active.setSetting("system_mode", "record") }
                runCatching { active.setSetting("loop_record", "off") }
                runCatching { active.setSetting("loop_rec", "off") }
                configureRecModeIfSupported(active, timelapse = !interval.equals("off", ignoreCase = true))

                // 카메라가 허용하는 실제 옵션 문자열로 매칭 시도
                val realOpts = runCatching { active.getSettingOptions("timelapse_video").options }
                    .getOrDefault(emptyList())
                val resolved = if (realOpts.isEmpty() || interval in realOpts) {
                    interval
                } else {
                    realOpts.firstOrNull { it.trim().startsWith(interval.trim()) } ?: interval
                }
                active.setSetting("timelapse_video", resolved)
                val updated = active.getAllSettings()
                _uiState.update {
                    it.copy(
                        settings = updated,
                        isBusy = false,
                        bannerMessage = "타임랩스 영상 간격을 ${YiSettingLabels.labelForValue(resolved)}로 설정했습니다."
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isBusy = false, errorMessage = "타임랩스 영상 간격 설정 실패: ${e.message}")
                }
            }
        }
    }

    /**
     * 타임랩스 사진 간격(precise_cont_time)을 안전하게 설정.
     */
    fun setTimelapsePhotoInterval(interval: String) {
        val active = client ?: return
        if (_uiState.value.isCaptureOrSaving) {
            _uiState.update { it.copy(errorMessage = "촬영 중에는 간격을 변경할 수 없습니다.") }
            return
        }
        scope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null) }
            try {
                runCatching { active.setSetting("system_mode", "capture") }
                runCatching { active.setSetting("capture_mode", "precise quality cont.") }
                active.setSetting("precise_cont_time", interval)
                val updated = active.getAllSettings()
                _uiState.update {
                    it.copy(
                        settings = updated,
                        isBusy = false,
                        bannerMessage = "타임랩스 사진 간격을 ${YiSettingLabels.labelForValue(interval)}로 설정했습니다."
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isBusy = false, errorMessage = "타임랩스 사진 간격 설정 실패: ${e.message}")
                }
            }
        }
    }

    fun triggerShutter() {
        val active = client ?: return
        val state = _uiState.value

        // 1순위: 현재 녹화 중이면 모드/상태와 무관하게 무조건 즉시 녹화 중지(514) 실행!
        if (state.isRecording) {
            stopRecordingReliably(active)
            return
        }

        // 2순위: 현재 타임랩스 사진 진행 중이면 무조건 즉시 타임랩스 중지(770 -> 폴백 514) 실행!
        if (state.isTimelapsePhotoRunning) {
            stopTimelapsePhotoReliably(active)
            return
        }

        // 3순위: 단일 사진/영상 저장 마무리 중에는 중복 셔터 방지
        if (state.isPhotoCapturing || state.isSavingMedia) {
            _uiState.update { it.copy(bannerMessage = "이전 촬영 파일을 SD카드에 저장하는 중입니다...") }
            return
        }

        scope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null) }
            try {
                val mode = state.currentShootMode
                when {
                    mode == YiShootMode.VIDEO || mode == YiShootMode.TIMELAPSE_VIDEO -> {
                        lastStartedRecordCategory = if (mode == YiShootMode.TIMELAPSE_VIDEO) {
                            CaptureCategory.TIMELAPSE_VIDEO
                        } else {
                            CaptureCategory.VIDEO
                        }
                        active.startRecording()
                        _uiState.update {
                            it.copy(
                                isRecording = true,
                                isBusy = false,
                                bannerMessage = if (mode == YiShootMode.TIMELAPSE_VIDEO) {
                                    "타임랩스 영상 녹화를 시작했습니다."
                                } else {
                                    "녹화를 시작했습니다."
                                }
                            )
                        }
                        startRecordTimer(0)
                        refreshServiceNotification()
                    }
                    mode == YiShootMode.TIMELAPSE_PHOTO -> {
                        active.takePhoto()
                        _uiState.update {
                            it.copy(
                                isTimelapsePhotoRunning = true,
                                isPhotoCapturing = false,
                                isBusy = false,
                                bannerMessage = "타임랩스 사진 촬영을 시작했습니다."
                            )
                        }
                        refreshServiceNotification()
                    }
                    else -> {
                        _uiState.update {
                            it.copy(
                                isPhotoCapturing = true,
                                isBusy = false,
                                bannerMessage = "사진 촬영 및 SD카드 저장 중..."
                            )
                        }
                        refreshServiceNotification()
                        active.takePhoto()

                        val timerExtraMs = if (mode == YiShootMode.TIMER) {
                            val sec = state.settings["precise_selftime"]
                                ?.filter { it.isDigit() }
                                ?.toLongOrNull() ?: 5L
                            sec * 1000L
                        } else {
                            0L
                        }
                        photoSaveGuardJob?.cancel()
                        photoSaveGuardJob = scope.launch {
                            delay(8000L + timerExtraMs)
                            if (_uiState.value.isPhotoCapturing) {
                                onPhotoSaved(null)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        isPhotoCapturing = false,
                        isSavingMedia = false,
                        errorMessage = e.message ?: "촬영 명령 실패"
                    )
                }
                refreshServiceNotification()
            }
        }
    }

    private fun stopRecordingReliably(active: YiProtocolClient) {
        scope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    isSavingMedia = true,
                    errorMessage = null,
                    bannerMessage = "녹화 중지 및 SD카드 저장 중..."
                )
            }
            refreshServiceNotification()
            val stopRes = runCatching { active.stopRecording() }
            if (stopRes.isSuccess) {
                // 514 성공 시 즉시 녹화 상태를 해제하고, video_record_complete가 안 와도 2초 후 저장 완료 처리
                stopRecordTimer()
                _uiState.update {
                    it.copy(
                        isRecording = false,
                        isBusy = false,
                        recordSeconds = 0,
                        galleryDirty = true
                    )
                }
                videoSaveGuardJob?.cancel()
                videoSaveGuardJob = scope.launch {
                    delay(2000L)
                    if (_uiState.value.isSavingMedia) {
                        onVideoRecordSaved()
                    }
                }
            } else {
                // 514가 오류(-14 등)를 반환한 경우 실제 카메라 app_status를 확인해 상태 꼬임을 자동 복구
                val realSettings = runCatching { active.getAllSettings() }.getOrNull()
                val stillRec = realSettings?.get("app_status") == "record"
                if (!stillRec) {
                    onVideoRecordSaved()
                } else {
                    // 한 번 더 514 재시도
                    val retry = runCatching { active.stopRecording() }
                    if (retry.isSuccess) {
                        onVideoRecordSaved()
                    } else {
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                isSavingMedia = false,
                                errorMessage = "녹화 중지 실패: ${stopRes.exceptionOrNull()?.message ?: "다시 시도해 주세요."}"
                            )
                        }
                        refreshServiceNotification()
                    }
                }
            }
        }
    }

    private fun stopTimelapsePhotoReliably(active: YiProtocolClient) {
        scope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    errorMessage = null,
                    bannerMessage = "타임랩스 사진 촬영을 중지하는 중..."
                )
            }
            val res770 = runCatching { active.stopTimelapsePhoto() }
            if (res770.isFailure) {
                // 일부 펌웨어 폴백: 514 시도
                runCatching { active.stopRecording() }
            }
            val updated = runCatching { active.getAllSettings() }.getOrNull()
            val stillRunning = updated?.get("precise_cont_capturing") == "on"
            _uiState.update {
                it.copy(
                    settings = updated ?: it.settings,
                    isTimelapsePhotoRunning = stillRunning,
                    isPhotoCapturing = false,
                    isBusy = false,
                    galleryDirty = true,
                    bannerMessage = if (!stillRunning) "타임랩스 사진 촬영을 중지했습니다." else null,
                    errorMessage = if (stillRunning) "타임랩스 중지에 실패했습니다. 다시 눌러주세요." else null
                )
            }
            refreshServiceNotification()
            if (!stillRunning) {
                refreshSpace()
                maybeRunPendingGalleryRefresh()
            }
        }
    }

    fun onGalleryTabOpened() {
        val state = _uiState.value
        if (state.status != ConnectionStatus.CONNECTED) return

        when {
            state.isRecording || state.isTimelapsePhotoRunning -> {
                _uiState.update {
                    it.copy(
                        bannerMessage = "촬영 중에는 SD카드 저장 보호를 위해 갤러리 새로고침이 대기됩니다."
                    )
                }
            }
            state.isPhotoCapturing || state.isSavingMedia -> {
                _uiState.update {
                    it.copy(
                        pendingGalleryRefresh = true,
                        bannerMessage = "촬영한 사진/영상을 SD카드에 저장 중입니다. 완료 후 자동으로 목록을 불러옵니다."
                    )
                }
            }
            (state.galleryDirty || state.mediaFiles.isEmpty()) && !state.isLoadingMedia -> {
                refreshGallery()
            }
        }
    }

    fun stopCaptureAndRefreshGallery() {
        val state = _uiState.value
        if (!state.isRecording && !state.isTimelapsePhotoRunning) {
            refreshGallery()
            return
        }
        _uiState.update { it.copy(pendingGalleryRefresh = true) }
        triggerShutter()
    }

    fun refreshGallery() {
        val state = _uiState.value
        if (state.isRecording || state.isTimelapsePhotoRunning) {
            _uiState.update {
                it.copy(errorMessage = "녹화/타임랩스 촬영 중에는 SD카드 보호를 위해 목록을 조회할 수 없습니다.")
            }
            return
        }
        if (state.isPhotoCapturing || state.isSavingMedia) {
            _uiState.update {
                it.copy(
                    pendingGalleryRefresh = true,
                    bannerMessage = "사진/영상 저장이 끝나면 자동으로 갤러리를 새로고침합니다."
                )
            }
            return
        }
        scope.launch {
            refreshGalleryInternal()
        }
    }

    private suspend fun refreshGalleryInternal() {
        val active = client ?: return
        if (_uiState.value.isLoadingMedia || _uiState.value.isCaptureOrSaving) return
        _uiState.update { it.copy(isLoadingMedia = true, errorMessage = null) }
        val tcpFiles = runCatching { active.listMediaFiles() }.getOrNull()
        val rawFiles = if (!tcpFiles.isNullOrEmpty()) {
            tcpFiles
        } else {
            runCatching { wifiBinder.listMediaFilesViaHttp(_uiState.value.host) }
                .getOrDefault(tcpFiles ?: emptyList())
        }
        // 세션 중 촬영된 유형 정보(예: 타임랩스 동영상)를 파일 항목에 반영
        val enriched = rawFiles.map { f ->
            val cat = CaptureCategory.infer(f.name, f.type, capturedCategoryByFile[f.name])
            f.copy(category = cat)
        }
        _uiState.update {
            it.copy(
                mediaFiles = enriched,
                isLoadingMedia = false,
                galleryDirty = false,
                pendingGalleryRefresh = false,
                bannerMessage = "파일 ${enriched.size}개를 불러왔습니다."
            )
        }
    }

    fun syncClockNow() {
        val active = client ?: return
        if (_uiState.value.isCaptureOrSaving) {
            _uiState.update { it.copy(errorMessage = "촬영 중에는 시간을 변경할 수 없습니다.") }
            return
        }
        scope.launch {
            runCatching {
                active.syncClock()
                active.getAllSettings()
            }.onSuccess { updated ->
                _uiState.update {
                    it.copy(
                        settings = updated,
                        bannerMessage = "카메라 시계를 현재 스마트폰 시간으로 맞췄습니다."
                    )
                }
            }.onFailure { e ->
                _uiState.update { it.copy(errorMessage = "시간 동기화 실패: ${e.message}") }
            }
        }
    }

    fun openSettingPicker(key: String) {
        val active = client ?: return
        if (_uiState.value.isCaptureOrSaving) {
            _uiState.update { it.copy(errorMessage = "촬영 또는 저장 중에는 설정을 변경할 수 없습니다.") }
            return
        }
        scope.launch {
            _uiState.update {
                it.copy(
                    activeOptionKey = key,
                    activeOptions = null,
                    isLoadingOptions = true,
                    errorMessage = null
                )
            }
            runCatching { active.getSettingOptions(key) }
                .onSuccess { info ->
                    _uiState.update { it.copy(activeOptions = info, isLoadingOptions = false) }
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(
                            activeOptionKey = null,
                            isLoadingOptions = false,
                            errorMessage = "옵션 조회 실패: ${e.message}"
                        )
                    }
                }
        }
    }

    fun dismissSettingPicker() {
        _uiState.update { it.copy(activeOptionKey = null, activeOptions = null, isLoadingOptions = false) }
    }

    fun applySetting(key: String, value: String) {
        if (key == "timelapse_video") {
            dismissSettingPicker()
            setTimelapseVideoInterval(value)
            return
        }
        if (key == "precise_cont_time") {
            dismissSettingPicker()
            setTimelapsePhotoInterval(value)
            return
        }
        val active = client ?: return
        scope.launch {
            _uiState.update { it.copy(isBusy = true, activeOptionKey = null, activeOptions = null) }
            try {
                active.setSetting(key, value)
                val updated = active.getAllSettings()
                _uiState.update {
                    it.copy(
                        settings = updated,
                        isBusy = false,
                        bannerMessage = "설정이 변경되었습니다."
                    )
                }
                if (key == "video_resolution" || key == "video_standard" || key == "preview_status" || key == "dual_stream_status") {
                    runCatching { active.startLiveView() }
                    _uiState.update { it.copy(liveViewNonce = it.liveViewNonce + 1) }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isBusy = false, errorMessage = e.message ?: "설정 변경 실패")
                }
            }
        }
    }

    fun downloadMedia(media: YiMediaFile) {
        if (_uiState.value.isCaptureOrSaving) {
            _uiState.update { it.copy(errorMessage = "촬영 중에는 다운로드할 수 없습니다. 촬영을 마친 뒤 시도해 주세요.") }
            return
        }
        scope.launch {
            downloadSingleInternal(media)
        }
    }

    fun downloadMultipleMedia(files: List<YiMediaFile>) {
        if (files.isEmpty()) return
        if (_uiState.value.isCaptureOrSaving) {
            _uiState.update { it.copy(errorMessage = "촬영 중에는 다운로드할 수 없습니다.") }
            return
        }
        scope.launch {
            var successCount = 0
            for (media in files) {
                if (_uiState.value.status != ConnectionStatus.CONNECTED || _uiState.value.isCaptureOrSaving) {
                    break
                }
                if (downloadSingleInternal(media, silentBanner = true)) {
                    successCount++
                }
            }
            _uiState.update {
                it.copy(bannerMessage = "유형·날짜별 폴더로 ${successCount}/${files.size}개 저장 완료")
            }
        }
    }

    private suspend fun downloadSingleInternal(media: YiMediaFile, silentBanner: Boolean = false): Boolean {
        _uiState.update {
            it.copy(
                downloadProgress = it.downloadProgress + (media.remotePath to 0.01f),
                errorMessage = null
            )
        }
        refreshServiceNotification()
        return try {
            val savedPath = wifiBinder.downloadToGallery(media) { progress ->
                _uiState.update {
                    it.copy(downloadProgress = it.downloadProgress + (media.remotePath to progress))
                }
                refreshServiceNotification()
            }
            _uiState.update {
                it.copy(
                    downloadProgress = it.downloadProgress - media.remotePath,
                    bannerMessage = if (silentBanner) it.bannerMessage else "저장 완료: $savedPath"
                )
            }
            refreshServiceNotification()
            true
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    downloadProgress = it.downloadProgress - media.remotePath,
                    errorMessage = "다운로드 실패 (${media.name}): ${e.message}"
                )
            }
            refreshServiceNotification()
            false
        }
    }

    fun deleteMedia(media: YiMediaFile) {
        val active = client ?: return
        if (_uiState.value.isCaptureOrSaving) {
            _uiState.update { it.copy(errorMessage = "촬영 중에는 파일을 삭제할 수 없습니다.") }
            return
        }
        scope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null) }
            try {
                active.deleteFile(media.remotePath)
                _uiState.update {
                    it.copy(
                        mediaFiles = it.mediaFiles.filterNot { f -> f.remotePath == media.remotePath },
                        isBusy = false,
                        bannerMessage = "${media.name} 파일을 삭제했습니다."
                    )
                }
                refreshSpace()
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isBusy = false, errorMessage = "삭제 실패: ${e.message}")
                }
            }
        }
    }

    fun formatSdCard() {
        val active = client ?: return
        if (_uiState.value.isCaptureOrSaving) {
            _uiState.update { it.copy(errorMessage = "촬영 중에는 SD카드를 포맷할 수 없습니다.") }
            return
        }
        scope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null) }
            try {
                active.formatSdCard()
                val space = runCatching { active.getSdSpace() }.getOrNull()
                _uiState.update {
                    it.copy(
                        mediaFiles = emptyList(),
                        sdSpace = space,
                        galleryDirty = false,
                        isBusy = false,
                        bannerMessage = "SD카드 포맷이 완료되었습니다."
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isBusy = false, errorMessage = "SD카드 포맷 실패: ${e.message}")
                }
            }
        }
    }

    private fun refreshSpace() {
        val active = client ?: return
        scope.launch {
            runCatching { active.getSdSpace() }.onSuccess { space ->
                _uiState.update { it.copy(sdSpace = space) }
            }
        }
    }

    private fun refreshStatusAndRestartVf() {
        val active = client ?: return
        scope.launch {
            delay(350)
            runCatching { active.getSdSpace() }.onSuccess { space ->
                _uiState.update { it.copy(sdSpace = space) }
            }
            runCatching { active.startLiveView() }.onSuccess {
                _uiState.update {
                    it.copy(
                        liveViewActive = true,
                        liveViewNonce = it.liveViewNonce + 1
                    )
                }
            }
        }
    }

    private fun cleanupSession(releaseWifi: Boolean, stopService: Boolean) {
        heartbeatJob?.cancel()
        heartbeatJob = null
        photoSaveGuardJob?.cancel()
        photoSaveGuardJob = null
        videoSaveGuardJob?.cancel()
        videoSaveGuardJob = null
        stopRecordTimer()
        eventCollectorJob?.cancel()
        eventCollectorJob = null
        client?.close()
        client = null
        if (releaseWifi) {
            wifiBinder.releaseNetworkRequest()
        }
        if (stopService) {
            YiForegroundService.stop(appContext)
        }
    }
}
