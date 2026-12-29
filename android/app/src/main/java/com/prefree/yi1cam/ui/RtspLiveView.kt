package com.prefree.yi1cam.ui

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

/**
 * Media3 ExoPlayer RTSP 라이브뷰 컴포저블.
 * 백그라운드 전환(ON_STOP) 시 디코더를 깔끔히 멈추고 포그라운드 복귀(ON_START) 시
 * 자동으로 다시 스트림을 연결해 백그라운드 촬영/연결 유지와 충돌하지 않도록 한다.
 */
@OptIn(UnstableApi::class)
@Composable
fun RtspLiveView(
    rtspUrl: String,
    active: Boolean,
    reloadNonce: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isForeground by remember { mutableStateOf(true) }
    var isBuffering by remember { mutableStateOf(true) }
    var streamError by remember { mutableStateOf<String?>(null) }
    var useTcp by remember { mutableStateOf(false) }
    var retryTick by remember { mutableIntStateOf(0) }

    val player = remember(context) {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(250, 1000, 120, 200)
            .build()

        ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .build().apply {
                volume = 0f
            }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    isForeground = true
                }
                Lifecycle.Event.ON_STOP -> {
                    isForeground = false
                    player.stop()
                    player.clearMediaItems()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    streamError = null
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!isForeground) return
                streamError = "라이브뷰 재연결 중..."
                useTcp = !useTcp
                retryTick++
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(active, isForeground, rtspUrl, reloadNonce, retryTick) {
        if (!active || !isForeground) {
            player.stop()
            player.clearMediaItems()
            isBuffering = false
            return@LaunchedEffect
        }
        if (retryTick > 0) {
            delay(900)
        }
        isBuffering = true
        val mediaSource = RtspMediaSource.Factory()
            .setForceUseRtpTcp(useTcp)
            .setTimeoutMs(6000L)
            .createMediaSource(MediaItem.fromUri(Uri.parse(rtspUrl)))
        player.setMediaSource(mediaSource)
        player.prepare()
        player.playWhenReady = true
    }

    Box(
        modifier = modifier.background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    this.player = player
                }
            },
            update = { view ->
                if (view.player !== player) {
                    view.player = player
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        if (!active) {
            Text(
                text = "라이브뷰 대기 중",
                color = Color(0xFFB0BEC5),
                style = MaterialTheme.typography.bodyMedium
            )
        } else if (isBuffering) {
            CircularProgressIndicator(
                color = Color(0xFF8BC34A),
                strokeWidth = 3.dp
            )
        }

        if (streamError != null && active && isForeground) {
            Text(
                text = streamError ?: "",
                color = Color(0xFFFFCA28),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp)
            )
        }
    }
}
