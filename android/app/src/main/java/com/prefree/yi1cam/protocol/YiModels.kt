package com.prefree.yi1cam.protocol

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

data class YiBattery(
    val level: Int,
    val charging: Boolean
)

data class YiSdSpace(
    val freeBytes: Long,
    val totalBytes: Long
) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0L)
    val usedRatio: Float get() = if (totalBytes > 0L) usedBytes.toFloat() / totalBytes.toFloat() else 0f
}

enum class MediaType { PHOTO, VIDEO }

/**
 * 저장 폴더 분류용 촬영 유형.
 */
enum class CaptureCategory(val folderName: String, val labelKo: String) {
    PHOTO("사진", "사진"),
    VIDEO("동영상", "동영상"),
    TIMELAPSE_PHOTO("타임랩스_사진", "타임랩스 사진"),
    TIMELAPSE_VIDEO("타임랩스_동영상", "타임랩스 영상"),
    BURST("연사", "연사");

    companion object {
        fun infer(fileName: String, type: MediaType, override: CaptureCategory? = null): CaptureCategory {
            if (override != null) return override
            val upper = fileName.uppercase(Locale.US)
            return when (type) {
                MediaType.PHOTO -> when {
                    upper.startsWith("C") || upper.startsWith("YIAC") || upper.contains("TL") -> TIMELAPSE_PHOTO
                    upper.startsWith("B") || upper.startsWith("YIBR") -> BURST
                    else -> PHOTO
                }
                MediaType.VIDEO -> when {
                    upper.startsWith("YITL") || upper.contains("TL") -> TIMELAPSE_VIDEO
                    else -> VIDEO
                }
            }
        }
    }
}

data class YiMediaFile(
    val folder: String,
    val name: String,
    val remotePath: String,
    val httpUrl: String,
    val thumbnailUrl: String?,
    val sizeBytes: Long,
    val dateTime: String,
    val type: MediaType,
    val category: CaptureCategory = CaptureCategory.infer(name, type)
) {
    /**
     * 촬영 날짜 폴더명 (YYYY-MM-DD). dateTime이 비어 있으면 오늘 날짜를 사용한다.
     */
    fun dateFolder(fallbackDate: LocalDate = LocalDate.now()): String {
        return extractDateFolder(dateTime) ?: fallbackDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
    }

    companion object {
        private val DATE_REGEX = Regex("""(\d{4})[-/_](\d{2})[-/_](\d{2})""")

        fun extractDateFolder(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val m = DATE_REGEX.find(raw) ?: return null
            return "${m.groupValues[1]}-${m.groupValues[2]}-${m.groupValues[3]}"
        }
    }
}

data class YiNotification(
    val type: String,
    val param: String?
)

enum class YiShootMode(val labelKo: String, val systemMode: String, val captureMode: String?) {
    VIDEO("동영상", "record", null),
    TIMELAPSE_VIDEO("타임랩스 영상", "record", null),
    PHOTO("사진", "capture", "precise quality"),
    TIMELAPSE_PHOTO("타임랩스 사진", "capture", "precise quality cont."),
    BURST("연사", "capture", "burst quality"),
    TIMER("타이머", "capture", "precise self quality")
}

data class YiSettingOptionInfo(
    val key: String,
    val permission: String,
    val options: List<String>
)

object YiErrorMapper {
    fun messageFor(rval: Int): String = when (rval) {
        0 -> "성공"
        -1 -> "카메라 내부 오류가 발생했습니다."
        -3 -> "카메라 응답 시간이 초과되었습니다."
        -4 -> "세션 토큰이 만료되었습니다. 재연결합니다."
        -7 -> "지원하지 않는 명령입니다."
        -9 -> "잘못된 설정값입니다."
        -14 -> "현재 상태에서는 변경할 수 없습니다. (녹화 중인지 확인하세요)"
        -16 -> "카메라가 다른 작업을 처리 중입니다."
        -17 -> "SD카드가 없거나 인식할 수 없습니다."
        -18 -> "SD카드 쓰기 보호 또는 메모리 오류가 발생했습니다."
        -21 -> "카메라가 사용 중이거나 다른 기기와 연결되어 있습니다."
        -24 -> "SD카드 저장 공간이 부족합니다."
        -27 -> "SD카드가 없거나 쓰기 오류가 발생했습니다."
        else -> "카메라 오류 (코드: $rval)"
    }
}

object YiSettingLabels {
    val editableKeysOrder = listOf(
        "video_resolution",
        "video_quality",
        "video_standard",
        "rec_mode",
        "timelapse_video",
        "loop_record",
        "video_stamp",
        "video_rotate",
        "auto_low_light",
        "photo_size",
        "photo_quality",
        "capture_mode",
        "precise_cont_time",
        "precise_selftime",
        "burst_capture_number",
        "photo_stamp",
        "meter_mode",
        "warp_enable",
        "piv_enable",
        "dual_stream_status",
        "preview_status",
        "led_mode",
        "buzzer_volume",
        "auto_power_off",
        "system_default_mode",
        "start_wifi_while_booted"
    )

    val readOnlyInfoKeys = setOf(
        "sw_version",
        "hw_version",
        "serial_number",
        "camera_clock",
        "sd_card_status",
        "sdcard_need_format",
        "app_status"
    )

    val dangerousKeys = setOf(
        "restore_factory_settings",
        "dev_reboot",
        "restore_wifi",
        "restore_bt",
        "save_log"
    )

    fun labelForKey(key: String): String = when (key) {
        "video_resolution" -> "동영상 해상도"
        "video_quality" -> "동영상 화질"
        "video_standard" -> "영상 표준 (NTSC/PAL)"
        "rec_mode", "record_mode" -> "녹화 방식"
        "video_stamp" -> "동영상 날짜 표시"
        "video_rotate" -> "화면 180° 회전"
        "timelapse_video" -> "타임랩스 영상 간격"
        "loop_record", "loop_rec" -> "루프 녹화 (블랙박스)"
        "auto_low_light" -> "저조도 자동 보정"
        "photo_size" -> "사진 해상도"
        "photo_quality" -> "사진 화질"
        "photo_stamp" -> "사진 날짜 표시"
        "capture_mode" -> "사진 촬영 모드"
        "precise_cont_time" -> "타임랩스 사진 간격"
        "precise_selftime" -> "타이머 지연 시간"
        "burst_capture_number" -> "연사 매수"
        "meter_mode" -> "측광 모드"
        "warp_enable" -> "렌즈 왜곡 보정"
        "piv_enable" -> "녹화 중 사진 촬영 (PIV)"
        "dual_stream_status" -> "듀얼 스트림 (라이브뷰/썸네일)"
        "preview_status" -> "실시간 미리보기 (RTSP)"
        "led_mode" -> "LED 표시등"
        "buzzer_volume" -> "부저(효과음) 크기"
        "buzzer_ring" -> "카메라 찾기 알림음"
        "auto_power_off" -> "자동 전원 꺼짐"
        "system_mode" -> "현재 시스템 모드"
        "system_default_mode" -> "부팅 시 기본 모드"
        "capture_default_mode" -> "기본 사진 모드"
        "start_wifi_while_booted" -> "부팅 시 Wi-Fi 자동 켜기"
        "video_output_dev_type" -> "AV 출력 방식"
        "camera_clock" -> "카메라 시계"
        "sw_version" -> "펌웨어 버전"
        "hw_version" -> "하드웨어 버전"
        "serial_number" -> "시리얼 번호"
        "sd_card_status" -> "SD카드 상태"
        else -> key
    }

    fun labelForValue(value: String): String = when (value) {
        "on" -> "켜짐"
        "off" -> "꺼짐"
        "S.Fine" -> "최고 화질 (S.Fine)"
        "Fine" -> "고화질 (Fine)"
        "Normal" -> "보통 (Normal)"
        "date" -> "날짜만"
        "time" -> "시간만"
        "date/time" -> "날짜 + 시간"
        "center" -> "중앙 중점"
        "average" -> "평균 측광"
        "spot" -> "스팟 측광"
        "all enable" -> "모두 켜기"
        "all disable" -> "모두 끄기"
        "status enable" -> "상태 LED만"
        "high" -> "크게"
        "low" -> "작게"
        "mute" -> "무음"
        "record" -> "일반 동영상"
        "record_timelapse" -> "타임랩스 동영상"
        "record_loop" -> "루프 녹화"
        "capture" -> "사진 모드"
        "precise quality" -> "일반 사진"
        "precise self quality" -> "타이머 사진"
        "precise quality cont." -> "타임랩스 사진"
        "burst quality" -> "연속 촬영"
        "insert" -> "장착됨"
        "remove" -> "미장착"
        "3 minutes" -> "3분"
        "5 minutes" -> "5분"
        "10 minutes" -> "10분"
        "0.5" -> "0.5초"
        "1" -> "1초"
        "2" -> "2초"
        "5" -> "5초"
        "10" -> "10초"
        "30" -> "30초"
        "60" -> "60초"
        else -> value
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "-"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatDuration(seconds: Int): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) {
            String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }
}
