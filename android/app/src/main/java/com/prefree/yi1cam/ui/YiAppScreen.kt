package com.prefree.yi1cam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prefree.yi1cam.protocol.MediaType
import com.prefree.yi1cam.protocol.YiMediaFile
import com.prefree.yi1cam.protocol.YiSettingLabels
import com.prefree.yi1cam.protocol.YiShootMode
import com.prefree.yi1cam.viewmodel.ConnectionStatus
import com.prefree.yi1cam.viewmodel.YiCameraViewModel
import com.prefree.yi1cam.viewmodel.YiUiState

private val YiGreen = Color(0xFF8BC34A)
private val YiRed = Color(0xFFEF5350)
private val SurfaceDark = Color(0xFF121417)
private val CardDark = Color(0xFF1C2026)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YiAppScreen(viewModel: YiCameraViewModel) {
    val state by viewModel.uiState.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.bannerMessage, state.errorMessage) {
        val msg = state.errorMessage ?: state.bannerMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearBanner()
        }
    }

    Scaffold(
        containerColor = SurfaceDark,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "샤오미 Yi 1세대",
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        if (state.status == ConnectionStatus.CONNECTED) {
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(YiGreen)
                            )
                        }
                    }
                },
                actions = {
                    if (state.status == ConnectionStatus.CONNECTED) {
                        state.battery?.let { bat ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(end = 8.dp)
                            ) {
                                Icon(
                                    imageVector = if (bat.charging) Icons.Default.BatteryChargingFull else Icons.Default.BatteryStd,
                                    contentDescription = "배터리",
                                    tint = if (bat.level <= 20) YiRed else YiGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "${bat.level}%",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                        IconButton(onClick = { viewModel.disconnect() }) {
                            Icon(
                                imageVector = Icons.Default.LinkOff,
                                contentDescription = "연결 해제",
                                tint = Color(0xFFB0BEC5)
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = CardDark)
            )
        },
        bottomBar = {
            if (state.status == ConnectionStatus.CONNECTED) {
                NavigationBar(containerColor = CardDark) {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Default.CameraAlt, contentDescription = "촬영") },
                        label = { Text("촬영") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = {
                            selectedTab = 1
                            viewModel.onGalleryTabOpened()
                        },
                        icon = { Icon(Icons.Default.PhotoLibrary, contentDescription = "갤러리") },
                        label = { Text("갤러리") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Default.Settings, contentDescription = "설정") },
                        label = { Text("설정") }
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (state.status != ConnectionStatus.CONNECTED) {
                ConnectionScreen(state = state, viewModel = viewModel)
            } else {
                when (selectedTab) {
                    0 -> ControlTab(state = state, viewModel = viewModel)
                    1 -> GalleryTab(state = state, viewModel = viewModel)
                    2 -> SettingsTab(state = state, viewModel = viewModel)
                }
            }
        }
    }

    // 설정 값 선택 다이얼로그
    if (state.activeOptionKey != null) {
        SettingOptionsDialog(state = state, viewModel = viewModel)
    }
}

@Composable
private fun ConnectionScreen(state: YiUiState, viewModel: YiCameraViewModel) {
    var showAdvanced by remember { mutableStateOf(false) }
    val connecting = state.status == ConnectionStatus.CONNECTING_WIFI ||
        state.status == ConnectionStatus.CONNECTING_CAMERA

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Default.Wifi,
            contentDescription = null,
            tint = YiGreen,
            modifier = Modifier.size(64.dp)
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Yi 1세대 액션캠 연결",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = Color.White
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "1. 카메라 전원을 켜고 측면 Wi-Fi 버튼을 눌러 파란 LED가 깜빡이게 하세요.\n" +
                "2. 아래 버튼으로 YDXJ_ Wi-Fi에 연결하면 카메라 시계가 자동 동기화됩니다.",
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFFB0BEC5)
        )
        Spacer(Modifier.height(24.dp))

        if (connecting) {
            CircularProgressIndicator(color = YiGreen)
            Spacer(Modifier.height(12.dp))
            Text(
                text = if (state.status == ConnectionStatus.CONNECTING_WIFI) {
                    "카메라 Wi-Fi(YDXJ_) 연결 중..."
                } else {
                    "카메라 세션 및 시간 동기화 중..."
                },
                color = Color.White
            )
        } else {
            if (state.supportsAutoWifi) {
                Button(
                    onClick = { viewModel.connectWithAutoWifi() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = YiGreen, contentColor = Color.Black)
                ) {
                    Text("YDXJ_ Wi-Fi 자동 검색 및 연결", fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(12.dp))
            }

            OutlinedButton(
                onClick = { viewModel.connectCameraDirect() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                Text("이미 Wi-Fi 연결됨 → 카메라 바로 접속", color = Color.White)
            }

            Spacer(Modifier.height(16.dp))
            TextButton(onClick = { showAdvanced = !showAdvanced }) {
                Text(if (showAdvanced) "고급 연결 설정 숨기기" else "고급 연결 설정 (IP / Wi-Fi 비밀번호)")
            }

            if (showAdvanced) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = CardDark),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        OutlinedTextField(
                            value = state.host,
                            onValueChange = { viewModel.updateHost(it) },
                            label = { Text("카메라 IP 주소") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = state.wifiPassword,
                            onValueChange = { viewModel.updateWifiPassword(it) },
                            label = { Text("Wi-Fi 비밀번호 (기본: 1234567890)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlTab(state: YiUiState, viewModel: YiCameraViewModel) {
    val mode = state.currentShootMode
    val isVideoFamily = mode == YiShootMode.VIDEO || mode == YiShootMode.TIMELAPSE_VIDEO

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 16:9 RTSP 실시간 라이브뷰
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, Color(0xFF2D333B), RoundedCornerShape(12.dp))
        ) {
            RtspLiveView(
                rtspUrl = state.rtspUrl,
                active = state.liveViewActive,
                reloadNonce = state.liveViewNonce,
                modifier = Modifier.fillMaxSize()
            )

            // 좌상단 녹화 표시
            if (state.isRecording) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xCC000000))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(YiRed)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "REC ${YiSettingLabels.formatDuration(state.recordSeconds)}",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            } else if (state.isTimelapsePhotoRunning) {
                Text(
                    text = "타임랩스 촬영 중...",
                    color = YiGreen,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xCC000000))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            } else if (state.isPhotoCapturing || state.isSavingMedia) {
                Text(
                    text = "SD카드 저장 중...",
                    color = Color(0xFFFFCA28),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xCC000000))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }

            // 우상단 라이브뷰 새로고침 버튼
            IconButton(
                onClick = { viewModel.restartLiveView() },
                enabled = !state.isPhotoCapturing && !state.isSavingMedia,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(Color(0x88000000))
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "라이브뷰 새로고침", tint = Color.White)
            }
        }

        // SD카드 및 현재 해상도 요약 바
        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.SdStorage, contentDescription = null, tint = YiGreen, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    val sdText = state.sdSpace?.let {
                        "여유 ${YiSettingLabels.formatBytes(it.freeBytes)} / ${YiSettingLabels.formatBytes(it.totalBytes)}"
                    } ?: "SD 정보 없음"
                    Text(text = sdText, color = Color.White, style = MaterialTheme.typography.labelMedium)
                }
                val resText = if (isVideoFamily) {
                    state.settings["video_resolution"] ?: "-"
                } else {
                    state.settings["photo_size"] ?: "-"
                }
                Text(
                    text = resText,
                    color = YiGreen,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // 촬영 모드 선택 칩
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            YiShootMode.entries.forEach { m ->
                FilterChip(
                    selected = mode == m,
                    onClick = { viewModel.selectShootMode(m) },
                    enabled = !state.isBusy && !state.isCaptureOrSaving,
                    label = { Text(m.labelKo) }
                )
            }
        }

        // 타임랩스 영상 / 사진 모드일 때 촬영 간격 바로 설정 칩 표시
        if (mode == YiShootMode.TIMELAPSE_VIDEO) {
            val currentInterval = state.settings["timelapse_video"].orEmpty()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "타임랩스 영상 간격: ${YiSettingLabels.labelForValue(currentInterval.ifBlank { "-" })}",
                    color = YiGreen,
                    style = MaterialTheme.typography.labelMedium
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    state.timelapseVideoOptions.forEach { opt ->
                        FilterChip(
                            selected = opt == currentInterval,
                            onClick = { viewModel.setTimelapseVideoInterval(opt) },
                            enabled = !state.isBusy && !state.isCaptureOrSaving,
                            label = { Text(YiSettingLabels.labelForValue(opt)) }
                        )
                    }
                }
            }
        } else if (mode == YiShootMode.TIMELAPSE_PHOTO) {
            val currentInterval = state.settings["precise_cont_time"].orEmpty()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "타임랩스 사진 간격: ${YiSettingLabels.labelForValue(currentInterval.ifBlank { "-" })}",
                    color = YiGreen,
                    style = MaterialTheme.typography.labelMedium
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    state.timelapsePhotoOptions.forEach { opt ->
                        FilterChip(
                            selected = opt == currentInterval,
                            onClick = { viewModel.setTimelapsePhotoInterval(opt) },
                            enabled = !state.isBusy && !state.isCaptureOrSaving,
                            label = { Text(YiSettingLabels.labelForValue(opt)) }
                        )
                    }
                }
            }
        }

        Spacer(Modifier.weight(1f))

        // 셔터 / 녹화 대형 버튼 (촬영 중일 때 중지 버튼은 savingNow에 의해 잠기지 않음)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            val activeStop = state.isRecording || state.isTimelapsePhotoRunning
            val savingNow = !activeStop && (state.isPhotoCapturing || state.isSavingMedia)
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .clip(CircleShape)
                    .border(4.dp, Color.White, CircleShape)
                    .padding(6.dp)
                    .clip(if (activeStop) RoundedCornerShape(14.dp) else CircleShape)
                    .background(if (isVideoFamily || activeStop) YiRed else Color.White)
                    .clickable(enabled = !state.isBusy && !savingNow) { viewModel.triggerShutter() },
                contentAlignment = Alignment.Center
            ) {
                if (state.isBusy || savingNow) {
                    CircularProgressIndicator(
                        color = if (isVideoFamily || activeStop) Color.White else Color.Black,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(28.dp)
                    )
                } else if (activeStop) {
                    Text("중지", color = Color.White, fontWeight = FontWeight.Bold)
                } else {
                    Icon(
                        imageVector = if (isVideoFamily) Icons.Default.Videocam else Icons.Default.CameraAlt,
                        contentDescription = "촬영",
                        tint = if (isVideoFamily) Color.White else Color.Black,
                        modifier = Modifier.size(32.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun GalleryTab(state: YiUiState, viewModel: YiCameraViewModel) {
    var filter by remember { mutableIntStateOf(0) } // 0: 전체, 1: 사진, 2: 동영상
    var deleteTarget by remember { mutableStateOf<YiMediaFile?>(null) }

    val filtered = remember(state.mediaFiles, filter) {
        when (filter) {
            1 -> state.mediaFiles.filter { it.type == MediaType.PHOTO }
            2 -> state.mediaFiles.filter { it.type == MediaType.VIDEO }
            else -> state.mediaFiles
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 촬영·저장 보호 배너 (Yi 1세대 SD카드 쓰기 충돌 방지)
        if (state.isRecording || state.isTimelapsePhotoRunning) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF3A1E1E)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (state.isRecording) {
                            "● 녹화 진행 중 (${YiSettingLabels.formatDuration(state.recordSeconds)})"
                        } else {
                            "● 타임랩스 사진 촬영 진행 중"
                        },
                        color = YiRed,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "촬영 중 SD카드를 조회하면 저장이 중단되거나 파일이 누락될 수 있어 갤러리 갱신을 안전하게 보호 중입니다.",
                        color = Color(0xFFFFCDD2),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Button(
                        onClick = { viewModel.stopCaptureAndRefreshGallery() },
                        colors = ButtonDefaults.buttonColors(containerColor = YiRed, contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("촬영 중지 후 안전하게 갤러리 불러오기", fontWeight = FontWeight.Bold)
                    }
                }
            }
        } else if (state.isPhotoCapturing || state.isSavingMedia) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF263222)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(color = YiGreen, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "방금 촬영한 파일을 SD카드에 저장하는 중입니다. 완료 즉시 목록을 자동으로 불러옵니다.",
                        color = Color(0xFFDCEDC8),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = filter == 0, onClick = { filter = 0 }, label = { Text("전체 (${state.mediaFiles.size})") })
                FilterChip(selected = filter == 1, onClick = { filter = 1 }, label = { Text("사진") })
                FilterChip(selected = filter == 2, onClick = { filter = 2 }, label = { Text("동영상") })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (filtered.isNotEmpty() && state.downloadProgress.isEmpty()) {
                    TextButton(
                        onClick = { viewModel.downloadMultipleMedia(filtered) },
                        enabled = !state.isCaptureOrSaving && !state.isLoadingMedia
                    ) {
                        Text("모두 저장", color = YiGreen, fontWeight = FontWeight.Bold)
                    }
                }
                IconButton(
                    onClick = { viewModel.refreshGallery() },
                    enabled = !state.isLoadingMedia && !state.isCaptureOrSaving
                ) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = "새로고침",
                        tint = if (state.isCaptureOrSaving) Color(0xFF546E7A) else YiGreen
                    )
                }
            }
        }

        Text(
            text = "저장 위치: DCIM/YiCam/<촬영유형>/<날짜>/ 폴더로 자동 정리",
            color = Color(0xFF90A4AE),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
        )

        if (state.isLoadingMedia) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = YiGreen)
                    Spacer(Modifier.height(10.dp))
                    Text("SD카드 파일 목록을 불러오는 중...", color = Color(0xFFB0BEC5))
                }
            }
        } else if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("표시할 촬영 파일이 없습니다.", color = Color(0xFFB0BEC5))
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { it.remotePath }) { media ->
                    val progress = state.downloadProgress[media.remotePath]
                    Card(
                        colors = CardDefaults.cardColors(containerColor = CardDark),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (media.type == MediaType.VIDEO) Icons.Default.Videocam else Icons.Default.CameraAlt,
                                    contentDescription = null,
                                    tint = if (media.type == MediaType.VIDEO) YiRed else YiGreen,
                                    modifier = Modifier.size(28.dp)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "[${media.category.labelKo}] ${media.name}",
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val metaText = buildString {
                                        append("${media.category.folderName}/${media.dateFolder()}")
                                        if (media.sizeBytes > 0L) {
                                            append(" · ")
                                            append(YiSettingLabels.formatBytes(media.sizeBytes))
                                        }
                                        if (media.dateTime.isNotBlank()) {
                                            append(" · ")
                                            append(media.dateTime)
                                        }
                                    }
                                    Text(
                                        text = metaText,
                                        color = Color(0xFF90A4AE),
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.downloadMedia(media) },
                                    enabled = progress == null && !state.isCaptureOrSaving
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = "저장", tint = YiGreen)
                                }
                                IconButton(
                                    onClick = { deleteTarget = media },
                                    enabled = progress == null && !state.isBusy && !state.isCaptureOrSaving
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "삭제", tint = YiRed)
                                }
                            }
                            if (progress != null) {
                                Spacer(Modifier.height(8.dp))
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = YiGreen
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("파일 삭제") },
            text = { Text("${target.name} 파일을 카메라 SD카드에서 영구 삭제할까요?") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteMedia(target)
                    deleteTarget = null
                }) { Text("삭제", color = YiRed) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("취소") }
            }
        )
    }
}

@Composable
private fun SettingsTab(state: YiUiState, viewModel: YiCameraViewModel) {
    var showFormatConfirm by remember { mutableStateOf(false) }

    val orderedEditableKeys = remember(state.settings) {
        val preferred = YiSettingLabels.editableKeysOrder.filter { it in state.settings }
        val others = state.settings.keys.filter {
            it !in preferred &&
                it !in YiSettingLabels.readOnlyInfoKeys &&
                it !in YiSettingLabels.dangerousKeys
        }
        preferred + others
    }

    LazyColumn(
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 기기 정보 및 시간 동기화 카드
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = CardDark),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("카메라 정보", color = YiGreen, fontWeight = FontWeight.Bold)
                    InfoRow("카메라 시계", state.settings["camera_clock"] ?: "-")
                    InfoRow("펌웨어", state.settings["sw_version"] ?: "-")
                    InfoRow("하드웨어", state.settings["hw_version"] ?: "-")
                    InfoRow("시리얼", state.settings["serial_number"] ?: "-")
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = { viewModel.syncClockNow() },
                        colors = ButtonDefaults.buttonColors(containerColor = YiGreen, contentColor = Color.Black),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("스마트폰 시간으로 지금 동기화", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 카메라 설정 항목들
        item {
            Text(
                text = "촬영 및 기기 설정 (항목을 눌러 변경)",
                color = Color(0xFFB0BEC5),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 6.dp, start = 4.dp)
            )
        }

        items(orderedEditableKeys, key = { it }) { key ->
            val currentVal = state.settings[key].orEmpty()
            Card(
                colors = CardDefaults.cardColors(containerColor = CardDark),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !state.isBusy) { viewModel.openSettingPicker(key) }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = YiSettingLabels.labelForKey(key),
                        color = Color.White,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = YiSettingLabels.labelForValue(currentVal),
                        color = YiGreen,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // SD카드 포맷 (위험 작업)
        item {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { showFormatConfirm = true },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = YiRed),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("SD카드 포맷 (모든 파일 삭제)")
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (showFormatConfirm) {
        AlertDialog(
            onDismissRequest = { showFormatConfirm = false },
            title = { Text("SD카드 포맷 확인") },
            text = { Text("SD카드에 저장된 모든 사진과 동영상이 영구 삭제됩니다. 계속할까요?") },
            confirmButton = {
                TextButton(onClick = {
                    showFormatConfirm = false
                    viewModel.formatSdCard()
                }) { Text("포맷 실행", color = YiRed) }
            },
            dismissButton = {
                TextButton(onClick = { showFormatConfirm = false }) { Text("취소") }
            }
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Color(0xFF90A4AE), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.width(12.dp))
        Text(
            value,
            color = Color.White,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SettingOptionsDialog(state: YiUiState, viewModel: YiCameraViewModel) {
    val key = state.activeOptionKey ?: return
    val currentVal = state.settings[key].orEmpty()
    val info = state.activeOptions

    AlertDialog(
        onDismissRequest = { viewModel.dismissSettingPicker() },
        title = { Text(YiSettingLabels.labelForKey(key)) },
        text = {
            if (state.isLoadingOptions) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = YiGreen)
                }
            } else if (info == null || info.options.isEmpty()) {
                Text("변경 가능한 옵션이 없거나 읽기 전용 항목입니다.")
            } else {
                LazyColumn(modifier = Modifier.height(300.dp)) {
                    items(info.options) { opt ->
                        val selected = opt == currentVal
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = info.permission == "settable") {
                                    viewModel.applySetting(key, opt)
                                }
                                .padding(vertical = 12.dp, horizontal = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = YiSettingLabels.labelForValue(opt),
                                color = if (selected) YiGreen else Color.White,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                            )
                            if (selected) {
                                Text("현재 선택", color = YiGreen, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        HorizontalDivider(color = Color(0xFF2D333B))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { viewModel.dismissSettingPicker() }) { Text("닫기") }
        }
    )
}
