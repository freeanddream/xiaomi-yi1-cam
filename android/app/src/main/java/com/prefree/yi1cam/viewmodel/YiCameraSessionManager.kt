package com.prefree.yi1cam.viewmodel

import android.content.Context
import android.os.Build
import com.prefree.yi1cam.network.YiWifiBinder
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
            return if (sys == "record") {
                if (tlVideo != "off" && tlVideo.isNotBlank()) YiShootMode.TIMELAPSE_VIDEO else YiShootMode.VIDEO
            } else {
                when (cap) {
                    "precise quality cont." -> YiShootMode.TIMELAPSE_PHOTO
                    "burst quality" -> YiShootMode.BURST
                    "precise self quality" -> YiShootMode.TIMER
                    else -> YiShootMode.PHOTO
                }
            }
        }
}

/**
 * 프로세스 수명 주기 동안 카메라 연결, 포그라운드 서비스, 촬영 상태,
 * SD카드 저장 보호 및 다운로드를 유지하는 싱글톤 세션 매니저.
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

            // 연결 직후 포그라운드 서비스 시작 (백그라운드 전환·화면 꺼짐에도 연결/촬영 유지)
            runCatching { YiForegroundService.start(appContext, "카메라 연결 및 동기화 중...") }

            runCatching { newClient.syncClock() }

            val allSettings = runCatching { newClient.getAllSettings() }.getOrDefault(linkedMapOf())
            val battery = runCatching { newClient.getBattery() }.getOrNull()
            val sdSpace = runCatching { newClient.getSdSpace() }.getOrNull()
            val isRec = allSettings["app_status"] == "record"
            val isTlPhoto = allSettings["precise_cont_capturing"] == "on"
            val vfOk = runCatching { newClient.startLiveView() }.isSuccess

            _uiState.update {
                it.copy(
                    status = ConnectionStatus.CONNECTED,
                    settings = allSettings,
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
                            onVideoRecordSaved()
                        }
                        "start_photo_capture" -> {
                            _uiState.update { it.copy(isPhotoCapturing = true) }
                            refreshServiceNotification()
                        }
                        "photo_taken" -> {
                            onPhotoSaved(note.param)
                        }
                        "precise_cont_complete" -> {
                            _uiState.update {
                                it.copy(
                                    isTimelapsePhotoRunning = false,
                                    isPhotoCapturing = false,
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
            // 카메라가 FAT32 파일시스템 flush를 마무리할 수 있도록 짧게 대기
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
                // 사진 저장 직전/직후 간섭을 줄이기 위해 사진 캡처 중에는 잠시 건너뜀
                if (_uiState.value.isPhotoCapturing) continue
                runCatching { activeClient.getBattery() }.onSuccess { bat ->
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
                        runCatching { active.setSetting("timelapse_video", "off") }
                    }
                    YiShootMode.TIMELAPSE_VIDEO -> {
                        val current = _uiState.value.settings["timelapse_video"]
                        if (current.isNullOrBlank() || current == "off") {
                            active.setSetting("timelapse_video", "1")
                        }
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

    fun triggerShutter() {
        val active = client ?: return
        val state = _uiState.value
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
                        if (state.isRecording) {
                            // 녹화 중지 -> video_record_complete 도착 전까지 SD카드 저장 보호 상태 유지
                            _uiState.update { it.copy(isSavingMedia = true, bannerMessage = "녹화 파일을 SD카드에 저장하는 중...") }
                            refreshServiceNotification()
                            active.stopRecording()
                            videoSaveGuardJob?.cancel()
                            videoSaveGuardJob = scope.launch {
                                delay(2500L)
                                if (_uiState.value.isSavingMedia) {
                                    onVideoRecordSaved()
                                }
                            }
                        } else {
                            active.startRecording()
                            _uiState.update {
                                it.copy(
                                    isRecording = true,
                                    isBusy = false,
                                    bannerMessage = "녹화를 시작했습니다."
                                )
                            }
                            startRecordTimer(0)
                            refreshServiceNotification()
                        }
                    }
                    mode == YiShootMode.TIMELAPSE_PHOTO -> {
                        if (state.isTimelapsePhotoRunning) {
                            active.stopTimelapsePhoto()
                            _uiState.update {
                                it.copy(
                                    isTimelapsePhotoRunning = false,
                                    isBusy = false,
                                    galleryDirty = true,
                                    bannerMessage = "타임랩스 사진 촬영을 중지했습니다."
                                )
                            }
                            refreshServiceNotification()
                            maybeRunPendingGalleryRefresh()
                        } else {
                            active.takePhoto()
                            _uiState.update {
                                it.copy(
                                    isTimelapsePhotoRunning = true,
                                    isBusy = false,
                                    bannerMessage = "타임랩스 사진 촬영을 시작했습니다."
                                )
                            }
                            refreshServiceNotification()
                        }
                    }
                    else -> {
                        // 일반/연사/타이머 사진: 769 응답 직후에는 아직 카메라가 JPEG를 SD카드에 쓰는 중이므로
                        // photo_taken 알림이 올 때까지 isPhotoCapturing = true로 보호한다.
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

    /**
     * 갤러리 탭으로 이동했을 때 호출:
     * 촬영/저장 중에는 SD카드 조회 명령(1283/1282)을 보내지 않아 파일 손실·저장 실패를 방지한다.
     */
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
        val finalFiles = if (!tcpFiles.isNullOrEmpty()) {
            tcpFiles
        } else {
            runCatching { wifiBinder.listMediaFilesViaHttp(_uiState.value.host) }
                .getOrDefault(tcpFiles ?: emptyList())
        }
        _uiState.update {
            it.copy(
                mediaFiles = finalFiles,
                isLoadingMedia = false,
                galleryDirty = false,
                pendingGalleryRefresh = false,
                bannerMessage = "파일 ${finalFiles.size}개를 불러왔습니다."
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
            _uiState.update {
                it.copy(
                    downloadProgress = it.downloadProgress + (media.remotePath to 0.01f),
                    errorMessage = null
                )
            }
            refreshServiceNotification()
            try {
                val savedPath = wifiBinder.downloadToGallery(media) { progress ->
                    _uiState.update {
                        it.copy(downloadProgress = it.downloadProgress + (media.remotePath to progress))
                    }
                    refreshServiceNotification()
                }
                _uiState.update {
                    it.copy(
                        downloadProgress = it.downloadProgress - media.remotePath,
                        bannerMessage = "저장 완료: $savedPath"
                    )
                }
                refreshServiceNotification()
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        downloadProgress = it.downloadProgress - media.remotePath,
                        errorMessage = "다운로드 실패 (${media.name}): ${e.message}"
                    )
                }
                refreshServiceNotification()
            }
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
