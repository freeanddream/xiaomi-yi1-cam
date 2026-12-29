package com.prefree.yi1cam.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.prefree.yi1cam.protocol.YiMediaFile
import com.prefree.yi1cam.protocol.YiShootMode
import kotlinx.coroutines.flow.StateFlow

/**
 * Activity 수명 주기에 종속되지 않도록 모든 실제 세션/통신을
 * YiCameraSessionManager(프로세스 싱글톤 + 포그라운드 서비스)에 위임한다.
 */
class YiCameraViewModel(application: Application) : AndroidViewModel(application) {

    private val session = YiCameraSessionManager.getInstance(application)

    val uiState: StateFlow<YiUiState> = session.uiState

    fun updateHost(newHost: String) = session.updateHost(newHost)
    fun updateWifiPassword(password: String) = session.updateWifiPassword(password)
    fun clearBanner() = session.clearBanner()
    fun connectWithAutoWifi() = session.connectWithAutoWifi()
    fun connectCameraDirect() = session.connectCameraDirect()
    fun disconnect() = session.disconnect()
    fun restartLiveView() = session.restartLiveView()
    fun selectShootMode(mode: YiShootMode) = session.selectShootMode(mode)
    fun setTimelapseVideoInterval(interval: String) = session.setTimelapseVideoInterval(interval)
    fun setTimelapsePhotoInterval(interval: String) = session.setTimelapsePhotoInterval(interval)
    fun triggerShutter() = session.triggerShutter()
    fun syncClockNow() = session.syncClockNow()
    fun openSettingPicker(key: String) = session.openSettingPicker(key)
    fun dismissSettingPicker() = session.dismissSettingPicker()
    fun applySetting(key: String, value: String) = session.applySetting(key, value)
    fun onGalleryTabOpened() = session.onGalleryTabOpened()
    fun stopCaptureAndRefreshGallery() = session.stopCaptureAndRefreshGallery()
    fun refreshGallery() = session.refreshGallery()
    fun downloadMedia(media: YiMediaFile) = session.downloadMedia(media)
    fun downloadMultipleMedia(files: List<YiMediaFile>) = session.downloadMultipleMedia(files)
    fun deleteMedia(media: YiMediaFile) = session.deleteMedia(media)
    fun formatSdCard() = session.formatSdCard()
}
