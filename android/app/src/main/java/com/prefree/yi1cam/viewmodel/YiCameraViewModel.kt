package com.prefree.yi1cam.viewmodel

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.prefree.yi1cam.network.YiWifiBinder
import com.prefree.yi1cam.protocol.YiBattery
import com.prefree.yi1cam.protocol.YiMediaFile
import com.prefree.yi1cam.protocol.YiProtocolClient
import com.prefree.yi1cam.protocol.YiSdSpace
import com.prefree.yi1cam.protocol.YiSettingOptionInfo
import com.prefree.yi1cam.protocol.YiShootMode
import kotlinx.coroutines.Job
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
    val recordSeconds: Int = 0,
    val liveViewActive: Boolean = false,
    val liveViewNonce: Int = 0,
    val rtspUrl: String = "rtsp://192.168.42.1/live",
    val mediaFiles: List<YiMediaFile> = emptyList(),
    val isLoadingMedia: Boolean = false,
    val downloadProgress: Map<String, Float> = emptyMap(),
    val activeOptionKey: String? = null,
    val activeOptions: YiSettingOptionInfo? = null,
    val isLoadingOptions: Boolean = false,
    val isBusy: Boolean = false,
    val bannerMessage: String? = null,
    val errorMessage: String? = null,
    val supportsAutoWifi: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
) {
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

class YiCameraViewModel(application: Application) : AndroidViewModel(application) {

    private val wifiBinder = YiWifiBinder(application)
    private var client: YiProtocolClient? = null
    private var heartbeatJob: Job? = null
    private var recordTimerJob: Job? = null
    private var eventCollectorJob: Job? = null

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

    /**
     * Android 10+ 자동 Wi-Fi(YDXJ_*) 연결 후 카메라 세션 시작.
     */
    fun connectWithAutoWifi() {
        viewModelScope.launch {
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

    /**
     * 이미 시스템 설정에서 YDXJ_* Wi-Fi에 연결된 상태에서 바로 카메라 세션 연결.
     */
    fun connectCameraDirect() {
        viewModelScope.launch {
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

        cleanupSession(releaseWifi = false)
        val newClient = YiProtocolClient(
            host = host,
            socketFactory = wifiBinder.currentSocketFactory()
        )
        client = newClient

        try {
            newClient.connect()
            observeCameraEvents(newClient)

            // 1. 연결 직후 카메라 시간 자동 동기화 (Yi 1세대 배터리 분리 시 시계 초기화 해결)
            runCatching { newClient.syncClock() }

            // 2. 전체 설정, 배터리, SD 용량 조회
            val allSettings = runCatching { newClient.getAllSettings() }.getOrDefault(linkedMapOf())
            val battery = runCatching { newClient.getBattery() }.getOrNull()
            val sdSpace = runCatching { newClient.getSdSpace() }.getOrNull()
            val isRec = allSettings["app_status"] == "record"
            val isTlPhoto = allSettings["precise_cont_capturing"] == "on"

            // 3. 실시간 뷰파인더(RTSP) 시작
            val vfOk = runCatching { newClient.startLiveView() }.isSuccess

            _uiState.update {
                it.copy(
                    status = ConnectionStatus.CONNECTED,
                    settings = allSettings,
                    battery = battery,
                    sdSpace = sdSpace,
                    isRecording = isRec,
                    isTimelapsePhotoRunning = isTlPhoto,
                    liveViewActive = vfOk,
                    liveViewNonce = it.liveViewNonce + 1,
                    bannerMessage = "카메라 연결 및 시간 동기화 완료"
                )
            }

            startHeartbeat(newClient)
            if (isRec) {
                val secs = runCatching { newClient.getRecordingTimeSeconds() }.getOrDefault(0)
                startRecordTimer(secs)
            }
        } catch (e: Exception) {
            cleanupSession(releaseWifi = false)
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
        viewModelScope.launch {
            val active = client
            if (active != null) {
                runCatching { active.disconnect() }
            }
            cleanupSession(releaseWifi = true)
            _uiState.update {
                it.copy(
                    status = ConnectionStatus.DISCONNECTED,
                    liveViewActive = false,
                    isRecording = false,
                    isTimelapsePhotoRunning = false,
                    recordSeconds = 0,
                    bannerMessage = "카메라 연결이 해제되었습니다."
                )
            }
        }
    }

    private fun observeCameraEvents(activeClient: YiProtocolClient) {
        eventCollectorJob?.cancel()
        eventCollectorJob = viewModelScope.launch {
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
                            _uiState.update { it.copy(isRecording = true, bannerMessage = "녹화를 시작했습니다.") }
                            startRecordTimer(0)
                        }
                        "video_record_complete" -> {
                            stopRecordTimer()
                            _uiState.update {
                                it.copy(
                                    isRecording = false,
                                    recordSeconds = 0,
                                    bannerMessage = "녹화가 저장되었습니다."
                                )
                            }
                            refreshStatusAndRestartVf()
                        }
                        "photo_taken" -> {
                            _uiState.update { it.copy(bannerMessage = "사진이 저장되었습니다.") }
                            refreshSpace()
                        }
                        "precise_cont_complete" -> {
                            _uiState.update {
                                it.copy(
                                    isTimelapsePhotoRunning = false,
                                    bannerMessage = "타임랩스 사진 촬영이 종료되었습니다."
                                )
                            }
                            refreshSpace()
                        }
                        "card_removed" -> {
                            _uiState.update { it.copy(errorMessage = "SD카드가 분리되었습니다.") }
                        }
                        "card_insert" -> {
                            _uiState.update { it.copy(bannerMessage = "SD카드가 인식되었습니다.") }
                            refreshSpace()
                        }
                    }
                }
            }
            launch {
                activeClient.disconnected.collect { reason ->
                    if (client === activeClient) {
                        cleanupSession(releaseWifi = false)
                        _uiState.update {
                            it.copy(
                                status = ConnectionStatus.DISCONNECTED,
                                liveViewActive = false,
                                isRecording = false,
                                isTimelapsePhotoRunning = false,
                                recordSeconds = 0,
                                errorMessage = reason
                            )
                        }
                    }
                }
            }
        }
    }

    private fun startHeartbeat(activeClient: YiProtocolClient) {
        heartbeatJob?.cancel()
        heartbeatJob = viewModelScope.launch {
            while (isActive && client === activeClient && activeClient.isConnected) {
                delay(15_000L)
                runCatching { activeClient.getBattery() }.onSuccess { bat ->
                    _uiState.update { it.copy(battery = bat) }
                }
            }
        }
    }

    private fun startRecordTimer(initialSeconds: Int) {
        recordTimerJob?.cancel()
        _uiState.update { it.copy(recordSeconds = initialSeconds) }
        recordTimerJob = viewModelScope.launch {
            while (isActive && _uiState.value.isRecording) {
                delay(1000L)
                _uiState.update { it.copy(recordSeconds = it.recordSeconds + 1) }
            }
        }
    }

    private fun stopRecordTimer() {
        recordTimerJob?.cancel()
        recordTimerJob = null
    }

    fun restartLiveView() {
        val active = client ?: return
        viewModelScope.launch {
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
        if (_uiState.value.isRecording || _uiState.value.isTimelapsePhotoRunning) {
            _uiState.update { it.copy(errorMessage = "촬영 중에는 모드를 변경할 수 없습니다.") }
            return
        }
        viewModelScope.launch {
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
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null) }
            try {
                val mode = state.currentShootMode
                when {
                    mode == YiShootMode.VIDEO || mode == YiShootMode.TIMELAPSE_VIDEO -> {
                        if (state.isRecording) {
                            active.stopRecording()
                            stopRecordTimer()
                            _uiState.update {
                                it.copy(
                                    isRecording = false,
                                    recordSeconds = 0,
                                    isBusy = false,
                                    bannerMessage = "녹화를 중지했습니다."
                                )
                            }
                            refreshStatusAndRestartVf()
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
                        }
                    }
                    mode == YiShootMode.TIMELAPSE_PHOTO -> {
                        if (state.isTimelapsePhotoRunning) {
                            active.stopTimelapsePhoto()
                            _uiState.update {
                                it.copy(
                                    isTimelapsePhotoRunning = false,
                                    isBusy = false,
                                    bannerMessage = "타임랩스 사진 촬영을 중지했습니다."
                                )
                            }
                        } else {
                            active.takePhoto()
                            _uiState.update {
                                it.copy(
                                    isTimelapsePhotoRunning = true,
                                    isBusy = false,
                                    bannerMessage = "타임랩스 사진 촬영을 시작했습니다."
                                )
                            }
                        }
                    }
                    else -> {
                        active.takePhoto()
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                bannerMessage = "사진 촬영을 요청했습니다."
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isBusy = false, errorMessage = e.message ?: "촬영 명령 실패")
                }
            }
        }
    }

    fun syncClockNow() {
        val active = client ?: return
        viewModelScope.launch {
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
        viewModelScope.launch {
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
                    _uiState.update {
                        it.copy(activeOptions = info, isLoadingOptions = false)
                    }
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
        viewModelScope.launch {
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

    fun refreshGallery() {
        val active = client ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMedia = true, errorMessage = null) }
            val tcpFiles = runCatching { active.listMediaFiles() }.getOrNull()
            val finalFiles = if (!tcpFiles.isNullOrEmpty()) {
                tcpFiles
            } else {
                // 일부 펌웨어 대응: HTTP 디렉터리 리스팅 폴백
                runCatching { wifiBinder.listMediaFilesViaHttp(_uiState.value.host) }
                    .getOrDefault(tcpFiles ?: emptyList())
            }
            _uiState.update {
                it.copy(
                    mediaFiles = finalFiles,
                    isLoadingMedia = false,
                    bannerMessage = "파일 ${finalFiles.size}개를 불러왔습니다."
                )
            }
        }
    }

    fun downloadMedia(media: YiMediaFile) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    downloadProgress = it.downloadProgress + (media.remotePath to 0.01f),
                    errorMessage = null
                )
            }
            try {
                val savedPath = wifiBinder.downloadToGallery(media) { progress ->
                    _uiState.update {
                        it.copy(downloadProgress = it.downloadProgress + (media.remotePath to progress))
                    }
                }
                _uiState.update {
                    it.copy(
                        downloadProgress = it.downloadProgress - media.remotePath,
                        bannerMessage = "저장 완료: $savedPath"
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        downloadProgress = it.downloadProgress - media.remotePath,
                        errorMessage = "다운로드 실패 (${media.name}): ${e.message}"
                    )
                }
            }
        }
    }

    fun deleteMedia(media: YiMediaFile) {
        val active = client ?: return
        viewModelScope.launch {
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
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null) }
            try {
                active.formatSdCard()
                val space = runCatching { active.getSdSpace() }.getOrNull()
                _uiState.update {
                    it.copy(
                        mediaFiles = emptyList(),
                        sdSpace = space,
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
        viewModelScope.launch {
            runCatching { active.getSdSpace() }.onSuccess { space ->
                _uiState.update { it.copy(sdSpace = space) }
            }
        }
    }

    private fun refreshStatusAndRestartVf() {
        val active = client ?: return
        viewModelScope.launch {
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

    private fun cleanupSession(releaseWifi: Boolean) {
        heartbeatJob?.cancel()
        heartbeatJob = null
        stopRecordTimer()
        eventCollectorJob?.cancel()
        eventCollectorJob = null
        client?.close()
        client = null
        if (releaseWifi) {
            wifiBinder.releaseNetworkRequest()
        }
    }

    override fun onCleared() {
        cleanupSession(releaseWifi = true)
        super.onCleared()
    }
}
