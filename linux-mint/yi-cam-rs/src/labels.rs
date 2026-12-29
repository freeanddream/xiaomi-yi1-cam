#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ShootMode {
    Video,
    TimelapseVideo,
    Photo,
    TimelapsePhoto,
    Burst,
    Timer,
}

impl ShootMode {
    pub const ALL: [ShootMode; 6] = [
        ShootMode::Video,
        ShootMode::TimelapseVideo,
        ShootMode::Photo,
        ShootMode::TimelapsePhoto,
        ShootMode::Burst,
        ShootMode::Timer,
    ];

    pub fn label_ko(self) -> &'static str {
        match self {
            ShootMode::Video => "동영상",
            ShootMode::TimelapseVideo => "타임랩스 영상",
            ShootMode::Photo => "사진",
            ShootMode::TimelapsePhoto => "타임랩스 사진",
            ShootMode::Burst => "연사",
            ShootMode::Timer => "타이머",
        }
    }

    pub fn system_mode(self) -> &'static str {
        match self {
            ShootMode::Video | ShootMode::TimelapseVideo => "record",
            _ => "capture",
        }
    }

    pub fn capture_mode(self) -> Option<&'static str> {
        match self {
            ShootMode::Photo => Some("precise quality"),
            ShootMode::TimelapsePhoto => Some("precise quality cont."),
            ShootMode::Burst => Some("burst quality"),
            ShootMode::Timer => Some("precise self quality"),
            _ => None,
        }
    }

    pub fn is_video_family(self) -> bool {
        matches!(self, ShootMode::Video | ShootMode::TimelapseVideo)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CaptureCategory {
    Photo,
    Video,
    TimelapsePhoto,
    TimelapseVideo,
    Burst,
}

impl CaptureCategory {
    pub fn folder_name(self) -> &'static str {
        match self {
            CaptureCategory::Photo => "사진",
            CaptureCategory::Video => "동영상",
            CaptureCategory::TimelapsePhoto => "타임랩스_사진",
            CaptureCategory::TimelapseVideo => "타임랩스_동영상",
            CaptureCategory::Burst => "연사",
        }
    }

    pub fn label_ko(self) -> &'static str {
        match self {
            CaptureCategory::Photo => "사진",
            CaptureCategory::Video => "동영상",
            CaptureCategory::TimelapsePhoto => "타임랩스 사진",
            CaptureCategory::TimelapseVideo => "타임랩스 영상",
            CaptureCategory::Burst => "연사",
        }
    }

    pub fn infer(file_name: &str, is_video: bool, override_cat: Option<CaptureCategory>) -> Self {
        if let Some(cat) = override_cat {
            return cat;
        }
        let upper = file_name.to_ascii_uppercase();
        if is_video {
            if upper.starts_with("YITL") || upper.contains("TL") {
                CaptureCategory::TimelapseVideo
            } else {
                CaptureCategory::Video
            }
        } else if upper.starts_with('C') || upper.starts_with("YIAC") || upper.contains("TL") {
            CaptureCategory::TimelapsePhoto
        } else if upper.starts_with('B') || upper.starts_with("YIBR") {
            CaptureCategory::Burst
        } else {
            CaptureCategory::Photo
        }
    }
}

pub fn extract_date_folder(raw: &str) -> Option<String> {
    let bytes = raw.as_bytes();
    if bytes.len() < 10 {
        return None;
    }
    for i in 0..=bytes.len() - 10 {
        let s = &bytes[i..i + 10];
        let is_sep = |b: u8| b == b'-' || b == b'/' || b == b'_';
        if s[0].is_ascii_digit()
            && s[1].is_ascii_digit()
            && s[2].is_ascii_digit()
            && s[3].is_ascii_digit()
            && is_sep(s[4])
            && s[5].is_ascii_digit()
            && s[6].is_ascii_digit()
            && is_sep(s[7])
            && s[8].is_ascii_digit()
            && s[9].is_ascii_digit()
        {
            return Some(format!(
                "{}-{}-{}",
                std::str::from_utf8(&s[0..4]).ok()?,
                std::str::from_utf8(&s[5..7]).ok()?,
                std::str::from_utf8(&s[8..10]).ok()?,
            ));
        }
    }
    None
}

pub const EDITABLE_KEYS_ORDER: &[&str] = &[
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
    "start_wifi_while_booted",
];

pub fn is_readonly_or_dangerous(key: &str) -> bool {
    matches!(
        key,
        "sw_version"
            | "hw_version"
            | "serial_number"
            | "camera_clock"
            | "sd_card_status"
            | "sdcard_need_format"
            | "app_status"
            | "restore_factory_settings"
            | "dev_reboot"
            | "restore_wifi"
            | "restore_bt"
            | "save_log"
    )
}

pub fn error_message_ko(rval: i64) -> String {
    match rval {
        0 => "성공".to_string(),
        -1 => "카메라 내부 오류가 발생했습니다.".to_string(),
        -3 => "카메라 응답 시간이 초과되었습니다.".to_string(),
        -4 => "세션 토큰이 만료되었습니다.".to_string(),
        -7 => "지원하지 않는 명령입니다.".to_string(),
        -9 => "잘못된 설정값입니다.".to_string(),
        -14 => "현재 상태에서는 변경할 수 없습니다. (녹화 중인지 확인하세요)".to_string(),
        -16 => "카메라가 다른 작업을 처리 중입니다.".to_string(),
        -17 => "SD카드가 없거나 인식할 수 없습니다.".to_string(),
        -18 => "SD카드 쓰기 보호 또는 메모리 오류가 발생했습니다.".to_string(),
        -21 => "카메라가 사용 중이거나 다른 기기와 연결되어 있습니다.".to_string(),
        -24 => "SD카드 저장 공간이 부족합니다.".to_string(),
        -27 => "SD카드가 없거나 쓰기 오류가 발생했습니다.".to_string(),
        other => format!("카메라 오류 (코드: {other})"),
    }
}

pub fn label_for_key(key: &str) -> &str {
    match key {
        "video_resolution" => "동영상 해상도",
        "video_quality" => "동영상 화질",
        "video_standard" => "영상 표준 (NTSC/PAL)",
        "rec_mode" | "record_mode" => "녹화 방식",
        "video_stamp" => "동영상 날짜 표시",
        "video_rotate" => "화면 180° 회전",
        "timelapse_video" => "타임랩스 영상 간격",
        "loop_record" | "loop_rec" => "루프 녹화 (블랙박스)",
        "auto_low_light" => "저조도 자동 보정",
        "photo_size" => "사진 해상도",
        "photo_quality" => "사진 화질",
        "photo_stamp" => "사진 날짜 표시",
        "capture_mode" => "사진 촬영 모드",
        "precise_cont_time" => "타임랩스 사진 간격",
        "precise_selftime" => "타이머 지연 시간",
        "burst_capture_number" => "연사 매수",
        "meter_mode" => "측광 모드",
        "warp_enable" => "렌즈 왜곡 보정",
        "piv_enable" => "녹화 중 사진 촬영 (PIV)",
        "dual_stream_status" => "듀얼 스트림 (라이브뷰/썸네일)",
        "preview_status" => "실시간 미리보기 (RTSP)",
        "led_mode" => "LED 표시등",
        "buzzer_volume" => "부저(효과음) 크기",
        "buzzer_ring" => "카메라 찾기 알림음",
        "auto_power_off" => "자동 전원 꺼짐",
        "system_mode" => "현재 시스템 모드",
        "system_default_mode" => "부팅 시 기본 모드",
        "capture_default_mode" => "기본 사진 모드",
        "start_wifi_while_booted" => "부팅 시 Wi-Fi 자동 켜기",
        "video_output_dev_type" => "AV 출력 방식",
        "camera_clock" => "카메라 시계",
        "sw_version" => "펌웨어 버전",
        "hw_version" => "하드웨어 버전",
        "serial_number" => "시리얼 번호",
        "sd_card_status" => "SD카드 상태",
        other => other,
    }
}

pub fn label_for_value(value: &str) -> &str {
    match value {
        "on" => "켜짐",
        "off" => "꺼짐",
        "S.Fine" => "최고 화질 (S.Fine)",
        "Fine" => "고화질 (Fine)",
        "Normal" => "보통 (Normal)",
        "date" => "날짜만",
        "time" => "시간만",
        "date/time" => "날짜 + 시간",
        "center" => "중앙 중점",
        "average" => "평균 측광",
        "spot" => "스팟 측광",
        "all enable" => "모두 켜기",
        "all disable" => "모두 끄기",
        "status enable" => "상태 LED만",
        "high" => "크게",
        "low" => "작게",
        "mute" => "무음",
        "record" => "일반 동영상",
        "record_timelapse" => "타임랩스 동영상",
        "record_loop" => "루프 녹화",
        "capture" => "사진 모드",
        "precise quality" => "일반 사진",
        "precise self quality" => "타이머 사진",
        "precise quality cont." => "타임랩스 사진",
        "burst quality" => "연속 촬영",
        "insert" => "장착됨",
        "remove" => "미장착",
        "3 minutes" => "3분",
        "5 minutes" => "5분",
        "10 minutes" => "10분",
        "0.5" => "0.5초",
        "1" => "1초",
        "2" => "2초",
        "5" => "5초",
        "10" => "10초",
        "30" => "30초",
        "60" => "60초",
        other => other,
    }
}

pub fn format_bytes(bytes: u64) -> String {
    const KB: f64 = 1024.0;
    const MB: f64 = KB * 1024.0;
    const GB: f64 = MB * 1024.0;
    let b = bytes as f64;
    if b >= GB {
        format!("{:.2} GB", b / GB)
    } else if b >= MB {
        format!("{:.1} MB", b / MB)
    } else if b >= KB {
        format!("{:.0} KB", b / KB)
    } else {
        format!("{bytes} B")
    }
}

pub fn format_duration(seconds: u64) -> String {
    let h = seconds / 3600;
    let m = (seconds % 3600) / 60;
    let s = seconds % 60;
    if h > 0 {
        format!("{h:02}:{m:02}:{s:02}")
    } else {
        format!("{m:02}:{s:02}")
    }
}
