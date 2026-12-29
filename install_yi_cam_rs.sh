#!/usr/bin/env bash
set -euo pipefail

if ! command -v cargo >/dev/null 2>&1; then
    echo "오류: Rust(cargo)가 설치되어 있지 않습니다."
    echo "먼저 Rust를 설치해 주세요: curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh"
    exit 1
fi

WS="$HOME/apps-workspace"
mkdir -p "$HOME/.local/bin"

if [ -f "$WS/Cargo.toml" ] && [ -d "$WS/crates/prefree-common" ]; then
    MODE="workspace"
    APP_DIR="$WS/apps/yi-cam-rs"
    echo "[1/4] ~/apps-workspace 감지됨 -> 워크스페이스 앱으로 설치합니다: $APP_DIR"
else
    MODE="standalone"
    APP_DIR="$HOME/yi-cam-rs"
    echo "[1/4] ~/apps-workspace 없음 -> 독립 앱으로 설치합니다: $APP_DIR"
fi
mkdir -p "$APP_DIR/src"

cat <<'__YI_EOF__' > "$APP_DIR/src/main.rs"
mod app;
mod labels;
mod live_view;
mod wifi;
mod yi_protocol;

use app::YiCamApp;
use eframe::egui;

fn main() -> eframe::Result<()> {
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_inner_size([1080.0, 700.0])
            .with_min_inner_size([840.0, 560.0]),
        ..Default::default()
    };

    eframe::run_native(
        "샤오미 Yi 1세대 제어기",
        options,
        Box::new(|cc| Ok(Box::new(YiCamApp::new(cc)))),
    )
}
__YI_EOF__

cat <<'__YI_EOF__' > "$APP_DIR/src/labels.rs"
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
__YI_EOF__

cat <<'__YI_EOF__' > "$APP_DIR/src/yi_protocol.rs"
use anyhow::{anyhow, bail, Context, Result};
use serde_json::{json, Value};
use std::collections::{BTreeMap, HashSet};
use std::fs::File;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{SocketAddr, TcpStream, ToSocketAddrs};
use std::path::{Path, PathBuf};
use std::process::Command;
use std::time::Duration;

use crate::labels::{error_message_ko, extract_date_folder, CaptureCategory};

pub const DEFAULT_HOST: &str = "192.168.42.1";
pub const DEFAULT_PORT: u16 = 7878;

#[derive(Debug, Clone)]
pub struct BatteryInfo {
    pub level: u8,
    pub charging: bool,
}

#[derive(Debug, Clone)]
pub struct SdSpaceInfo {
    pub free_bytes: u64,
    pub total_bytes: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MediaKind {
    Photo,
    Video,
}

#[derive(Debug, Clone)]
pub struct MediaItem {
    #[allow(dead_code)]
    pub folder: String,
    pub name: String,
    pub remote_path: String,
    pub http_path: String,
    pub size_bytes: u64,
    pub date_time: String,
    pub kind: MediaKind,
    pub category: CaptureCategory,
}

impl MediaItem {
    pub fn date_folder(&self) -> String {
        extract_date_folder(&self.date_time).unwrap_or_else(local_date_string)
    }

    /// <base_dir>/<촬영유형>/<YYYY-MM-DD>/<파일명> 경로 생성.
    pub fn organized_dest_path(&self, base_dir: &Path) -> PathBuf {
        base_dir
            .join(self.category.folder_name())
            .join(self.date_folder())
            .join(&self.name)
    }
}

#[derive(Debug, Clone)]
pub struct SettingOptions {
    pub key: String,
    pub permission: String,
    pub options: Vec<String>,
}

#[derive(Debug, Clone)]
pub struct CameraNotification {
    pub kind: String,
    #[allow(dead_code)]
    pub param: Option<String>,
}

/// Yi 1세대 TCP 7878 포트용 중괄호 깊이 기반 JSON 스트림 파서.
/// 개행 없이 연속 수신되는 여러 JSON 객체를 정확하게 분리한다.
#[derive(Default)]
pub struct JsonStreamParser {
    buf: String,
    depth: usize,
    in_string: bool,
    escape_next: bool,
    started: bool,
}

impl JsonStreamParser {
    pub fn feed(&mut self, chunk: &str) -> Vec<String> {
        let mut out = Vec::new();
        for ch in chunk.chars() {
            if !self.started {
                if ch == '{' {
                    self.started = true;
                    self.depth = 1;
                    self.in_string = false;
                    self.escape_next = false;
                    self.buf.clear();
                    self.buf.push(ch);
                }
                continue;
            }
            self.buf.push(ch);
            if self.in_string {
                if self.escape_next {
                    self.escape_next = false;
                } else if ch == '\\' {
                    self.escape_next = true;
                } else if ch == '"' {
                    self.in_string = false;
                }
            } else {
                match ch {
                    '"' => self.in_string = true,
                    '{' => self.depth += 1,
                    '}' => {
                        self.depth -= 1;
                        if self.depth == 0 {
                            out.push(std::mem::take(&mut self.buf));
                            self.started = false;
                        }
                    }
                    _ => {}
                }
            }
        }
        out
    }
}

pub struct YiClient {
    host: String,
    stream: TcpStream,
    token: i64,
    parser: JsonStreamParser,
    queued_objects: Vec<Value>,
}

impl YiClient {
    pub fn connect(host: &str, port: u16) -> Result<Self> {
        let addr_str = format!("{host}:{port}");
        let sock_addr: SocketAddr = addr_str
            .to_socket_addrs()
            .with_context(|| format!("주소 해석 실패: {addr_str}"))?
            .next()
            .ok_or_else(|| anyhow!("유효한 IP 주소를 찾지 못했습니다: {addr_str}"))?;

        let stream = TcpStream::connect_timeout(&sock_addr, Duration::from_secs(4))
            .with_context(|| {
                format!(
                    "카메라({addr_str})에 연결할 수 없습니다. YDXJ_ Wi-Fi 연결 상태와 다른 기기(스마트폰 앱) 연결 해제 여부를 확인하세요."
                )
            })?;
        stream.set_nodelay(true).ok();
        stream.set_read_timeout(Some(Duration::from_secs(8))).ok();
        stream.set_write_timeout(Some(Duration::from_secs(5))).ok();

        let mut client = Self {
            host: host.to_string(),
            stream,
            token: 0,
            parser: JsonStreamParser::default(),
            queued_objects: Vec::new(),
        };

        let (resp, _) = client.raw_request(&json!({ "msg_id": 257, "token": 0 }), 257)?;
        let rval = resp.get("rval").and_then(Value::as_i64).unwrap_or(-1);
        if rval != 0 {
            if rval == -21 || rval == -3 {
                bail!("다른 기기(스마트폰 앱 등)가 이미 카메라에 연결되어 있습니다. 스마트폰 앱에서 [연결 해제]를 누른 뒤 다시 시도하세요. (코드: {rval})");
            }
            bail!("{}", error_message_ko(rval));
        }
        let token = resp.get("param").and_then(Value::as_i64).unwrap_or(0);
        if token <= 0 {
            bail!("유효한 세션 토큰을 받지 못했습니다.");
        }
        client.token = token;
        Ok(client)
    }

    /// Wi-Fi 전환 직후 DHCP 할당 지연을 고려해 최대 max_attempts회 재시도한다.
    pub fn connect_with_retry(host: &str, port: u16, max_attempts: usize) -> Result<Self> {
        let mut last_err = None;
        for attempt in 0..max_attempts.max(1) {
            match Self::connect(host, port) {
                Ok(c) => return Ok(c),
                Err(e) => {
                    let msg = format!("{e:#}");
                    // 다른 기기 점유(-21/-3) 오류는 즉시 안내
                    if msg.contains("이미 카메라에 연결") {
                        return Err(e);
                    }
                    last_err = Some(e);
                    if attempt + 1 < max_attempts {
                        std::thread::sleep(Duration::from_millis(900));
                    }
                }
            }
        }
        Err(last_err.unwrap_or_else(|| anyhow!("카메라 연결에 실패했습니다.")))
    }

    pub fn host(&self) -> &str {
        &self.host
    }

    pub fn rtsp_url(&self) -> String {
        format!("rtsp://{}/live", self.host)
    }

    pub fn disconnect(mut self) {
        if self.token > 0 {
            let _ = self.raw_request(&json!({ "msg_id": 258, "token": self.token }), 258);
        }
    }

    fn read_more_objects(&mut self) -> Result<()> {
        let mut buf = [0u8; 4096];
        let n = self
            .stream
            .read(&mut buf)
            .context("카메라 응답 수신 중 오류가 발생했습니다.")?;
        if n == 0 {
            bail!("카메라 연결이 종료되었습니다.");
        }
        let chunk = String::from_utf8_lossy(&buf[..n]);
        for raw in self.parser.feed(&chunk) {
            if let Ok(v) = serde_json::from_str::<Value>(&raw) {
                self.queued_objects.push(v);
            }
        }
        Ok(())
    }

    fn raw_request(
        &mut self,
        payload: &Value,
        expected_msg_id: i64,
    ) -> Result<(Value, Vec<CameraNotification>)> {
        let serialized = serde_json::to_string(payload)?;
        self.stream
            .write_all(serialized.as_bytes())
            .context("카메라 명령 전송 실패")?;
        self.stream.flush().ok();

        let mut notifications = Vec::new();
        for _ in 0..40 {
            while let Some(obj) = if self.queued_objects.is_empty() {
                None
            } else {
                Some(self.queued_objects.remove(0))
            } {
                let msg_id = obj.get("msg_id").and_then(Value::as_i64).unwrap_or(-1);
                if msg_id == 7 {
                    let kind = obj
                        .get("type")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_string();
                    let param = obj.get("param").map(|p| match p {
                        Value::String(s) => s.clone(),
                        other => other.to_string(),
                    });
                    if !kind.is_empty() {
                        notifications.push(CameraNotification { kind, param });
                    }
                    continue;
                }
                if msg_id == expected_msg_id || msg_id == 0 {
                    return Ok((obj, notifications));
                }
            }
            self.read_more_objects()?;
        }
        bail!("카메라 응답 대기 시간이 초과되었습니다 (msg_id={expected_msg_id}).")
    }

    pub fn send_command(
        &mut self,
        msg_id: i64,
        key_type: Option<&str>,
        param: Option<Value>,
    ) -> Result<(Value, Vec<CameraNotification>)> {
        self.send_command_inner(msg_id, key_type, param, true)
    }

    fn send_command_inner(
        &mut self,
        msg_id: i64,
        key_type: Option<&str>,
        param: Option<Value>,
        allow_retry: bool,
    ) -> Result<(Value, Vec<CameraNotification>)> {
        let mut map = serde_json::Map::new();
        map.insert("msg_id".into(), json!(msg_id));
        map.insert("token".into(), json!(self.token));
        if let Some(t) = key_type {
            map.insert("type".into(), json!(t));
        }
        if let Some(p) = param.clone() {
            map.insert("param".into(), p);
        }

        let (resp, mut notes) = self.raw_request(&Value::Object(map), msg_id)?;
        let rval = resp.get("rval").and_then(Value::as_i64).unwrap_or(0);
        if rval == -4 && allow_retry {
            let (renew, renew_notes) =
                self.raw_request(&json!({ "msg_id": 257, "token": 0 }), 257)?;
            notes.extend(renew_notes);
            if renew.get("rval").and_then(Value::as_i64).unwrap_or(-1) == 0 {
                if let Some(new_token) = renew.get("param").and_then(Value::as_i64) {
                    self.token = new_token;
                    let (retry_resp, retry_notes) =
                        self.send_command_inner(msg_id, key_type, param, false)?;
                    notes.extend(retry_notes);
                    return Ok((retry_resp, notes));
                }
            }
        }
        if rval != 0 {
            bail!("{}", error_message_ko(rval));
        }
        Ok((resp, notes))
    }

    /// 비동기 알림(msg_id=7)을 짧은 타임아웃으로 폴링한다.
    pub fn poll_notifications(&mut self) -> Vec<CameraNotification> {
        let mut notes = Vec::new();
        let prev_timeout = self.stream.read_timeout().ok().flatten();
        let _ = self
            .stream
            .set_read_timeout(Some(Duration::from_millis(40)));
        let _ = self.read_more_objects();
        let _ = self.stream.set_read_timeout(prev_timeout);

        let mut remaining = Vec::new();
        for obj in self.queued_objects.drain(..) {
            if obj.get("msg_id").and_then(Value::as_i64) == Some(7) {
                let kind = obj
                    .get("type")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_string();
                let param = obj.get("param").map(|p| match p {
                    Value::String(s) => s.clone(),
                    other => other.to_string(),
                });
                if !kind.is_empty() {
                    notes.push(CameraNotification { kind, param });
                }
            } else {
                remaining.push(obj);
            }
        }
        self.queued_objects = remaining;
        notes
    }

    pub fn sync_clock_now(&mut self) -> Result<String> {
        let now_str = local_clock_string();
        self.set_setting("camera_clock", &now_str)?;
        Ok(now_str)
    }

    pub fn get_all_settings(&mut self) -> Result<BTreeMap<String, String>> {
        let (resp, _) = self.send_command(3, None, None)?;
        let mut map = BTreeMap::new();
        if let Some(arr) = resp.get("param").and_then(Value::as_array) {
            for item in arr {
                if let Some(obj) = item.as_object() {
                    for (k, v) in obj {
                        let s = match v {
                            Value::String(st) => st.clone(),
                            other => other.to_string(),
                        };
                        map.insert(k.clone(), s);
                    }
                }
            }
        }
        Ok(map)
    }

    pub fn set_setting(&mut self, key: &str, value: &str) -> Result<()> {
        self.send_command(2, Some(key), Some(json!(value)))?;
        Ok(())
    }

    pub fn get_setting_options(&mut self, key: &str) -> Result<SettingOptions> {
        let (resp, _) = self.send_command(9, None, Some(json!(key)))?;
        let permission = resp
            .get("permission")
            .and_then(Value::as_str)
            .unwrap_or("settable")
            .to_string();
        let options = resp
            .get("options")
            .and_then(Value::as_array)
            .map(|arr| {
                arr.iter()
                    .filter_map(|v| v.as_str().map(ToString::to_string))
                    .collect()
            })
            .unwrap_or_default();
        Ok(SettingOptions {
            key: key.to_string(),
            permission,
            options,
        })
    }

    pub fn get_battery(&mut self) -> Result<BatteryInfo> {
        let (resp, _) = self.send_command(13, None, None)?;
        let charging = resp
            .get("type")
            .and_then(Value::as_str)
            .map(|t| t.eq_ignore_ascii_case("adapter"))
            .unwrap_or(false);
        let level = match resp.get("param") {
            Some(Value::Number(n)) => n.as_u64().unwrap_or(0),
            Some(Value::String(s)) => s.parse::<u64>().unwrap_or(0),
            _ => 0,
        }
        .min(100) as u8;
        Ok(BatteryInfo { level, charging })
    }

    pub fn get_sd_space(&mut self) -> Result<SdSpaceInfo> {
        let (free_resp, _) = self.send_command(5, Some("free"), None)?;
        let (total_resp, _) = self.send_command(5, Some("total"), None)?;
        let free_raw = free_resp.get("param").and_then(Value::as_u64).unwrap_or(0);
        let total_raw = total_resp.get("param").and_then(Value::as_u64).unwrap_or(0);
        // Ambarella A7LS는 KB 단위를 반환한다.
        let mult = if (1..=999_999_999).contains(&total_raw) {
            1024
        } else {
            1
        };
        Ok(SdSpaceInfo {
            free_bytes: free_raw.saturating_mul(mult),
            total_bytes: total_raw.saturating_mul(mult),
        })
    }

    pub fn start_live_view(&mut self) -> Result<()> {
        let _ = self.set_setting("preview_status", "on");
        self.send_command(259, None, Some(json!("none_force")))?;
        Ok(())
    }

    pub fn start_recording(&mut self) -> Result<()> {
        self.send_command(513, None, None)?;
        Ok(())
    }

    pub fn stop_recording(&mut self) -> Result<()> {
        self.send_command(514, None, None)?;
        Ok(())
    }

    pub fn get_record_time_seconds(&mut self) -> Result<u64> {
        let (resp, _) = self.send_command(515, None, None)?;
        Ok(resp.get("param").and_then(Value::as_u64).unwrap_or(0))
    }

    pub fn take_photo(&mut self) -> Result<()> {
        self.send_command(769, None, None)?;
        Ok(())
    }

    pub fn stop_timelapse_photo(&mut self) -> Result<()> {
        self.send_command(770, None, None)?;
        Ok(())
    }

    pub fn delete_file(&mut self, remote_path: &str) -> Result<()> {
        self.send_command(1281, None, Some(json!(remote_path)))?;
        Ok(())
    }

    pub fn format_sd_card(&mut self) -> Result<()> {
        let prev = self.stream.read_timeout().ok().flatten();
        let _ = self.stream.set_read_timeout(Some(Duration::from_secs(20)));
        let res = self.send_command(4, None, Some(json!("D")));
        let _ = self.stream.set_read_timeout(prev);
        res?;
        Ok(())
    }

    pub fn list_media_files(&mut self) -> Result<Vec<MediaItem>> {
        self.send_command(1283, None, Some(json!("/tmp/fuse_d/DCIM")))?;
        let (root_resp, _) = self.send_command(1282, None, Some(json!(" -D -S")))?;
        let mut folders: Vec<String> = parse_listing(&root_resp)
            .into_iter()
            .filter_map(|(name, _)| name.strip_suffix('/').map(ToString::to_string))
            .collect();
        folders.sort_by(|a, b| natord::compare(b, a));

        let mut items = Vec::new();
        for folder in folders {
            let dir_path = format!("/tmp/fuse_d/DCIM/{folder}");
            self.send_command(1283, None, Some(json!(dir_path)))?;
            let (resp, _) = self.send_command(1282, None, Some(json!(" -D -S")))?;
            for (name, meta) in parse_listing(&resp) {
                if name.ends_with('/') {
                    continue;
                }
                let lower = name.to_ascii_lowercase();
                if lower.ends_with(".thm")
                    || lower.ends_with("_thm.mp4")
                    || lower.ends_with(".sec")
                {
                    continue;
                }
                let kind = if lower.ends_with(".jpg") || lower.ends_with(".jpeg") {
                    MediaKind::Photo
                } else if lower.ends_with(".mp4") || lower.ends_with(".mov") {
                    MediaKind::Video
                } else {
                    continue;
                };
                let (size_bytes, date_time) = parse_meta(&meta);
                let category = CaptureCategory::infer(&name, kind == MediaKind::Video, None);
                items.push(MediaItem {
                    remote_path: format!("/tmp/fuse_d/DCIM/{folder}/{name}"),
                    http_path: format!("/DCIM/{folder}/{name}"),
                    folder: folder.clone(),
                    name,
                    size_bytes,
                    date_time,
                    kind,
                    category,
                });
            }
        }

        items.sort_by(|a, b| {
            b.date_time
                .cmp(&a.date_time)
                .then_with(|| natord::compare(&b.name, &a.name))
        });
        Ok(items)
    }

    pub fn configure_rec_mode_if_supported(&mut self, timelapse: bool) {
        for key in ["rec_mode", "record_mode"] {
            if let Ok(info) = self.get_setting_options(key) {
                if info.permission != "settable" || info.options.is_empty() {
                    continue;
                }
                let chosen = if timelapse {
                    info.options
                        .iter()
                        .find(|o| o.to_ascii_lowercase().contains("timelapse"))
                        .cloned()
                } else {
                    info.options
                        .iter()
                        .find(|o| o.eq_ignore_ascii_case("record"))
                        .or_else(|| {
                            info.options.iter().find(|o| {
                                let lo = o.to_ascii_lowercase();
                                !lo.contains("timelapse") && !lo.contains("loop")
                            })
                        })
                        .cloned()
                };
                if let Some(val) = chosen {
                    let _ = self.set_setting(key, &val);
                }
            }
        }
    }

    pub fn fetch_timelapse_video_options(&mut self) -> Vec<String> {
        let from_cam: Vec<String> = self
            .get_setting_options("timelapse_video")
            .map(|o| o.options)
            .unwrap_or_default()
            .into_iter()
            .filter(|s| !s.trim().is_empty() && !s.eq_ignore_ascii_case("off"))
            .collect();
        if from_cam.is_empty() {
            ["0.5", "1", "2", "5", "10", "30", "60"]
                .iter()
                .map(|s| s.to_string())
                .collect()
        } else {
            from_cam
        }
    }

    pub fn fetch_timelapse_photo_options(&mut self) -> Vec<String> {
        let from_cam: Vec<String> = self
            .get_setting_options("precise_cont_time")
            .map(|o| o.options)
            .unwrap_or_default()
            .into_iter()
            .filter(|s| !s.trim().is_empty())
            .collect();
        if from_cam.is_empty() {
            [
                "0.5 sec", "1.0 sec", "2.0 sec", "5.0 sec", "10.0 sec", "30.0 sec", "60.0 sec",
            ]
            .iter()
            .map(|s| s.to_string())
            .collect()
        } else {
            from_cam
        }
    }
}

fn parse_listing(resp: &Value) -> Vec<(String, String)> {
    let mut out = Vec::new();
    if let Some(arr) = resp.get("listing").and_then(Value::as_array) {
        for item in arr {
            if let Some(obj) = item.as_object() {
                for (k, v) in obj {
                    out.push((k.clone(), v.as_str().unwrap_or("").to_string()));
                }
            }
        }
    }
    out
}

fn parse_meta(meta: &str) -> (u64, String) {
    if let Some((left, right)) = meta.split_once('|') {
        let bytes = left
            .trim()
            .split_whitespace()
            .next()
            .and_then(|s| s.parse::<u64>().ok())
            .unwrap_or(0);
        (bytes, right.trim().to_string())
    } else {
        (0, meta.trim().to_string())
    }
}

pub fn local_clock_string() -> String {
    if let Ok(output) = Command::new("date").arg("+%Y-%m-%d %H:%M:%S").output() {
        if output.status.success() {
            let s = String::from_utf8_lossy(&output.stdout).trim().to_string();
            if s.len() == 19 {
                return s;
            }
        }
    }
    "2026-01-01 00:00:00".to_string()
}

pub fn local_date_string() -> String {
    local_clock_string()
        .get(0..10)
        .unwrap_or("2026-01-01")
        .to_string()
}

/// 의존성 없는 순수 HTTP/1.1 GET (HTML 디렉터리 폴백용).
pub fn http_get_string(host: &str, http_port: u16, path: &str) -> Result<String> {
    let mut stream = TcpStream::connect_timeout(
        &format!("{host}:{http_port}")
            .to_socket_addrs()?
            .next()
            .ok_or_else(|| anyhow!("HTTP 주소 해석 실패"))?,
        Duration::from_secs(5),
    )?;
    stream.set_read_timeout(Some(Duration::from_secs(10))).ok();
    write!(
        stream,
        "GET {path} HTTP/1.1\r\nHost: {host}\r\nConnection: close\r\n\r\n"
    )?;
    stream.flush()?;

    let mut reader = BufReader::new(stream);
    let mut status_line = String::new();
    reader.read_line(&mut status_line)?;
    if !status_line.contains("200") {
        bail!("HTTP 오류: {}", status_line.trim());
    }
    loop {
        let mut line = String::new();
        reader.read_line(&mut line)?;
        if line == "\r\n" || line == "\n" || line.is_empty() {
            break;
        }
    }
    let mut body = String::new();
    reader.read_to_string(&mut body)?;
    Ok(body)
}

/// HTTP 디렉터리 리스팅 폴백 (TCP 1282 목록이 비어 있는 펌웨어 대응).
pub fn list_media_via_http(host: &str, http_port: u16) -> Result<Vec<MediaItem>> {
    let root_html = http_get_string(host, http_port, "/DCIM/")?;
    let mut folders: Vec<String> = extract_hrefs(&root_html)
        .into_iter()
        .map(|h| h.trim_end_matches('/').to_string())
        .filter(|h| h.to_ascii_uppercase().ends_with("MEDIA"))
        .collect::<HashSet<_>>()
        .into_iter()
        .collect();
    folders.sort_by(|a, b| natord::compare(b, a));

    let mut items = Vec::new();
    for folder in folders {
        let html = http_get_string(host, http_port, &format!("/DCIM/{folder}/"))?;
        let mut seen = HashSet::new();
        for href in extract_hrefs(&html) {
            let name = href.rsplit('/').next().unwrap_or(&href).to_string();
            if !seen.insert(name.clone()) {
                continue;
            }
            let lower = name.to_ascii_lowercase();
            if lower.ends_with(".thm") || lower.ends_with("_thm.mp4") || lower.ends_with(".sec") {
                continue;
            }
            let kind = if lower.ends_with(".jpg") || lower.ends_with(".jpeg") {
                MediaKind::Photo
            } else if lower.ends_with(".mp4") || lower.ends_with(".mov") {
                MediaKind::Video
            } else {
                continue;
            };
            let category = CaptureCategory::infer(&name, kind == MediaKind::Video, None);
            items.push(MediaItem {
                remote_path: format!("/tmp/fuse_d/DCIM/{folder}/{name}"),
                http_path: format!("/DCIM/{folder}/{name}"),
                folder: folder.clone(),
                name,
                size_bytes: 0,
                date_time: String::new(),
                kind,
                category,
            });
        }
    }
    items.sort_by(|a, b| natord::compare(&b.name, &a.name));
    Ok(items)
}

fn extract_hrefs(html: &str) -> Vec<String> {
    let mut out = Vec::new();
    let lower = html.to_ascii_lowercase();
    let mut pos = 0;
    while let Some(idx) = lower[pos..].find("href=\"") {
        let start = pos + idx + 6;
        if let Some(end_rel) = html[start..].find('"') {
            out.push(html[start..start + end_rel].to_string());
            pos = start + end_rel + 1;
        } else {
            break;
        }
    }
    out
}

/// 순수 HTTP/1.1 스트리밍 파일 다운로더 (진행률 콜백 지원).
pub fn download_file_http<F>(
    host: &str,
    http_port: u16,
    http_path: &str,
    expected_size: u64,
    dest_path: &Path,
    mut on_progress: F,
) -> Result<u64>
where
    F: FnMut(f32),
{
    let addr = format!("{host}:{http_port}")
        .to_socket_addrs()?
        .next()
        .ok_or_else(|| anyhow!("HTTP 주소 해석 실패"))?;
    let mut stream = TcpStream::connect_timeout(&addr, Duration::from_secs(5))?;
    stream.set_read_timeout(Some(Duration::from_secs(30))).ok();
    write!(
        stream,
        "GET {http_path} HTTP/1.1\r\nHost: {host}\r\nConnection: close\r\n\r\n"
    )?;
    stream.flush()?;

    let mut reader = BufReader::new(stream);
    let mut status_line = String::new();
    reader.read_line(&mut status_line)?;
    if !status_line.contains("200") {
        bail!("파일 다운로드 실패 ({})", status_line.trim());
    }

    let mut content_length: Option<u64> = None;
    loop {
        let mut line = String::new();
        reader.read_line(&mut line)?;
        if line == "\r\n" || line == "\n" || line.is_empty() {
            break;
        }
        if let Some((k, v)) = line.split_once(':') {
            if k.trim().eq_ignore_ascii_case("content-length") {
                content_length = v.trim().parse::<u64>().ok();
            }
        }
    }

    let total = content_length.unwrap_or(expected_size);
    let mut out = File::create(dest_path)
        .with_context(|| format!("저장 파일 생성 실패: {}", dest_path.display()))?;
    let mut buf = [0u8; 32 * 1024];
    let mut copied: u64 = 0;
    let mut last_pct: f32 = -1.0;

    loop {
        let n = reader.read(&mut buf)?;
        if n == 0 {
            break;
        }
        out.write_all(&buf[..n])?;
        copied += n as u64;
        if total > 0 {
            let pct = (copied as f32 / total as f32).clamp(0.0, 1.0);
            if pct - last_pct >= 0.02 || pct >= 1.0 {
                last_pct = pct;
                on_progress(pct);
            }
        }
    }
    out.flush()?;
    on_progress(1.0);
    Ok(copied)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;
    use std::thread;

    #[test]
    fn parser_splits_concatenated_and_partial_json() {
        let mut parser = JsonStreamParser::default();
        let a = parser.feed(r#"{"msg_id":7,"type":"vf_stop"}{"rval":0,"msg_id":257,"pa"#);
        assert_eq!(a.len(), 1);
        assert_eq!(a[0], r#"{"msg_id":7,"type":"vf_stop"}"#);

        let b = parser.feed(r#"ram":1}{"msg_id":7,"type":"photo_taken","param":"a\"b}c"}"#);
        assert_eq!(b.len(), 2);
        assert_eq!(b[0], r#"{"rval":0,"msg_id":257,"param":1}"#);
    }

    #[test]
    fn client_session_token_renewal_and_media_listing() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();

        let handle = thread::spawn(move || {
            let (mut sock, _) = listener.accept().unwrap();
            let mut parser = JsonStreamParser::default();
            let mut buf = [0u8; 4096];
            let mut token_seq = 1;
            let mut expired_once = false;
            let mut cwd = String::from("/tmp/fuse_d/DCIM");

            loop {
                let n = sock.read(&mut buf).unwrap();
                if n == 0 {
                    break;
                }
                let chunk = String::from_utf8_lossy(&buf[..n]);
                for raw in parser.feed(&chunk) {
                    let req: Value = serde_json::from_str(&raw).unwrap();
                    let msg_id = req["msg_id"].as_i64().unwrap();
                    let resp = match msg_id {
                        257 => {
                            let t = token_seq;
                            token_seq += 1;
                            format!(r#"{{"msg_id":7,"type":"vf_stop"}}{{"rval":0,"msg_id":257,"param":{t}}}"#)
                        }
                        258 => r#"{"rval":0,"msg_id":258}"#.to_string(),
                        2 => r#"{"rval":0,"msg_id":2}"#.to_string(),
                        3 => {
                            if !expired_once {
                                expired_once = true;
                                r#"{"rval":-4,"msg_id":3}"#.to_string()
                            } else {
                                r#"{"rval":0,"msg_id":3,"param":[{"video_resolution":"1920x1080 60P 16:9"},{"system_mode":"record"}]}"#.to_string()
                            }
                        }
                        5 => {
                            let kind = req["type"].as_str().unwrap();
                            let kb = if kind == "free" { 5_000_000 } else { 15_000_000 };
                            format!(r#"{{"rval":0,"msg_id":5,"param":{kb}}}"#)
                        }
                        13 => r#"{"rval":0,"msg_id":13,"type":"battery","param":"77"}"#.to_string(),
                        1283 => {
                            cwd = req["param"].as_str().unwrap().to_string();
                            r#"{"rval":0,"msg_id":1283}"#.to_string()
                        }
                        1282 => {
                            if cwd == "/tmp/fuse_d/DCIM" {
                                r#"{"rval":0,"msg_id":1282,"listing":[{"100MEDIA/":"2026-12-28 19:00:00"}]}"#.to_string()
                            } else {
                                r#"{"rval":0,"msg_id":1282,"listing":[{"YDXJ0001.jpg":"102400 bytes|2026-12-28 19:01:00"},{"YDXJ0002.mp4":"999999 bytes|2026-12-28 19:02:00"},{"YDXJ0002.THM":"1000 bytes|2026-12-28 19:02:00"}]}"#.to_string()
                            }
                        }
                        _ => format!(r#"{{"rval":0,"msg_id":{msg_id}}}"#),
                    };
                    sock.write_all(resp.as_bytes()).unwrap();
                    sock.flush().unwrap();
                    if msg_id == 258 {
                        return;
                    }
                }
            }
        });

        let mut client = YiClient::connect("127.0.0.1", port).unwrap();
        let clock = client.sync_clock_now().unwrap();
        assert_eq!(clock.len(), 19);

        let settings = client.get_all_settings().unwrap();
        assert_eq!(
            settings.get("video_resolution").map(String::as_str),
            Some("1920x1080 60P 16:9")
        );

        let bat = client.get_battery().unwrap();
        assert_eq!(bat.level, 77);
        assert!(!bat.charging);

        let sd = client.get_sd_space().unwrap();
        assert_eq!(sd.free_bytes, 5_000_000 * 1024);
        assert_eq!(sd.total_bytes, 15_000_000 * 1024);

        let files = client.list_media_files().unwrap();
        assert_eq!(files.len(), 2);
        assert_eq!(files[0].name, "YDXJ0002.mp4");
        assert_eq!(files[1].name, "YDXJ0001.jpg");

        client.disconnect();
        handle.join().unwrap();
    }

    #[test]
    fn http_downloader_streams_file_and_reports_progress() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let payload = vec![0x42u8; 64 * 1024];
        let payload_len = payload.len();

        let handle = thread::spawn(move || {
            let (mut sock, _) = listener.accept().unwrap();
            let mut req_buf = Vec::new();
            let mut tmp = [0u8; 256];
            while !req_buf.windows(4).any(|w| w == b"\r\n\r\n") {
                let n = sock.read(&mut tmp).unwrap_or(0);
                if n == 0 {
                    break;
                }
                req_buf.extend_from_slice(&tmp[..n]);
            }
            let header = format!(
                "HTTP/1.1 200 OK\r\nContent-Length: {payload_len}\r\nConnection: close\r\n\r\n"
            );
            sock.write_all(header.as_bytes()).unwrap();
            sock.write_all(&payload).unwrap();
            sock.flush().unwrap();
            let _ = sock.shutdown(std::net::Shutdown::Write);
            let _ = sock.read(&mut tmp);
        });

        let tmp_file = std::env::temp_dir().join("yi_cam_rs_download_test.bin");
        let mut last_progress = 0.0f32;
        let written = download_file_http(
            "127.0.0.1",
            port,
            "/DCIM/100MEDIA/YDXJ0001.jpg",
            payload_len as u64,
            &tmp_file,
            |p| last_progress = p,
        )
        .unwrap();

        assert_eq!(written, payload_len as u64);
        assert!((last_progress - 1.0).abs() < f32::EPSILON);
        let _ = std::fs::remove_file(&tmp_file);
        handle.join().unwrap();
    }

    #[test]
    fn organized_dest_path_groups_by_type_and_date() {
        let item = MediaItem {
            folder: "100MEDIA".to_string(),
            name: "YDXJ0009.mp4".to_string(),
            remote_path: "/tmp/fuse_d/DCIM/100MEDIA/YDXJ0009.mp4".to_string(),
            http_path: "/DCIM/100MEDIA/YDXJ0009.mp4".to_string(),
            size_bytes: 1000,
            date_time: "2026-12-29 14:40:00".to_string(),
            kind: MediaKind::Video,
            category: CaptureCategory::TimelapseVideo,
        };
        let p = item.organized_dest_path(Path::new("/home/prefree/YiCam"));
        assert_eq!(
            p,
            PathBuf::from("/home/prefree/YiCam/타임랩스_동영상/2026-12-29/YDXJ0009.mp4")
        );
    }
}
__YI_EOF__

cat <<'__YI_EOF__' > "$APP_DIR/src/live_view.rs"
use std::io::Read;
use std::process::{Child, Command, Stdio};
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc, Mutex,
};
use std::thread::{self, JoinHandle};
use std::time::Duration;

pub const LIVE_WIDTH: usize = 640;
pub const LIVE_HEIGHT: usize = 360;
const FRAME_BYTES: usize = LIVE_WIDTH * LIVE_HEIGHT * 3;

#[derive(Clone)]
pub struct LiveFrame {
    pub width: usize,
    pub height: usize,
    pub rgb: Vec<u8>,
    pub seq: u64,
}

/// Linux Mint PC에 설치된 ffmpeg를 백그라운드로 실행해
/// rtsp://192.168.42.1/live 스트림을 RGB24 프레임으로 디코딩한다.
pub struct LiveViewReceiver {
    stop_flag: Arc<AtomicBool>,
    latest_frame: Arc<Mutex<Option<LiveFrame>>>,
    status_text: Arc<Mutex<String>>,
    child_slot: Arc<Mutex<Option<Child>>>,
    worker: Option<JoinHandle<()>>,
}

impl LiveViewReceiver {
    pub fn start(rtsp_url: String) -> Self {
        let stop_flag = Arc::new(AtomicBool::new(false));
        let latest_frame = Arc::new(Mutex::new(None));
        let status_text = Arc::new(Mutex::new("라이브뷰 연결 중...".to_string()));
        let child_slot: Arc<Mutex<Option<Child>>> = Arc::new(Mutex::new(None));

        let s_flag = Arc::clone(&stop_flag);
        let s_frame = Arc::clone(&latest_frame);
        let s_status = Arc::clone(&status_text);
        let s_child = Arc::clone(&child_slot);

        let worker = thread::spawn(move || {
            let mut use_tcp = false; // Yi 1세대는 UDP 기본이 안정적, 실패 시 TCP 교대 재시도
            let mut seq: u64 = 0;

            while !s_flag.load(Ordering::Relaxed) {
                let transport = if use_tcp { "tcp" } else { "udp" };
                {
                    if let Ok(mut st) = s_status.lock() {
                        *st = format!("라이브뷰 스트림 수신 중 ({})...", transport.to_uppercase());
                    }
                }

                let spawn_res = Command::new("ffmpeg")
                    .args([
                        "-loglevel",
                        "error",
                        "-rtsp_transport",
                        transport,
                        "-fflags",
                        "nobuffer",
                        "-flags",
                        "low_delay",
                        "-i",
                        &rtsp_url,
                        "-vf",
                        &format!("scale={LIVE_WIDTH}:{LIVE_HEIGHT}"),
                        "-r",
                        "20",
                        "-f",
                        "rawvideo",
                        "-pix_fmt",
                        "rgb24",
                        "-",
                    ])
                    .stdin(Stdio::null())
                    .stdout(Stdio::piped())
                    .stderr(Stdio::null())
                    .spawn();

                let mut child = match spawn_res {
                    Ok(c) => c,
                    Err(e) => {
                        if let Ok(mut st) = s_status.lock() {
                            *st = format!("ffmpeg 실행 실패 (설치 필요: sudo apt install ffmpeg): {e}");
                        }
                        break;
                    }
                };

                let mut stdout = match child.stdout.take() {
                    Some(out) => out,
                    None => {
                        let _ = child.kill();
                        break;
                    }
                };

                if let Ok(mut slot) = s_child.lock() {
                    *slot = Some(child);
                }

                let mut buf = vec![0u8; FRAME_BYTES];
                let mut got_any_frame = false;
                while !s_flag.load(Ordering::Relaxed) {
                    if stdout.read_exact(&mut buf).is_ok() {
                        got_any_frame = true;
                        seq += 1;
                        if let Ok(mut guard) = s_frame.lock() {
                            *guard = Some(LiveFrame {
                                width: LIVE_WIDTH,
                                height: LIVE_HEIGHT,
                                rgb: buf.clone(),
                                seq,
                            });
                        }
                        if let Ok(mut st) = s_status.lock() {
                            *st = format!("실시간 라이브뷰 ({})", transport.to_uppercase());
                        }
                    } else {
                        break;
                    }
                }

                if let Ok(mut slot) = s_child.lock() {
                    if let Some(mut c) = slot.take() {
                        let _ = c.kill();
                        let _ = c.wait();
                    }
                }

                if s_flag.load(Ordering::Relaxed) {
                    break;
                }

                if !got_any_frame {
                    use_tcp = !use_tcp;
                }
                if let Ok(mut st) = s_status.lock() {
                    *st = "라이브뷰 재연결 대기 중...".to_string();
                }
                thread::sleep(Duration::from_millis(900));
            }
        });

        Self {
            stop_flag,
            latest_frame,
            status_text,
            child_slot,
            worker: Some(worker),
        }
    }

    pub fn latest_frame(&self) -> Option<LiveFrame> {
        self.latest_frame.lock().ok().and_then(|g| g.clone())
    }

    pub fn status(&self) -> String {
        self.status_text
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default()
    }

    pub fn stop(&mut self) {
        self.stop_flag.store(true, Ordering::Relaxed);
        if let Ok(mut slot) = self.child_slot.lock() {
            if let Some(mut c) = slot.take() {
                let _ = c.kill();
                let _ = c.wait();
            }
        }
        if let Some(handle) = self.worker.take() {
            let _ = handle.join();
        }
    }
}

impl Drop for LiveViewReceiver {
    fn drop(&mut self) {
        self.stop();
    }
}

/// 외부 플레이어(ffplay 또는 vlc)로 원본 RTSP 스트림 열기.
pub fn launch_external_player(rtsp_url: &str) -> Result<String, String> {
    if Command::new("ffplay")
        .args(["-fflags", "nobuffer", "-flags", "low_delay", "-window_title", "샤오미 Yi 1세대 라이브뷰", rtsp_url])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .is_ok()
    {
        return Ok("ffplay로 라이브뷰 창을 열었습니다.".to_string());
    }
    if Command::new("vlc")
        .args(["--network-caching=200", rtsp_url])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .is_ok()
    {
        return Ok("VLC로 라이브뷰 창을 열었습니다.".to_string());
    }
    Err("ffplay 또는 vlc를 찾지 못했습니다. (sudo apt install ffmpeg)".to_string())
}
__YI_EOF__

cat <<'__YI_EOF__' > "$APP_DIR/src/wifi.rs"
use anyhow::{anyhow, bail, Result};
use std::collections::HashMap;
use std::process::Command;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WifiNetwork {
    pub ssid: String,
    pub signal: u8,
    pub security: String,
    pub active: bool,
}

impl WifiNetwork {
    pub fn is_yi_camera(&self) -> bool {
        let up = self.ssid.to_ascii_uppercase();
        up.starts_with("YDXJ_") || up.starts_with("YDXJ") || up.starts_with("YI_")
    }
}

/// 현재 연결된 Wi-Fi SSID 조회 (Linux Mint NetworkManager `nmcli` / macOS `networksetup`).
pub fn current_wifi_ssid() -> Option<String> {
    if cfg!(target_os = "macos") {
        let dev = macos_wifi_device()?;
        let out = Command::new("networksetup")
            .args(["-getairportnetwork", &dev])
            .output()
            .ok()?;
        if !out.status.success() {
            return None;
        }
        let text = String::from_utf8_lossy(&out.stdout);
        let ssid = text.split_once(':')?.1.trim();
        if ssid.is_empty() || text.contains("not associated") {
            None
        } else {
            Some(ssid.to_string())
        }
    } else {
        let out = Command::new("nmcli")
            .env("LC_MESSAGES", "C")
            .args(["-t", "-f", "ACTIVE,SSID", "dev", "wifi"])
            .output()
            .ok()?;
        if !out.status.success() {
            return None;
        }
        let text = String::from_utf8_lossy(&out.stdout);
        for line in text.lines() {
            let fields = split_nmcli_terse_line(line);
            if fields.len() >= 2 && (fields[0] == "yes" || fields[0] == "예") {
                let ssid = fields[1].trim();
                if !ssid.is_empty() {
                    return Some(ssid.to_string());
                }
            }
        }
        None
    }
}

/// 주변 Wi-Fi 목록 스캔 (`YDXJ_` 카메라 Wi-Fi를 최상단에 우선 정렬).
pub fn scan_wifi_networks() -> Result<Vec<WifiNetwork>> {
    if cfg!(target_os = "macos") {
        scan_wifi_macos()
    } else {
        scan_wifi_nmcli()
    }
}

fn scan_wifi_nmcli() -> Result<Vec<WifiNetwork>> {
    if Command::new("nmcli").arg("--version").output().is_err() {
        bail!("nmcli(NetworkManager)를 찾지 못했습니다. 시스템 Wi-Fi 메뉴에서 YDXJ_ 네트워크에 직접 연결해 주세요.");
    }

    // rescan 시도 후 실패(예: 직전 스캔 쿨다운)하면 캐시 목록으로 폴백
    let mut out = Command::new("nmcli")
        .env("LC_MESSAGES", "C")
        .args([
            "-t",
            "-f",
            "ACTIVE,SSID,SIGNAL,SECURITY",
            "dev",
            "wifi",
            "list",
            "--rescan",
            "yes",
        ])
        .output()?;

    if !out.status.success() {
        if let Ok(cached) = Command::new("nmcli")
            .env("LC_MESSAGES", "C")
            .args(["-t", "-f", "ACTIVE,SSID,SIGNAL,SECURITY", "dev", "wifi", "list"])
            .output()
        {
            if cached.status.success() {
                out = cached;
            }
        }
    }

    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
        bail!(
            "Wi-Fi 스캔 실패: {}",
            if err.is_empty() {
                "Wi-Fi가 켜져 있는지 확인하세요."
            } else {
                &err
            }
        );
    }

    let text = String::from_utf8_lossy(&out.stdout);
    Ok(parse_nmcli_wifi_list(&text))
}

pub fn parse_nmcli_wifi_list(text: &str) -> Vec<WifiNetwork> {
    let mut by_ssid: HashMap<String, WifiNetwork> = HashMap::new();
    for line in text.lines() {
        let fields = split_nmcli_terse_line(line);
        if fields.len() < 4 {
            continue;
        }
        let active = fields[0] == "yes" || fields[0] == "예";
        let ssid = fields[1].trim().to_string();
        if ssid.is_empty() || ssid == "--" {
            continue;
        }
        let signal = fields[2].trim().parse::<u8>().unwrap_or(0);
        let security = fields[3].trim().to_string();

        by_ssid
            .entry(ssid.clone())
            .and_modify(|e| {
                if active {
                    e.active = true;
                }
                if signal > e.signal {
                    e.signal = signal;
                }
            })
            .or_insert(WifiNetwork {
                ssid,
                signal,
                security,
                active,
            });
    }

    let mut list: Vec<WifiNetwork> = by_ssid.into_values().collect();
    list.sort_by(|a, b| {
        b.is_yi_camera()
            .cmp(&a.is_yi_camera())
            .then_with(|| b.active.cmp(&a.active))
            .then_with(|| b.signal.cmp(&a.signal))
            .then_with(|| a.ssid.cmp(&b.ssid))
    });
    list
}

/// nmcli `-t` 출력에서 `\:` 이스케이프를 보존하며 `:` 기준으로 필드를 분리한다.
pub fn split_nmcli_terse_line(line: &str) -> Vec<String> {
    let mut fields = Vec::new();
    let mut cur = String::new();
    let mut escaped = false;
    for ch in line.chars() {
        if escaped {
            cur.push(ch);
            escaped = false;
        } else if ch == '\\' {
            escaped = true;
        } else if ch == ':' {
            fields.push(std::mem::take(&mut cur));
        } else {
            cur.push(ch);
        }
    }
    fields.push(cur);
    fields
}

/// 지정한 SSID Wi-Fi에 연결한다 (Linux Mint `nmcli` / macOS `networksetup`).
pub fn connect_wifi_network(ssid: &str, password: &str) -> Result<()> {
    if cfg!(target_os = "macos") {
        let dev = macos_wifi_device()
            .ok_or_else(|| anyhow!("macOS Wi-Fi 인터페이스를 찾지 못했습니다."))?;
        let mut cmd = Command::new("networksetup");
        cmd.args(["-setairportnetwork", &dev, ssid]);
        if !password.is_empty() {
            cmd.arg(password);
        }
        let out = cmd.output()?;
        let stdout = String::from_utf8_lossy(&out.stdout);
        let stderr = String::from_utf8_lossy(&out.stderr);
        if !out.status.success() || stdout.contains("Failed") || stdout.contains("Error") {
            bail!(
                "Wi-Fi 연결 실패 ({ssid}): {} {}",
                stdout.trim(),
                stderr.trim()
            );
        }
        Ok(())
    } else {
        // 1차: nmcli dev wifi connect <SSID> password <PW>
        let mut args = vec!["dev", "wifi", "connect", ssid];
        if !password.is_empty() {
            args.push("password");
            args.push(password);
        }
        let out = Command::new("nmcli").args(&args).output()?;
        if out.status.success() {
            return Ok(());
        }

        // 기존 손상된 프로필이 있으면 삭제 후 재시도
        let _ = Command::new("nmcli")
            .args(["connection", "delete", "id", ssid])
            .output();
        let retry = Command::new("nmcli").args(&args).output()?;
        if retry.status.success() {
            return Ok(());
        }

        let err = String::from_utf8_lossy(&retry.stderr).trim().to_string();
        let out_msg = String::from_utf8_lossy(&retry.stdout).trim().to_string();
        bail!(
            "Wi-Fi({ssid}) 연결 실패: {} {}",
            err,
            out_msg
        );
    }
}

/// 이전에 사용하던 일반 Wi-Fi 프로필로 빠르게 복귀.
pub fn reconnect_saved_wifi(ssid: &str) -> Result<()> {
    if cfg!(target_os = "macos") {
        connect_wifi_network(ssid, "")
    } else {
        let out = Command::new("nmcli")
            .args(["connection", "up", "id", ssid])
            .output()?;
        if out.status.success() {
            Ok(())
        } else {
            let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
            bail!("이전 Wi-Fi({ssid}) 복귀 실패: {err}")
        }
    }
}

fn macos_wifi_device() -> Option<String> {
    let out = Command::new("networksetup")
        .arg("-listallhardwareports")
        .output()
        .ok()?;
    let text = String::from_utf8_lossy(&out.stdout);
    let mut next_is_wifi = false;
    for line in text.lines() {
        let trimmed = line.trim();
        if trimmed.contains("Hardware Port: Wi-Fi") || trimmed.contains("Hardware Port: AirPort") {
            next_is_wifi = true;
        } else if next_is_wifi && trimmed.starts_with("Device:") {
            return Some(trimmed.trim_start_matches("Device:").trim().to_string());
        } else if trimmed.is_empty() {
            next_is_wifi = false;
        }
    }
    Some("en0".to_string())
}

fn scan_wifi_macos() -> Result<Vec<WifiNetwork>> {
    let airport = "/System/Library/PrivateFrameworks/Apple80211.framework/Versions/Current/Resources/airport";
    if let Ok(out) = Command::new(airport).arg("-s").output() {
        if out.status.success() {
            let text = String::from_utf8_lossy(&out.stdout);
            let cur = current_wifi_ssid();
            let mut by_ssid: HashMap<String, WifiNetwork> = HashMap::new();
            for line in text.lines().skip(1) {
                let trimmed = line.trim();
                if trimmed.is_empty() {
                    continue;
                }
                // BSSID(xx:xx:xx:xx:xx:xx) 앞부분이 SSID
                if let Some(mac_pos) = find_mac_index(trimmed) {
                    let ssid = trimmed[..mac_pos].trim().to_string();
                    if ssid.is_empty() {
                        continue;
                    }
                    let active = cur.as_deref() == Some(ssid.as_str());
                    by_ssid.entry(ssid.clone()).or_insert(WifiNetwork {
                        ssid,
                        signal: 80,
                        security: "WPA2".to_string(),
                        active,
                    });
                }
            }
            let mut list: Vec<WifiNetwork> = by_ssid.into_values().collect();
            list.sort_by(|a, b| b.is_yi_camera().cmp(&a.is_yi_camera()).then_with(|| a.ssid.cmp(&b.ssid)));
            return Ok(list);
        }
    }
    bail!("macOS에서 Wi-Fi 자동 스캔을 사용할 수 없습니다. 상단 Wi-Fi 메뉴에서 YDXJ_ 네트워크에 직접 연결해 주세요.")
}

fn find_mac_index(s: &str) -> Option<usize> {
    let b = s.as_bytes();
    if b.len() < 17 {
        return None;
    }
    for i in 0..=b.len() - 17 {
        let seg = &b[i..i + 17];
        let is_mac = seg[2] == b':'
            && seg[5] == b':'
            && seg[8] == b':'
            && seg[11] == b':'
            && seg[14] == b':'
            && seg
                .iter()
                .enumerate()
                .all(|(idx, ch)| idx % 3 == 2 || ch.is_ascii_hexdigit());
        if is_mac {
            return Some(i);
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_nmcli_wifi_list_and_prioritizes_ydxj() {
        let sample = "\
yes:HomeWifi:82:WPA2
no:Cafe\\:5G:65:WPA2
no:YDXJ_1234567:74:WPA2
no:YDXJ_1234567:50:WPA2
no::40:WPA2
";
        let list = parse_nmcli_wifi_list(sample);
        assert_eq!(list.len(), 3);
        assert_eq!(list[0].ssid, "YDXJ_1234567");
        assert!(list[0].is_yi_camera());
        assert_eq!(list[0].signal, 74);
        assert_eq!(list[1].ssid, "HomeWifi");
        assert!(list[1].active);
        assert_eq!(list[2].ssid, "Cafe:5G");
    }
}
__YI_EOF__

cat <<'__YI_EOF__' > "$APP_DIR/src/app.rs"
use eframe::egui;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap};
use std::path::PathBuf;
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::thread;
use std::time::{Duration, Instant};

use crate::labels::{
    format_bytes, format_duration, is_readonly_or_dangerous, label_for_key, label_for_value,
    CaptureCategory, ShootMode, EDITABLE_KEYS_ORDER,
};
use crate::live_view::{launch_external_player, LiveViewReceiver};
use crate::wifi::{
    connect_wifi_network, current_wifi_ssid, reconnect_saved_wifi, scan_wifi_networks, WifiNetwork,
};
use crate::yi_protocol::{
    download_file_http, list_media_via_http, BatteryInfo, MediaItem, MediaKind, SdSpaceInfo,
    SettingOptions, YiClient, DEFAULT_HOST, DEFAULT_PORT,
};

fn default_wifi_password() -> String {
    "1234567890".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct AppConfig {
    host: String,
    download_dir: PathBuf,
    auto_sync_clock: bool,
    #[serde(default = "default_wifi_password")]
    wifi_password: String,
}

impl Default for AppConfig {
    fn default() -> Self {
        let dl = dirs::download_dir()
            .or_else(dirs::home_dir)
            .unwrap_or_else(|| PathBuf::from("."))
            .join("YiCam");
        Self {
            host: DEFAULT_HOST.to_string(),
            download_dir: dl,
            auto_sync_clock: true,
            wifi_password: default_wifi_password(),
        }
    }
}

fn config_path() -> PathBuf {
    dirs::config_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join("prefree-apps")
        .join("yi-cam-rs")
        .join("config.json")
}

fn load_app_config() -> AppConfig {
    let path = config_path();
    std::fs::read_to_string(path)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

fn save_app_config(cfg: &AppConfig) {
    let path = config_path();
    if let Some(parent) = path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    if let Ok(text) = serde_json::to_string_pretty(cfg) {
        let _ = std::fs::write(path, text);
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Tab {
    Control,
    Gallery,
    Settings,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum GalleryFilter {
    All,
    Photo,
    Video,
}

enum WorkerCmd {
    ScanWifi,
    AutoConnectYiWifi {
        password: String,
        host: String,
        auto_sync_clock: bool,
    },
    ConnectWifiAndCamera {
        ssid: String,
        password: String,
        host: String,
        auto_sync_clock: bool,
    },
    RestorePreviousWifi(String),
    Connect { host: String, auto_sync_clock: bool },
    Disconnect,
    RestartLiveView,
    SelectMode(ShootMode),
    SetTimelapseVideoInterval(String),
    SetTimelapsePhotoInterval(String),
    TriggerShutter {
        mode: ShootMode,
        currently_recording: bool,
        currently_tl_photo: bool,
        selftime_secs: u64,
    },
    SyncClock,
    FetchOptions(String),
    ApplySetting { key: String, value: String },
    RefreshGallery,
    DownloadFile { item: MediaItem, dest_dir: PathBuf },
    DownloadMany { items: Vec<MediaItem>, dest_dir: PathBuf },
    DeleteFile(MediaItem),
    FormatSd,
}

enum WorkerEvent {
    WifiScanned {
        current_ssid: Option<String>,
        networks: Vec<WifiNetwork>,
    },
    WifiStatus {
        current_ssid: Option<String>,
        message: String,
    },
    PreviousWifiSaved(String),
    Connected {
        host: String,
        settings: BTreeMap<String, String>,
        tl_video_options: Vec<String>,
        tl_photo_options: Vec<String>,
        battery: Option<BatteryInfo>,
        sd_space: Option<SdSpaceInfo>,
        is_recording: bool,
        is_tl_photo: bool,
        record_secs: u64,
        vf_started: bool,
        message: String,
    },
    Disconnected(String),
    Battery(BatteryInfo),
    SdSpace(SdSpaceInfo),
    SettingsUpdated {
        settings: BTreeMap<String, String>,
        tl_video_options: Option<Vec<String>>,
        tl_photo_options: Option<Vec<String>>,
        restart_vf: bool,
        message: String,
    },
    RecordingState {
        recording: bool,
        saving: bool,
        secs: u64,
        gallery_dirty: bool,
        message: String,
    },
    PhotoCaptureState {
        capturing: bool,
        gallery_dirty: bool,
        message: String,
    },
    TimelapsePhotoState {
        running: bool,
        gallery_dirty: bool,
        message: String,
    },
    OptionsLoaded(SettingOptions),
    GalleryLoaded(Vec<MediaItem>),
    DownloadProgress {
        remote_path: String,
        progress: f32,
    },
    DownloadFinished {
        remote_path: String,
        saved_to: String,
    },
    DownloadFailed {
        remote_path: String,
        error: String,
    },
    FileDeleted {
        remote_path: String,
        name: String,
    },
    SdFormatted(Option<SdSpaceInfo>),
    RestartLiveReceiver(String),
    Info(String),
    Error(String),
}

pub struct YiCamApp {
    config: AppConfig,
    tab: Tab,
    gallery_filter: GalleryFilter,
    connected: bool,
    busy: bool,

    current_ssid: Option<String>,
    previous_wifi_ssid: Option<String>,
    wifi_networks: Vec<WifiNetwork>,
    scanning_wifi: bool,

    settings: BTreeMap<String, String>,
    tl_video_options: Vec<String>,
    tl_photo_options: Vec<String>,
    battery: Option<BatteryInfo>,
    sd_space: Option<SdSpaceInfo>,
    is_recording: bool,
    is_tl_photo: bool,
    is_photo_capturing: bool,
    is_saving_media: bool,
    record_seconds: u64,
    last_record_tick: Instant,

    media_files: Vec<MediaItem>,
    loading_gallery: bool,
    gallery_dirty: bool,
    pending_gallery_refresh: bool,
    download_progress: HashMap<String, f32>,

    active_options: Option<SettingOptions>,
    pending_delete: Option<MediaItem>,
    confirm_format_sd: bool,

    status_banner: String,
    error_banner: Option<String>,

    live_receiver: Option<LiveViewReceiver>,
    live_texture: Option<egui::TextureHandle>,
    last_frame_seq: u64,

    cmd_tx: Sender<WorkerCmd>,
    evt_rx: Receiver<WorkerEvent>,
}

impl YiCamApp {
    pub fn new(cc: &eframe::CreationContext<'_>) -> Self {
        prefree_common::fonts::setup_korean_fonts(&cc.egui_ctx);
        let config = load_app_config();

        let (cmd_tx, cmd_rx) = mpsc::channel::<WorkerCmd>();
        let (evt_tx, evt_rx) = mpsc::channel::<WorkerEvent>();
        spawn_worker(cmd_rx, evt_tx);

        // 앱 시작 시 주변 Wi-Fi 및 현재 연결 상태를 자동 스캔한다.
        let _ = cmd_tx.send(WorkerCmd::ScanWifi);

        Self {
            config,
            tab: Tab::Control,
            gallery_filter: GalleryFilter::All,
            connected: false,
            busy: false,
            current_ssid: None,
            previous_wifi_ssid: None,
            wifi_networks: Vec::new(),
            scanning_wifi: true,
            settings: BTreeMap::new(),
            tl_video_options: ["0.5", "1", "2", "5", "10", "30", "60"]
                .iter()
                .map(|s| s.to_string())
                .collect(),
            tl_photo_options: [
                "0.5 sec", "1.0 sec", "2.0 sec", "5.0 sec", "10.0 sec", "30.0 sec", "60.0 sec",
            ]
            .iter()
            .map(|s| s.to_string())
            .collect(),
            battery: None,
            sd_space: None,
            is_recording: false,
            is_tl_photo: false,
            is_photo_capturing: false,
            is_saving_media: false,
            record_seconds: 0,
            last_record_tick: Instant::now(),
            media_files: Vec::new(),
            loading_gallery: false,
            gallery_dirty: true,
            pending_gallery_refresh: false,
            download_progress: HashMap::new(),
            active_options: None,
            pending_delete: None,
            confirm_format_sd: false,
            status_banner: "주변 YDXJ_ 카메라 Wi-Fi를 찾는 중...".to_string(),
            error_banner: None,
            live_receiver: None,
            live_texture: None,
            last_frame_seq: 0,
            cmd_tx,
            evt_rx,
        }
    }

    fn is_capture_or_saving(&self) -> bool {
        self.is_recording || self.is_tl_photo || self.is_photo_capturing || self.is_saving_media
    }

    fn selftime_secs(&self) -> u64 {
        self.settings
            .get("precise_selftime")
            .and_then(|s| s.chars().filter(|c| c.is_ascii_digit()).collect::<String>().parse().ok())
            .unwrap_or(5)
    }

    fn current_mode(&self) -> ShootMode {
        let sys = self
            .settings
            .get("system_mode")
            .map(String::as_str)
            .unwrap_or("record");
        let cap = self
            .settings
            .get("capture_mode")
            .map(String::as_str)
            .unwrap_or("precise quality");
        let tl_vid = self
            .settings
            .get("timelapse_video")
            .map(String::as_str)
            .unwrap_or("off");
        let rec_mode = self
            .settings
            .get("rec_mode")
            .or_else(|| self.settings.get("record_mode"))
            .map(String::as_str)
            .unwrap_or("");

        if sys == "record" {
            let is_tl = (!tl_vid.is_empty() && !tl_vid.eq_ignore_ascii_case("off"))
                || rec_mode.to_ascii_lowercase().contains("timelapse");
            if is_tl {
                ShootMode::TimelapseVideo
            } else {
                ShootMode::Video
            }
        } else {
            let cap_lo = cap.to_ascii_lowercase();
            if cap_lo.contains("cont") {
                ShootMode::TimelapsePhoto
            } else if cap_lo.contains("burst") {
                ShootMode::Burst
            } else if cap_lo.contains("self") {
                ShootMode::Timer
            } else {
                ShootMode::Photo
            }
        }
    }

    fn start_live_receiver(&mut self, rtsp_url: String) {
        self.stop_live_receiver();
        self.live_receiver = Some(LiveViewReceiver::start(rtsp_url));
    }

    fn stop_live_receiver(&mut self) {
        if let Some(mut recv) = self.live_receiver.take() {
            recv.stop();
        }
        self.last_frame_seq = 0;
    }

    fn request_gallery_refresh_safely(&mut self) {
        if self.is_recording || self.is_tl_photo {
            self.status_banner = "촬영 중에는 SD카드 저장 보호를 위해 갤러리 조회가 대기됩니다.".to_string();
            return;
        }
        if self.is_photo_capturing || self.is_saving_media {
            self.pending_gallery_refresh = true;
            self.status_banner = "방금 촬영한 파일을 SD카드에 저장 중입니다. 완료 즉시 목록을 자동으로 불러옵니다.".to_string();
            return;
        }
        if !self.loading_gallery {
            self.loading_gallery = true;
            self.pending_gallery_refresh = false;
            let _ = self.cmd_tx.send(WorkerCmd::RefreshGallery);
        }
    }

    fn maybe_run_pending_gallery_refresh(&mut self) {
        if self.pending_gallery_refresh && !self.is_capture_or_saving() && !self.loading_gallery {
            self.pending_gallery_refresh = false;
            self.loading_gallery = true;
            let _ = self.cmd_tx.send(WorkerCmd::RefreshGallery);
        }
    }

    fn process_events(&mut self, ctx: &egui::Context) {
        while let Ok(evt) = self.evt_rx.try_recv() {
            match evt {
                WorkerEvent::Connected {
                    host,
                    settings,
                    tl_video_options,
                    tl_photo_options,
                    battery,
                    sd_space,
                    is_recording,
                    is_tl_photo,
                    record_secs,
                    vf_started,
                    message,
                } => {
                    self.connected = true;
                    self.busy = false;
                    self.settings = settings;
                    self.tl_video_options = tl_video_options;
                    self.tl_photo_options = tl_photo_options;
                    self.battery = battery;
                    self.sd_space = sd_space;
                    self.is_recording = is_recording;
                    self.is_tl_photo = is_tl_photo;
                    self.is_photo_capturing = false;
                    self.is_saving_media = false;
                    self.gallery_dirty = true;
                    self.pending_gallery_refresh = false;
                    self.record_seconds = record_secs;
                    self.last_record_tick = Instant::now();
                    self.error_banner = None;
                    self.status_banner = message;
                    if vf_started {
                        self.start_live_receiver(format!("rtsp://{host}/live"));
                    }
                }
                WorkerEvent::Disconnected(msg) => {
                    self.connected = false;
                    self.busy = false;
                    self.is_recording = false;
                    self.is_tl_photo = false;
                    self.is_photo_capturing = false;
                    self.is_saving_media = false;
                    self.pending_gallery_refresh = false;
                    self.record_seconds = 0;
                    self.stop_live_receiver();
                    self.status_banner = msg;
                }
                WorkerEvent::Battery(b) => self.battery = Some(b),
                WorkerEvent::SdSpace(s) => self.sd_space = Some(s),
                WorkerEvent::SettingsUpdated {
                    settings,
                    tl_video_options,
                    tl_photo_options,
                    restart_vf,
                    message,
                } => {
                    self.busy = false;
                    self.settings = settings;
                    if let Some(opts) = tl_video_options {
                        self.tl_video_options = opts;
                    }
                    if let Some(opts) = tl_photo_options {
                        self.tl_photo_options = opts;
                    }
                    self.error_banner = None;
                    self.status_banner = message;
                    if restart_vf {
                        let url = format!("rtsp://{}/live", self.config.host);
                        self.start_live_receiver(url);
                    }
                }
                WorkerEvent::RecordingState {
                    recording,
                    saving,
                    secs,
                    gallery_dirty,
                    message,
                } => {
                    self.busy = false;
                    self.is_recording = recording;
                    self.is_saving_media = saving;
                    self.record_seconds = secs;
                    self.last_record_tick = Instant::now();
                    if gallery_dirty {
                        self.gallery_dirty = true;
                    }
                    self.status_banner = message;
                    self.maybe_run_pending_gallery_refresh();
                }
                WorkerEvent::PhotoCaptureState {
                    capturing,
                    gallery_dirty,
                    message,
                } => {
                    self.busy = false;
                    self.is_photo_capturing = capturing;
                    if gallery_dirty {
                        self.gallery_dirty = true;
                    }
                    self.status_banner = message;
                    self.maybe_run_pending_gallery_refresh();
                }
                WorkerEvent::TimelapsePhotoState {
                    running,
                    gallery_dirty,
                    message,
                } => {
                    self.busy = false;
                    self.is_tl_photo = running;
                    if !running {
                        self.is_photo_capturing = false;
                    }
                    if gallery_dirty {
                        self.gallery_dirty = true;
                    }
                    self.status_banner = message;
                    self.maybe_run_pending_gallery_refresh();
                }
                WorkerEvent::OptionsLoaded(opts) => {
                    self.busy = false;
                    self.active_options = Some(opts);
                }
                WorkerEvent::GalleryLoaded(items) => {
                    self.loading_gallery = false;
                    self.gallery_dirty = false;
                    self.pending_gallery_refresh = false;
                    self.status_banner = format!("SD카드 파일 {}개를 불러왔습니다.", items.len());
                    self.media_files = items;
                }
                WorkerEvent::DownloadProgress {
                    remote_path,
                    progress,
                } => {
                    self.download_progress.insert(remote_path, progress);
                }
                WorkerEvent::DownloadFinished {
                    remote_path,
                    saved_to,
                } => {
                    self.download_progress.remove(&remote_path);
                    self.status_banner = format!("저장 완료: {saved_to}");
                }
                WorkerEvent::DownloadFailed { remote_path, error } => {
                    self.download_progress.remove(&remote_path);
                    self.error_banner = Some(error);
                }
                WorkerEvent::FileDeleted { remote_path, name } => {
                    self.busy = false;
                    self.media_files.retain(|m| m.remote_path != remote_path);
                    self.status_banner = format!("{name} 파일을 삭제했습니다.");
                }
                WorkerEvent::SdFormatted(space) => {
                    self.busy = false;
                    self.media_files.clear();
                    self.gallery_dirty = false;
                    self.sd_space = space;
                    self.status_banner = "SD카드 포맷이 완료되었습니다.".to_string();
                }
                WorkerEvent::RestartLiveReceiver(rtsp_url) => {
                    self.busy = false;
                    self.start_live_receiver(rtsp_url);
                    self.status_banner = "라이브뷰 스트림을 다시 연결했습니다.".to_string();
                }
                WorkerEvent::WifiScanned {
                    current_ssid,
                    networks,
                } => {
                    self.scanning_wifi = false;
                    self.current_ssid = current_ssid;
                    let yi_count = networks.iter().filter(|n| n.is_yi_camera()).count();
                    self.wifi_networks = networks;
                    self.status_banner = if yi_count > 0 {
                        format!("Yi 카메라 Wi-Fi {yi_count}개를 찾았습니다. 아래 버튼을 눌러 연결하세요.")
                    } else {
                        "주변 Wi-Fi 스캔 완료 (YDXJ_ 카메라 Wi-Fi가 안 보이면 카메라 Wi-Fi 버튼을 눌러 켜세요.)".to_string()
                    };
                }
                WorkerEvent::WifiStatus {
                    current_ssid,
                    message,
                } => {
                    self.current_ssid = current_ssid;
                    self.status_banner = message;
                }
                WorkerEvent::PreviousWifiSaved(prev) => {
                    self.previous_wifi_ssid = Some(prev);
                }
                WorkerEvent::Info(msg) => {
                    self.busy = false;
                    self.scanning_wifi = false;
                    self.error_banner = None;
                    self.status_banner = msg;
                }
                WorkerEvent::Error(err) => {
                    self.busy = false;
                    self.scanning_wifi = false;
                    self.loading_gallery = false;
                    self.is_photo_capturing = false;
                    self.is_saving_media = false;
                    self.error_banner = Some(err);
                }
            }
        }

        if let Some(ref recv) = self.live_receiver {
            if let Some(frame) = recv.latest_frame() {
                if frame.seq != self.last_frame_seq {
                    self.last_frame_seq = frame.seq;
                    let image = egui::ColorImage::from_rgb([frame.width, frame.height], &frame.rgb);
                    match &mut self.live_texture {
                        Some(tex) => tex.set(image, egui::TextureOptions::LINEAR),
                        None => {
                            self.live_texture = Some(ctx.load_texture(
                                "yi_live_view",
                                image,
                                egui::TextureOptions::LINEAR,
                            ));
                        }
                    }
                }
            }
        }

        if self.connected && self.is_recording {
            let elapsed = self.last_record_tick.elapsed().as_secs();
            if elapsed >= 1 {
                self.record_seconds += elapsed;
                self.last_record_tick = Instant::now();
            }
        }
    }

    fn render_top_bar(&mut self, ui: &mut egui::Ui) {
        ui.horizontal(|ui| {
            ui.heading("샤오미 Yi 1세대 제어기");
            ui.separator();

            ui.label("카메라 IP:");
            let resp = ui.add_enabled(
                !self.connected,
                egui::TextEdit::singleline(&mut self.config.host).desired_width(120.0),
            );
            if resp.changed() {
                save_app_config(&self.config);
            }

            if !self.connected {
                if ui
                    .add_enabled(!self.busy, egui::Button::new("카메라 연결"))
                    .clicked()
                {
                    self.busy = true;
                    self.error_banner = None;
                    self.status_banner = format!("{} 연결 중...", self.config.host);
                    let _ = self.cmd_tx.send(WorkerCmd::Connect {
                        host: self.config.host.trim().to_string(),
                        auto_sync_clock: self.config.auto_sync_clock,
                    });
                }
            } else {
                if ui.button("연결 해제").clicked() {
                    let _ = self.cmd_tx.send(WorkerCmd::Disconnect);
                }
                ui.separator();
                if let Some(ref b) = self.battery {
                    let icon = if b.charging { "충전중" } else { "배터리" };
                    ui.colored_label(
                        if b.level <= 20 {
                            egui::Color32::from_rgb(239, 83, 80)
                        } else {
                            egui::Color32::from_rgb(139, 195, 74)
                        },
                        format!("{icon} {}%", b.level),
                    );
                }
                if let Some(ref sd) = self.sd_space {
                    ui.separator();
                    ui.label(format!(
                        "SD 여유 {} / {}",
                        format_bytes(sd.free_bytes),
                        format_bytes(sd.total_bytes)
                    ));
                }
            }
        });

        ui.add_space(4.0);
        ui.horizontal(|ui| {
            if let Some(ref err) = self.error_banner {
                ui.colored_label(egui::Color32::from_rgb(255, 110, 110), format!("오류: {err}"));
            } else {
                ui.colored_label(egui::Color32::from_rgb(180, 200, 180), &self.status_banner);
            }
        });
    }

    fn render_control_tab(&mut self, ui: &mut egui::Ui) {
        let mode = self.current_mode();
        let locked = self.is_capture_or_saving();

        ui.columns(2, |cols| {
            // 좌측: 실시간 RTSP 라이브뷰
            cols[0].group(|ui| {
                ui.horizontal(|ui| {
                    ui.strong("실시간 라이브뷰 (RTSP)");
                    if self.is_recording {
                        ui.colored_label(
                            egui::Color32::from_rgb(239, 83, 80),
                            format!("● REC {}", format_duration(self.record_seconds)),
                        );
                    } else if self.is_tl_photo {
                        ui.colored_label(
                            egui::Color32::from_rgb(139, 195, 74),
                            "● 타임랩스 사진 촬영 중",
                        );
                    } else if self.is_photo_capturing || self.is_saving_media {
                        ui.colored_label(
                            egui::Color32::from_rgb(255, 202, 40),
                            "● SD카드 저장 중...",
                        );
                    }
                });
                ui.add_space(4.0);

                let avail_w = ui.available_width().max(320.0);
                let view_h = avail_w * 9.0 / 16.0;
                if let Some(ref tex) = self.live_texture {
                    ui.image((tex.id(), egui::vec2(avail_w, view_h)));
                } else {
                    let (rect, _) =
                        ui.allocate_exact_size(egui::vec2(avail_w, view_h), egui::Sense::hover());
                    ui.painter()
                        .rect_filled(rect, 6.0, egui::Color32::from_rgb(18, 20, 24));
                    let msg = self
                        .live_receiver
                        .as_ref()
                        .map(LiveViewReceiver::status)
                        .unwrap_or_else(|| "라이브뷰 대기 중".to_string());
                    ui.painter().text(
                        rect.center(),
                        egui::Align2::CENTER_CENTER,
                        msg,
                        egui::FontId::proportional(15.0),
                        egui::Color32::LIGHT_GRAY,
                    );
                }

                ui.add_space(6.0);
                ui.horizontal(|ui| {
                    if ui
                        .add_enabled(
                            !self.is_photo_capturing && !self.is_saving_media,
                            egui::Button::new("라이브뷰 다시 연결"),
                        )
                        .clicked()
                    {
                        self.busy = true;
                        let _ = self.cmd_tx.send(WorkerCmd::RestartLiveView);
                    }
                    if ui.button("외부 플레이어로 열기 (ffplay/VLC)").clicked() {
                        let url = format!("rtsp://{}/live", self.config.host);
                        match launch_external_player(&url) {
                            Ok(m) => {
                                self.error_banner = None;
                                self.status_banner = m;
                            }
                            Err(e) => self.error_banner = Some(e),
                        }
                    }
                });
            });

            // 우측: 촬영 모드 & 간격 & 셔터 제어
            cols[1].group(|ui| {
                ui.strong("촬영 모드");
                ui.add_space(6.0);
                ui.horizontal_wrapped(|ui| {
                    let mode_locked = self.busy || locked;
                    for m in ShootMode::ALL {
                        if ui
                            .add_enabled(
                                !mode_locked,
                                egui::SelectableLabel::new(mode == m, m.label_ko()),
                            )
                            .clicked()
                        {
                            self.busy = true;
                            let _ = self.cmd_tx.send(WorkerCmd::SelectMode(m));
                        }
                    }
                });

                // 타임랩스 영상 / 사진 모드일 때 촬영 간격 바로 설정
                if mode == ShootMode::TimelapseVideo {
                    ui.add_space(10.0);
                    let current = self
                        .settings
                        .get("timelapse_video")
                        .cloned()
                        .unwrap_or_default();
                    ui.colored_label(
                        egui::Color32::from_rgb(139, 195, 74),
                        format!("타임랩스 영상 간격: {}", label_for_value(&current)),
                    );
                    let opts = self.tl_video_options.clone();
                    ui.horizontal_wrapped(|ui| {
                        for opt in opts {
                            if ui
                                .add_enabled(
                                    !self.busy && !locked,
                                    egui::SelectableLabel::new(opt == current, label_for_value(&opt)),
                                )
                                .clicked()
                            {
                                self.busy = true;
                                let _ = self
                                    .cmd_tx
                                    .send(WorkerCmd::SetTimelapseVideoInterval(opt));
                            }
                        }
                    });
                } else if mode == ShootMode::TimelapsePhoto {
                    ui.add_space(10.0);
                    let current = self
                        .settings
                        .get("precise_cont_time")
                        .cloned()
                        .unwrap_or_default();
                    ui.colored_label(
                        egui::Color32::from_rgb(139, 195, 74),
                        format!("타임랩스 사진 간격: {}", label_for_value(&current)),
                    );
                    let opts = self.tl_photo_options.clone();
                    ui.horizontal_wrapped(|ui| {
                        for opt in opts {
                            if ui
                                .add_enabled(
                                    !self.busy && !locked,
                                    egui::SelectableLabel::new(opt == current, label_for_value(&opt)),
                                )
                                .clicked()
                            {
                                self.busy = true;
                                let _ = self
                                    .cmd_tx
                                    .send(WorkerCmd::SetTimelapsePhotoInterval(opt));
                            }
                        }
                    });
                }

                ui.add_space(14.0);
                ui.separator();
                ui.add_space(10.0);

                let active_stop = self.is_recording || self.is_tl_photo;
                let saving_now = !active_stop && (self.is_photo_capturing || self.is_saving_media);
                let btn_label = if saving_now {
                    "SD카드 저장 중..."
                } else if self.is_recording {
                    "■ 녹화 중지"
                } else if self.is_tl_photo {
                    "■ 타임랩스 중지"
                } else if mode.is_video_family() {
                    "● 녹화 시작"
                } else {
                    "◎ 사진 촬영"
                };

                let btn_color = if saving_now {
                    egui::Color32::from_rgb(160, 125, 30)
                } else if active_stop || mode.is_video_family() {
                    egui::Color32::from_rgb(211, 47, 47)
                } else {
                    egui::Color32::from_rgb(104, 159, 56)
                };

                let btn = egui::Button::new(
                    egui::RichText::new(btn_label)
                        .size(20.0)
                        .color(egui::Color32::WHITE),
                )
                .fill(btn_color)
                .min_size(egui::vec2(ui.available_width(), 56.0));

                if ui.add_enabled(!self.busy && !saving_now, btn).clicked() {
                    self.busy = true;
                    let _ = self.cmd_tx.send(WorkerCmd::TriggerShutter {
                        mode,
                        currently_recording: self.is_recording,
                        currently_tl_photo: self.is_tl_photo,
                        selftime_secs: self.selftime_secs(),
                    });
                }

                ui.add_space(14.0);
                ui.separator();
                ui.add_space(8.0);
                ui.strong("현재 주요 설정 요약");
                ui.add_space(4.0);
                for key in [
                    "video_resolution",
                    "video_quality",
                    "photo_size",
                    "photo_quality",
                    "timelapse_video",
                    "precise_cont_time",
                    "warp_enable",
                    "camera_clock",
                ] {
                    if let Some(val) = self.settings.get(key) {
                        ui.horizontal(|ui| {
                            ui.label(format!("{}:", label_for_key(key)));
                            ui.strong(label_for_value(val));
                        });
                    }
                }
            });
        });
    }

    fn render_gallery_tab(&mut self, ui: &mut egui::Ui) {
        let locked = self.is_capture_or_saving();

        if self.is_recording || self.is_tl_photo {
            ui.group(|ui| {
                ui.horizontal(|ui| {
                    ui.colored_label(
                        egui::Color32::from_rgb(255, 110, 110),
                        "촬영 중에는 SD카드 파일 손실을 막기 위해 갤러리 조회·다운로드가 일시 잠겨 있습니다.",
                    );
                    if ui.button("촬영 중지 후 안전하게 갤러리 불러오기").clicked() {
                        self.pending_gallery_refresh = true;
                        self.busy = true;
                        let mode = self.current_mode();
                        let _ = self.cmd_tx.send(WorkerCmd::TriggerShutter {
                            mode,
                            currently_recording: self.is_recording,
                            currently_tl_photo: self.is_tl_photo,
                            selftime_secs: self.selftime_secs(),
                        });
                    }
                });
            });
            ui.add_space(4.0);
        } else if self.is_photo_capturing || self.is_saving_media {
            ui.group(|ui| {
                ui.colored_label(
                    egui::Color32::from_rgb(255, 213, 79),
                    "방금 촬영한 파일을 SD카드에 저장하는 중입니다. 완료 즉시 목록을 자동으로 불러옵니다...",
                );
            });
            ui.add_space(4.0);
        }

        let filtered: Vec<MediaItem> = self
            .media_files
            .iter()
            .filter(|m| match self.gallery_filter {
                GalleryFilter::All => true,
                GalleryFilter::Photo => m.kind == MediaKind::Photo,
                GalleryFilter::Video => m.kind == MediaKind::Video,
            })
            .cloned()
            .collect();

        ui.horizontal(|ui| {
            ui.label("기본 저장 폴더:");
            ui.monospace(format!("{}/<촬영유형>/<날짜>/", self.config.download_dir.display()));
            if ui.button("폴더 변경").clicked() {
                if let Some(dir) = rfd::FileDialog::new().pick_folder() {
                    self.config.download_dir = dir;
                    save_app_config(&self.config);
                }
            }
            ui.separator();
            if ui
                .add_enabled(!self.loading_gallery && !locked, egui::Button::new("목록 새로고침"))
                .clicked()
            {
                self.request_gallery_refresh_safely();
            }
            if !filtered.is_empty()
                && self.download_progress.is_empty()
                && ui
                    .add_enabled(!locked && !self.loading_gallery, egui::Button::new("보이는 파일 모두 저장"))
                    .clicked()
            {
                for it in &filtered {
                    self.download_progress.insert(it.remote_path.clone(), 0.01);
                }
                let _ = self.cmd_tx.send(WorkerCmd::DownloadMany {
                    items: filtered.clone(),
                    dest_dir: self.config.download_dir.clone(),
                });
            }
        });

        ui.add_space(6.0);
        ui.horizontal(|ui| {
            ui.selectable_value(
                &mut self.gallery_filter,
                GalleryFilter::All,
                format!("전체 ({})", self.media_files.len()),
            );
            ui.selectable_value(&mut self.gallery_filter, GalleryFilter::Photo, "사진");
            ui.selectable_value(&mut self.gallery_filter, GalleryFilter::Video, "동영상");
        });
        ui.separator();

        if self.loading_gallery {
            ui.label("SD카드 파일 목록을 불러오는 중...");
            return;
        }

        if filtered.is_empty() {
            ui.label("표시할 촬영 파일이 없습니다. 촬영 완료 후 [목록 새로고침]을 눌러 확인해 보세요.");
            return;
        }

        egui::ScrollArea::vertical().show(ui, |ui| {
            for item in filtered {
                ui.group(|ui| {
                    ui.horizontal(|ui| {
                        ui.strong(format!("[{}] {}", item.category.label_ko(), item.name));
                        ui.label(format!(
                            "→ {}/{}/",
                            item.category.folder_name(),
                            item.date_folder()
                        ));
                        if item.size_bytes > 0 {
                            ui.label(format!("· {}", format_bytes(item.size_bytes)));
                        }
                        if !item.date_time.is_empty() {
                            ui.label(format!("· {}", item.date_time));
                        }

                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            let downloading = self.download_progress.contains_key(&item.remote_path);
                            if ui
                                .add_enabled(!downloading && !self.busy && !locked, egui::Button::new("삭제"))
                                .clicked()
                            {
                                self.pending_delete = Some(item.clone());
                            }
                            if ui
                                .add_enabled(!downloading && !locked, egui::Button::new("PC로 저장"))
                                .clicked()
                            {
                                self.download_progress
                                    .insert(item.remote_path.clone(), 0.01);
                                let _ = self.cmd_tx.send(WorkerCmd::DownloadFile {
                                    item: item.clone(),
                                    dest_dir: self.config.download_dir.clone(),
                                });
                            }
                        });
                    });

                    if let Some(&pct) = self.download_progress.get(&item.remote_path) {
                        ui.add(egui::ProgressBar::new(pct).show_percentage());
                    }
                });
            }
        });
    }

    fn render_settings_tab(&mut self, ui: &mut egui::Ui) {
        let locked = self.is_capture_or_saving();

        egui::ScrollArea::vertical().show(ui, |ui| {
            ui.group(|ui| {
                ui.strong("카메라 정보 및 시간 동기화");
                ui.add_space(4.0);
                for key in ["camera_clock", "sw_version", "hw_version", "serial_number"] {
                    if let Some(val) = self.settings.get(key) {
                        ui.horizontal(|ui| {
                            ui.label(format!("{}:", label_for_key(key)));
                            ui.monospace(val);
                        });
                    }
                }
                ui.add_space(6.0);
                ui.horizontal(|ui| {
                    if ui
                        .add_enabled(!self.busy && !locked, egui::Button::new("PC 시간으로 지금 동기화"))
                        .clicked()
                    {
                        self.busy = true;
                        let _ = self.cmd_tx.send(WorkerCmd::SyncClock);
                    }
                    if ui
                        .checkbox(&mut self.config.auto_sync_clock, "연결 시 카메라 시계 자동 맞춤")
                        .changed()
                    {
                        save_app_config(&self.config);
                    }
                });
            });

            ui.add_space(10.0);
            ui.strong("전체 카메라 설정 (변경할 항목을 클릭하세요)");
            ui.add_space(4.0);

            let mut keys: Vec<String> = EDITABLE_KEYS_ORDER
                .iter()
                .filter(|&&k| self.settings.contains_key(k))
                .map(|s| s.to_string())
                .collect();
            for k in self.settings.keys() {
                if !keys.contains(k) && !is_readonly_or_dangerous(k) {
                    keys.push(k.clone());
                }
            }

            for key in keys {
                let current_val = self.settings.get(&key).cloned().unwrap_or_default();
                ui.group(|ui| {
                    ui.horizontal(|ui| {
                        ui.label(label_for_key(&key));
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            if ui
                                .add_enabled(!self.busy && !locked, egui::Button::new("변경"))
                                .clicked()
                            {
                                self.busy = true;
                                let _ = self.cmd_tx.send(WorkerCmd::FetchOptions(key.clone()));
                            }
                            ui.strong(label_for_value(&current_val));
                        });
                    });
                });
            }

            ui.add_space(14.0);
            ui.separator();
            ui.add_space(6.0);
            if ui
                .add_enabled(
                    !self.busy && !locked,
                    egui::Button::new(
                        egui::RichText::new("SD카드 포맷 (모든 파일 영구 삭제)")
                            .color(egui::Color32::from_rgb(255, 110, 110)),
                    ),
                )
                .clicked()
            {
                self.confirm_format_sd = true;
            }
        });
    }

    fn render_modals(&mut self, ctx: &egui::Context) {
        if let Some(opts) = self.active_options.clone() {
            let mut open = true;
            let current = self.settings.get(&opts.key).cloned().unwrap_or_default();
            egui::Window::new(format!("설정 변경: {}", label_for_key(&opts.key)))
                .collapsible(false)
                .resizable(false)
                .open(&mut open)
                .show(ctx, |ui| {
                    if opts.options.is_empty() || opts.permission != "settable" {
                        ui.label("이 항목은 읽기 전용이거나 변경 가능한 옵션이 없습니다.");
                    } else {
                        egui::ScrollArea::vertical().max_height(320.0).show(ui, |ui| {
                            for opt in &opts.options {
                                let selected = *opt == current;
                                if ui
                                    .selectable_label(selected, label_for_value(opt))
                                    .clicked()
                                {
                                    self.busy = true;
                                    self.active_options = None;
                                    if opts.key == "timelapse_video" {
                                        let _ = self
                                            .cmd_tx
                                            .send(WorkerCmd::SetTimelapseVideoInterval(opt.clone()));
                                    } else if opts.key == "precise_cont_time" {
                                        let _ = self
                                            .cmd_tx
                                            .send(WorkerCmd::SetTimelapsePhotoInterval(opt.clone()));
                                    } else {
                                        let _ = self.cmd_tx.send(WorkerCmd::ApplySetting {
                                            key: opts.key.clone(),
                                            value: opt.clone(),
                                        });
                                    }
                                }
                            }
                        });
                    }
                });
            if !open {
                self.active_options = None;
            }
        }

        if let Some(target) = self.pending_delete.clone() {
            egui::Window::new("파일 삭제 확인")
                .collapsible(false)
                .resizable(false)
                .show(ctx, |ui| {
                    ui.label(format!(
                        "{} 파일을 카메라 SD카드에서 영구 삭제할까요?",
                        target.name
                    ));
                    ui.add_space(8.0);
                    ui.horizontal(|ui| {
                        if ui.button("삭제").clicked() {
                            self.busy = true;
                            self.pending_delete = None;
                            let _ = self.cmd_tx.send(WorkerCmd::DeleteFile(target));
                        }
                        if ui.button("취소").clicked() {
                            self.pending_delete = None;
                        }
                    });
                });
        }

        if self.confirm_format_sd {
            egui::Window::new("SD카드 포맷 확인")
                .collapsible(false)
                .resizable(false)
                .show(ctx, |ui| {
                    ui.colored_label(
                        egui::Color32::from_rgb(255, 110, 110),
                        "SD카드에 저장된 모든 사진과 동영상이 영구 삭제됩니다. 계속할까요?",
                    );
                    ui.add_space(8.0);
                    ui.horizontal(|ui| {
                        if ui.button("포맷 실행").clicked() {
                            self.busy = true;
                            self.confirm_format_sd = false;
                            let _ = self.cmd_tx.send(WorkerCmd::FormatSd);
                        }
                        if ui.button("취소").clicked() {
                            self.confirm_format_sd = false;
                        }
                    });
                });
        }
    }
}

impl eframe::App for YiCamApp {
    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        self.process_events(ctx);

        egui::TopBottomPanel::top("top_panel").show(ctx, |ui| {
            self.render_top_bar(ui);
            if self.connected {
                ui.add_space(4.0);
                ui.horizontal(|ui| {
                    ui.selectable_value(&mut self.tab, Tab::Control, "촬영 & 라이브뷰");
                    if ui
                        .selectable_label(self.tab == Tab::Gallery, "갤러리 (SD카드)")
                        .clicked()
                    {
                        self.tab = Tab::Gallery;
                        if self.gallery_dirty || self.media_files.is_empty() {
                            self.request_gallery_refresh_safely();
                        }
                    }
                    ui.selectable_value(&mut self.tab, Tab::Settings, "카메라 설정");
                });
            }
        });

        egui::CentralPanel::default().show(ctx, |ui| {
            if !self.connected {
                egui::ScrollArea::vertical().show(ui, |ui| {
                    ui.add_space(12.0);
                    ui.heading("샤오미 Yi 1세대 액션캠 연결 (YDXJ01XY)");
                    ui.add_space(8.0);

                    // 현재 Wi-Fi 상태 카드
                    ui.group(|ui| {
                        ui.horizontal(|ui| {
                            ui.strong("현재 PC Wi-Fi:");
                            match &self.current_ssid {
                                Some(ssid) => {
                                    let is_yi = ssid.to_ascii_uppercase().starts_with("YDXJ");
                                    ui.colored_label(
                                        if is_yi {
                                            egui::Color32::from_rgb(139, 195, 74)
                                        } else {
                                            egui::Color32::from_rgb(255, 202, 40)
                                        },
                                        if is_yi {
                                            format!("{ssid} (Yi 카메라 Wi-Fi 연결됨)")
                                        } else {
                                            format!("{ssid} (일반 Wi-Fi)")
                                        },
                                    );
                                }
                                None => {
                                    ui.label("연결된 Wi-Fi 없음 또는 조회 불가");
                                }
                            }
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                if ui
                                    .add_enabled(
                                        !self.scanning_wifi && !self.busy,
                                        egui::Button::new(if self.scanning_wifi {
                                            "Wi-Fi 스캔 중..."
                                        } else {
                                            "주변 Wi-Fi 다시 찾기"
                                        }),
                                    )
                                    .clicked()
                                {
                                    self.scanning_wifi = true;
                                    self.error_banner = None;
                                    let _ = self.cmd_tx.send(WorkerCmd::ScanWifi);
                                }
                                if let Some(prev) = self.previous_wifi_ssid.clone() {
                                    if self.current_ssid.as_deref() != Some(prev.as_str())
                                        && ui
                                            .add_enabled(
                                                !self.busy,
                                                egui::Button::new(format!("이전 Wi-Fi({prev})로 복귀")),
                                            )
                                            .clicked()
                                    {
                                        self.busy = true;
                                        let _ = self.cmd_tx.send(WorkerCmd::RestorePreviousWifi(prev));
                                    }
                                }
                            });
                        });

                        ui.add_space(8.0);
                        ui.horizontal(|ui| {
                            ui.label("카메라 Wi-Fi 비밀번호:");
                            if ui
                                .add(
                                    egui::TextEdit::singleline(&mut self.config.wifi_password)
                                        .desired_width(140.0),
                                )
                                .changed()
                            {
                                save_app_config(&self.config);
                            }
                            ui.separator();
                            if ui
                                .checkbox(&mut self.config.auto_sync_clock, "연결 시 카메라 시계 자동 동기화")
                                .changed()
                            {
                                save_app_config(&self.config);
                            }
                        });

                        ui.add_space(10.0);
                        ui.horizontal(|ui| {
                            let auto_btn = egui::Button::new(
                                egui::RichText::new("YDXJ_ Wi-Fi 자동 검색 및 카메라 연결")
                                    .size(15.0)
                                    .color(egui::Color32::BLACK),
                            )
                            .fill(egui::Color32::from_rgb(139, 195, 74))
                            .min_size(egui::vec2(280.0, 38.0));

                            if ui.add_enabled(!self.busy, auto_btn).clicked() {
                                self.busy = true;
                                self.error_banner = None;
                                self.status_banner = "YDXJ_ 카메라 Wi-Fi 검색 및 연결 중...".to_string();
                                let _ = self.cmd_tx.send(WorkerCmd::AutoConnectYiWifi {
                                    password: self.config.wifi_password.clone(),
                                    host: self.config.host.trim().to_string(),
                                    auto_sync_clock: self.config.auto_sync_clock,
                                });
                            }

                            if ui
                                .add_enabled(
                                    !self.busy,
                                    egui::Button::new("이미 Wi-Fi 연결됨 → 카메라 바로 접속")
                                        .min_size(egui::vec2(240.0, 38.0)),
                                )
                                .clicked()
                            {
                                self.busy = true;
                                self.error_banner = None;
                                self.status_banner = format!("카메라({})에 바로 접속 중...", self.config.host);
                                let _ = self.cmd_tx.send(WorkerCmd::Connect {
                                    host: self.config.host.trim().to_string(),
                                    auto_sync_clock: self.config.auto_sync_clock,
                                });
                            }
                        });
                    });

                    ui.add_space(10.0);

                    // 검색된 Wi-Fi 목록 (YDXJ_ 카메라 최상단)
                    ui.group(|ui| {
                        ui.strong("검색된 주변 Wi-Fi 목록 (클릭해 바로 연결)");
                        ui.add_space(4.0);
                        if self.scanning_wifi {
                            ui.label("주변 Wi-Fi 신호를 검색하는 중...");
                        } else if self.wifi_networks.is_empty() {
                            ui.label("검색된 Wi-Fi가 없습니다. [주변 Wi-Fi 다시 찾기]를 눌러 보세요.");
                        } else {
                            let networks = self.wifi_networks.clone();
                            for net in networks.into_iter().take(12) {
                                ui.horizontal(|ui| {
                                    if net.is_yi_camera() {
                                        ui.colored_label(
                                            egui::Color32::from_rgb(139, 195, 74),
                                            format!("[Yi 카메라] {}", net.ssid),
                                        );
                                    } else {
                                        ui.label(&net.ssid);
                                    }
                                    ui.label(format!("신호 {}%", net.signal));
                                    if !net.security.is_empty() {
                                        ui.label(format!("({})", net.security));
                                    }
                                    if net.active {
                                        ui.colored_label(
                                            egui::Color32::from_rgb(129, 212, 250),
                                            "현재 연결됨",
                                        );
                                    }
                                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                        let label = if net.active && net.is_yi_camera() {
                                            "카메라 바로 접속"
                                        } else {
                                            "Wi-Fi 연결 + 카메라 접속"
                                        };
                                        if ui
                                            .add_enabled(!self.busy, egui::Button::new(label))
                                            .clicked()
                                        {
                                            self.busy = true;
                                            self.error_banner = None;
                                            if net.active {
                                                let _ = self.cmd_tx.send(WorkerCmd::Connect {
                                                    host: self.config.host.trim().to_string(),
                                                    auto_sync_clock: self.config.auto_sync_clock,
                                                });
                                            } else {
                                                self.status_banner =
                                                    format!("{} Wi-Fi 연결 후 카메라 접속 중...", net.ssid);
                                                let _ = self.cmd_tx.send(WorkerCmd::ConnectWifiAndCamera {
                                                    ssid: net.ssid.clone(),
                                                    password: self.config.wifi_password.clone(),
                                                    host: self.config.host.trim().to_string(),
                                                    auto_sync_clock: self.config.auto_sync_clock,
                                                });
                                            }
                                        }
                                    });
                                });
                                ui.separator();
                            }
                        }
                    });

                    ui.add_space(8.0);
                    ui.colored_label(
                        egui::Color32::from_rgb(176, 190, 197),
                        "팁: 스마트폰 앱이 백그라운드로 카메라에 연결되어 있으면 PC 연결이 거부될 수 있습니다. PC로 연결하기 전에 스마트폰 앱에서 [연결 해제]를 눌러 주세요.",
                    );
                });
            } else {
                match self.tab {
                    Tab::Control => self.render_control_tab(ui),
                    Tab::Gallery => self.render_gallery_tab(ui),
                    Tab::Settings => self.render_settings_tab(ui),
                }
            }
        });

        self.render_modals(ctx);

        if self.connected || self.busy || self.scanning_wifi || !self.download_progress.is_empty() {
            ctx.request_repaint_after(Duration::from_millis(50));
        }
    }
}

impl Drop for YiCamApp {
    fn drop(&mut self) {
        self.stop_live_receiver();
        let _ = self.cmd_tx.send(WorkerCmd::Disconnect);
    }
}

fn establish_camera_session(
    host: &str,
    auto_sync_clock: bool,
    retries: usize,
    evt_tx: &Sender<WorkerEvent>,
) -> Option<(YiClient, bool)> {
    match YiClient::connect_with_retry(host, DEFAULT_PORT, retries) {
        Ok(mut c) => {
            let clock_note = if auto_sync_clock {
                match c.sync_clock_now() {
                    Ok(t) => format!(" (시간 동기화: {t})"),
                    Err(_) => String::new(),
                }
            } else {
                String::new()
            };
            let settings = c.get_all_settings().unwrap_or_default();
            let tl_video_options = c.fetch_timelapse_video_options();
            let tl_photo_options = c.fetch_timelapse_photo_options();
            let battery = c.get_battery().ok();
            let sd_space = c.get_sd_space().ok();
            let is_recording = settings.get("app_status").map(String::as_str) == Some("record");
            let is_tl_photo =
                settings.get("precise_cont_capturing").map(String::as_str) == Some("on");
            let record_secs = if is_recording {
                c.get_record_time_seconds().unwrap_or(0)
            } else {
                0
            };
            let vf_started = c.start_live_view().is_ok();
            let host_str = c.host().to_string();
            let _ = evt_tx.send(WorkerEvent::Connected {
                host: host_str,
                settings,
                tl_video_options,
                tl_photo_options,
                battery,
                sd_space,
                is_recording,
                is_tl_photo,
                record_secs,
                vf_started,
                message: format!("카메라 연결 완료{clock_note}"),
            });
            Some((c, is_tl_photo))
        }
        Err(e) => {
            let cur_hint = match current_wifi_ssid() {
                Some(ssid) if !ssid.to_ascii_uppercase().starts_with("YDXJ") => {
                    format!(" (현재 연결된 Wi-Fi: '{ssid}' → 먼저 YDXJ_ Wi-Fi에 연결하세요)")
                }
                None => " (현재 연결된 Wi-Fi가 없습니다)".to_string(),
                _ => String::new(),
            };
            let _ = evt_tx.send(WorkerEvent::Error(format!("{e:#}{cur_hint}")));
            None
        }
    }
}

fn spawn_worker(cmd_rx: Receiver<WorkerCmd>, evt_tx: Sender<WorkerEvent>) {
    thread::spawn(move || {
        let mut client: Option<YiClient> = None;
        let mut last_heartbeat = Instant::now();
        let mut photo_deadline: Option<Instant> = None;
        let mut video_save_deadline: Option<Instant> = None;
        let mut tl_photo_running = false;
        let mut last_record_category = CaptureCategory::Video;
        let mut last_photo_category = CaptureCategory::Photo;
        let mut captured_categories: HashMap<String, CaptureCategory> = HashMap::new();

        loop {
            match cmd_rx.recv_timeout(Duration::from_millis(250)) {
                Ok(cmd) => match cmd {
                    WorkerCmd::ScanWifi => {
                        let cur = current_wifi_ssid();
                        match scan_wifi_networks() {
                            Ok(networks) => {
                                let _ = evt_tx.send(WorkerEvent::WifiScanned {
                                    current_ssid: cur,
                                    networks,
                                });
                            }
                            Err(e) => {
                                let _ = evt_tx.send(WorkerEvent::WifiScanned {
                                    current_ssid: cur,
                                    networks: Vec::new(),
                                });
                                let _ = evt_tx.send(WorkerEvent::Error(format!("{e:#}")));
                            }
                        }
                    }
                    WorkerCmd::AutoConnectYiWifi {
                        password,
                        host,
                        auto_sync_clock,
                    } => {
                        if let Some(old) = client.take() {
                            old.disconnect();
                        }
                        let cur = current_wifi_ssid();
                        if let Some(ref ssid) = cur {
                            if ssid.to_ascii_uppercase().starts_with("YDXJ") {
                                // 이미 YDXJ_에 연결되어 있으면 바로 카메라 접속
                                if let Some((c, tl_on)) =
                                    establish_camera_session(&host, auto_sync_clock, 4, &evt_tx)
                                {
                                    tl_photo_running = tl_on;
                                    last_heartbeat = Instant::now();
                                    client = Some(c);
                                }
                                continue;
                            } else {
                                let _ = evt_tx.send(WorkerEvent::PreviousWifiSaved(ssid.clone()));
                            }
                        }

                        match scan_wifi_networks() {
                            Ok(networks) => {
                                let yi_ssid = networks
                                    .iter()
                                    .find(|n| n.is_yi_camera())
                                    .map(|n| n.ssid.clone());
                                let _ = evt_tx.send(WorkerEvent::WifiScanned {
                                    current_ssid: cur,
                                    networks,
                                });
                                let Some(target_ssid) = yi_ssid else {
                                    let _ = evt_tx.send(WorkerEvent::Error(
                                        "YDXJ_ 카메라 Wi-Fi를 찾지 못했습니다. 카메라 측면 Wi-Fi 버튼을 눌러 파란 LED가 깜빡이는지 확인하세요.".to_string(),
                                    ));
                                    continue;
                                };

                                let _ = evt_tx.send(WorkerEvent::WifiStatus {
                                    current_ssid: current_wifi_ssid(),
                                    message: format!("{target_ssid} Wi-Fi에 연결하는 중..."),
                                });
                                match connect_wifi_network(&target_ssid, &password) {
                                    Ok(()) => {
                                        let _ = evt_tx.send(WorkerEvent::WifiStatus {
                                            current_ssid: Some(target_ssid.clone()),
                                            message: format!(
                                                "{target_ssid} 연결됨. 카메라 IP 할당 대기 및 세션 연결 중..."
                                            ),
                                        });
                                        thread::sleep(Duration::from_millis(1200));
                                        if let Some((c, tl_on)) = establish_camera_session(
                                            &host,
                                            auto_sync_clock,
                                            8,
                                            &evt_tx,
                                        ) {
                                            tl_photo_running = tl_on;
                                            last_heartbeat = Instant::now();
                                            client = Some(c);
                                        }
                                    }
                                    Err(e) => {
                                        let _ = evt_tx.send(WorkerEvent::Error(format!("{e:#}")));
                                    }
                                }
                            }
                            Err(e) => {
                                let _ = evt_tx.send(WorkerEvent::Error(format!("{e:#}")));
                            }
                        }
                    }
                    WorkerCmd::ConnectWifiAndCamera {
                        ssid,
                        password,
                        host,
                        auto_sync_clock,
                    } => {
                        if let Some(old) = client.take() {
                            old.disconnect();
                        }
                        if let Some(prev) = current_wifi_ssid() {
                            if !prev.to_ascii_uppercase().starts_with("YDXJ") {
                                let _ = evt_tx.send(WorkerEvent::PreviousWifiSaved(prev));
                            }
                        }
                        match connect_wifi_network(&ssid, &password) {
                            Ok(()) => {
                                let _ = evt_tx.send(WorkerEvent::WifiStatus {
                                    current_ssid: Some(ssid.clone()),
                                    message: format!("{ssid} 연결됨. 카메라 세션 연결 중..."),
                                });
                                thread::sleep(Duration::from_millis(1200));
                                if let Some((c, tl_on)) =
                                    establish_camera_session(&host, auto_sync_clock, 8, &evt_tx)
                                {
                                    tl_photo_running = tl_on;
                                    last_heartbeat = Instant::now();
                                    client = Some(c);
                                }
                            }
                            Err(e) => {
                                let _ = evt_tx.send(WorkerEvent::Error(format!("{e:#}")));
                            }
                        }
                    }
                    WorkerCmd::RestorePreviousWifi(prev_ssid) => {
                        if let Some(old) = client.take() {
                            old.disconnect();
                        }
                        match reconnect_saved_wifi(&prev_ssid) {
                            Ok(()) => {
                                let _ = evt_tx.send(WorkerEvent::WifiStatus {
                                    current_ssid: Some(prev_ssid.clone()),
                                    message: format!("이전 Wi-Fi({prev_ssid})로 복귀했습니다."),
                                });
                                let _ = evt_tx.send(WorkerEvent::Info(format!(
                                    "이전 Wi-Fi({prev_ssid})로 복귀했습니다."
                                )));
                            }
                            Err(e) => {
                                let _ = evt_tx.send(WorkerEvent::Error(format!("{e:#}")));
                            }
                        }
                    }
                    WorkerCmd::Connect {
                        host,
                        auto_sync_clock,
                    } => {
                        if let Some(old) = client.take() {
                            old.disconnect();
                        }
                        photo_deadline = None;
                        video_save_deadline = None;
                        tl_photo_running = false;
                        if let Some((c, tl_on)) =
                            establish_camera_session(&host, auto_sync_clock, 3, &evt_tx)
                        {
                            tl_photo_running = tl_on;
                            last_heartbeat = Instant::now();
                            client = Some(c);
                        }
                    }
                    WorkerCmd::Disconnect => {
                        if let Some(c) = client.take() {
                            c.disconnect();
                        }
                        photo_deadline = None;
                        video_save_deadline = None;
                        tl_photo_running = false;
                        let _ = evt_tx.send(WorkerEvent::Disconnected(
                            "카메라 연결이 해제되었습니다.".to_string(),
                        ));
                    }
                    WorkerCmd::RestartLiveView => {
                        if let Some(ref mut c) = client {
                            match c.start_live_view() {
                                Ok(()) => {
                                    let _ = evt_tx.send(WorkerEvent::RestartLiveReceiver(c.rtsp_url()));
                                }
                                Err(e) => {
                                    let _ = evt_tx.send(WorkerEvent::Error(format!("라이브뷰 시작 실패: {e}")));
                                }
                            }
                        }
                    }
                    WorkerCmd::SelectMode(mode) => {
                        if let Some(ref mut c) = client {
                            let res = (|| -> anyhow::Result<(BTreeMap<String, String>, Option<Vec<String>>, Option<Vec<String>>)> {
                                c.set_setting("system_mode", mode.system_mode())?;
                                let mut tl_v = None;
                                let mut tl_p = None;
                                match mode {
                                    ShootMode::Video => {
                                        c.configure_rec_mode_if_supported(false);
                                        let _ = c.set_setting("timelapse_video", "off");
                                    }
                                    ShootMode::TimelapseVideo => {
                                        let _ = c.set_setting("loop_record", "off");
                                        let _ = c.set_setting("loop_rec", "off");
                                        c.configure_rec_mode_if_supported(true);
                                        let opts = c.fetch_timelapse_video_options();
                                        let target = opts
                                            .iter()
                                            .find(|o| *o == "1" || o.starts_with("1 ") || o.starts_with("1."))
                                            .or_else(|| opts.first())
                                            .cloned()
                                            .unwrap_or_else(|| "1".to_string());
                                        c.set_setting("timelapse_video", &target)?;
                                        tl_v = Some(opts);
                                    }
                                    ShootMode::TimelapsePhoto => {
                                        if let Some(cap) = mode.capture_mode() {
                                            c.set_setting("capture_mode", cap)?;
                                        }
                                        tl_p = Some(c.fetch_timelapse_photo_options());
                                    }
                                    _ => {
                                        if let Some(cap) = mode.capture_mode() {
                                            c.set_setting("capture_mode", cap)?;
                                        }
                                    }
                                }
                                let _ = c.start_live_view();
                                Ok((c.get_all_settings()?, tl_v, tl_p))
                            })();
                            match res {
                                Ok((settings, tl_v, tl_p)) => {
                                    let _ = evt_tx.send(WorkerEvent::SettingsUpdated {
                                        settings,
                                        tl_video_options: tl_v,
                                        tl_photo_options: tl_p,
                                        restart_vf: true,
                                        message: format!("{} 모드로 전환했습니다.", mode.label_ko()),
                                    });
                                }
                                Err(e) => {
                                    let _ = evt_tx.send(WorkerEvent::Error(format!("모드 전환 실패: {e}")));
                                }
                            }
                        }
                    }
                    WorkerCmd::SetTimelapseVideoInterval(interval) => {
                        if let Some(ref mut c) = client {
                            let res = (|| -> anyhow::Result<(BTreeMap<String, String>, String)> {
                                let _ = c.set_setting("system_mode", "record");
                                let _ = c.set_setting("loop_record", "off");
                                let _ = c.set_setting("loop_rec", "off");
                                c.configure_rec_mode_if_supported(!interval.eq_ignore_ascii_case("off"));
                                let opts = c.fetch_timelapse_video_options();
                                let resolved = if opts.iter().any(|o| o == &interval) {
                                    interval.clone()
                                } else {
                                    opts.iter()
                                        .find(|o| o.trim().starts_with(interval.trim()))
                                        .cloned()
                                        .unwrap_or(interval.clone())
                                };
                                c.set_setting("timelapse_video", &resolved)?;
                                Ok((c.get_all_settings()?, resolved))
                            })();
                            match res {
                                Ok((settings, resolved)) => {
                                    let _ = evt_tx.send(WorkerEvent::SettingsUpdated {
                                        settings,
                                        tl_video_options: None,
                                        tl_photo_options: None,
                                        restart_vf: false,
                                        message: format!(
                                            "타임랩스 영상 간격을 {}로 설정했습니다.",
                                            label_for_value(&resolved)
                                        ),
                                    });
                                }
                                Err(e) => {
                                    let _ = evt_tx.send(WorkerEvent::Error(format!(
                                        "타임랩스 영상 간격 설정 실패: {e}"
                                    )));
                                }
                            }
                        }
                    }
                    WorkerCmd::SetTimelapsePhotoInterval(interval) => {
                        if let Some(ref mut c) = client {
                            let res = (|| -> anyhow::Result<BTreeMap<String, String>> {
                                let _ = c.set_setting("system_mode", "capture");
                                let _ = c.set_setting("capture_mode", "precise quality cont.");
                                c.set_setting("precise_cont_time", &interval)?;
                                c.get_all_settings()
                            })();
                            match res {
                                Ok(settings) => {
                                    let _ = evt_tx.send(WorkerEvent::SettingsUpdated {
                                        settings,
                                        tl_video_options: None,
                                        tl_photo_options: None,
                                        restart_vf: false,
                                        message: format!(
                                            "타임랩스 사진 간격을 {}로 설정했습니다.",
                                            label_for_value(&interval)
                                        ),
                                    });
                                }
                                Err(e) => {
                                    let _ = evt_tx.send(WorkerEvent::Error(format!(
                                        "타임랩스 사진 간격 설정 실패: {e}"
                                    )));
                                }
                            }
                        }
                    }
                    WorkerCmd::TriggerShutter {
                        mode,
                        currently_recording,
                        currently_tl_photo,
                        selftime_secs,
                    } => {
                        if let Some(ref mut c) = client {
                            // 1순위: 현재 녹화 중이면 무조건 중지(514) 실행!
                            if currently_recording {
                                let _ = evt_tx.send(WorkerEvent::RecordingState {
                                    recording: true,
                                    saving: true,
                                    secs: 0,
                                    gallery_dirty: false,
                                    message: "녹화 중지 및 SD카드 저장 중...".to_string(),
                                });
                                if c.stop_recording().is_ok() {
                                    let _ = evt_tx.send(WorkerEvent::RecordingState {
                                        recording: false,
                                        saving: true,
                                        secs: 0,
                                        gallery_dirty: true,
                                        message: "녹화를 중지하고 SD카드에 저장하는 중...".to_string(),
                                    });
                                    video_save_deadline = Some(Instant::now() + Duration::from_millis(2000));
                                } else {
                                    let still_rec = c
                                        .get_all_settings()
                                        .ok()
                                        .and_then(|s| s.get("app_status").cloned())
                                        .as_deref()
                                        == Some("record");
                                    if !still_rec || c.stop_recording().is_ok() {
                                        let _ = evt_tx.send(WorkerEvent::RecordingState {
                                            recording: false,
                                            saving: false,
                                            secs: 0,
                                            gallery_dirty: true,
                                            message: "녹화가 중지되었습니다.".to_string(),
                                        });
                                        if c.start_live_view().is_ok() {
                                            let _ = evt_tx.send(WorkerEvent::RestartLiveReceiver(c.rtsp_url()));
                                        }
                                    } else {
                                        let _ = evt_tx.send(WorkerEvent::Error(
                                            "녹화 중지에 실패했습니다. 다시 시도해 주세요.".to_string(),
                                        ));
                                    }
                                }
                                continue;
                            }

                            // 2순위: 현재 타임랩스 사진 진행 중이면 무조건 중지(770 -> 폴백 514)!
                            if currently_tl_photo {
                                if c.stop_timelapse_photo().is_err() {
                                    let _ = c.stop_recording();
                                }
                                let still_on = c
                                    .get_all_settings()
                                    .ok()
                                    .and_then(|s| s.get("precise_cont_capturing").cloned())
                                    .as_deref()
                                    == Some("on");
                                tl_photo_running = still_on;
                                let _ = evt_tx.send(WorkerEvent::TimelapsePhotoState {
                                    running: still_on,
                                    gallery_dirty: true,
                                    message: if !still_on {
                                        "타임랩스 사진 촬영을 중지했습니다.".to_string()
                                    } else {
                                        "타임랩스 중지를 다시 시도해 주세요.".to_string()
                                    },
                                });
                                continue;
                            }

                            // 3순위: 새 촬영 시작
                            if mode.is_video_family() {
                                last_record_category = if mode == ShootMode::TimelapseVideo {
                                    CaptureCategory::TimelapseVideo
                                } else {
                                    CaptureCategory::Video
                                };
                                match c.start_recording() {
                                    Ok(()) => {
                                        let _ = evt_tx.send(WorkerEvent::RecordingState {
                                            recording: true,
                                            saving: false,
                                            secs: 0,
                                            gallery_dirty: false,
                                            message: if mode == ShootMode::TimelapseVideo {
                                                "타임랩스 영상 녹화를 시작했습니다.".to_string()
                                            } else {
                                                "녹화를 시작했습니다.".to_string()
                                            },
                                        });
                                    }
                                    Err(e) => {
                                        let _ = evt_tx.send(WorkerEvent::Error(format!("녹화 시작 실패: {e}")));
                                    }
                                }
                            } else if mode == ShootMode::TimelapsePhoto {
                                last_photo_category = CaptureCategory::TimelapsePhoto;
                                match c.take_photo() {
                                    Ok(()) => {
                                        tl_photo_running = true;
                                        let _ = evt_tx.send(WorkerEvent::TimelapsePhotoState {
                                            running: true,
                                            gallery_dirty: false,
                                            message: "타임랩스 사진 촬영을 시작했습니다.".to_string(),
                                        });
                                    }
                                    Err(e) => {
                                        let _ = evt_tx.send(WorkerEvent::Error(format!("촬영 시작 실패: {e}")));
                                    }
                                }
                            } else {
                                last_photo_category = if mode == ShootMode::Burst {
                                    CaptureCategory::Burst
                                } else {
                                    CaptureCategory::Photo
                                };
                                let _ = evt_tx.send(WorkerEvent::PhotoCaptureState {
                                    capturing: true,
                                    gallery_dirty: false,
                                    message: "사진 촬영 및 SD카드 저장 중...".to_string(),
                                });
                                match c.take_photo() {
                                    Ok(()) => {
                                        let extra = if mode == ShootMode::Timer { selftime_secs } else { 0 };
                                        photo_deadline = Some(Instant::now() + Duration::from_secs(8 + extra));
                                    }
                                    Err(e) => {
                                        photo_deadline = None;
                                        let _ = evt_tx.send(WorkerEvent::Error(format!("사진 촬영 실패: {e}")));
                                    }
                                }
                            }
                        }
                    }
                    WorkerCmd::SyncClock => {
                        if let Some(ref mut c) = client {
                            match c.sync_clock_now().and_then(|_| c.get_all_settings()) {
                                Ok(settings) => {
                                    let _ = evt_tx.send(WorkerEvent::SettingsUpdated {
                                        settings,
                                        tl_video_options: None,
                                        tl_photo_options: None,
                                        restart_vf: false,
                                        message: "카메라 시계를 현재 PC 시간으로 동기화했습니다.".to_string(),
                                    });
                                }
                                Err(e) => {
                                    let _ = evt_tx.send(WorkerEvent::Error(format!("시간 동기화 실패: {e}")));
                                }
                            }
                        }
                    }
                    WorkerCmd::FetchOptions(key) => {
                        if let Some(ref mut c) = client {
                            match c.get_setting_options(&key) {
                                Ok(opts) => {
                                    let _ = evt_tx.send(WorkerEvent::OptionsLoaded(opts));
                                }
                                Err(e) => {
                                    let _ = evt_tx.send(WorkerEvent::Error(format!("옵션 조회 실패: {e}")));
                                }
                            }
                        }
                    }
                    WorkerCmd::ApplySetting { key, value } => {
                        if let Some(ref mut c) = client {
                            match c.set_setting(&key, &value).and_then(|_| c.get_all_settings()) {
                                Ok(settings) => {
                                    let restart_vf = matches!(
                                        key.as_str(),
                                        "video_resolution"
                                            | "video_standard"
                                            | "preview_status"
                                            | "dual_stream_status"
                                    );
                                    if restart_vf {
                                        let _ = c.start_live_view();
                                    }
                                    let _ = evt_tx.send(WorkerEvent::SettingsUpdated {
                                        settings,
                                        tl_video_options: None,
                                        tl_photo_options: None,
                                        restart_vf,
                                        message: format!(
                                            "{} 설정을 {}로 변경했습니다.",
                                            label_for_key(&key),
                                            label_for_value(&value)
                                        ),
                                    });
                                }
                                Err(e) => {
                                    let _ = evt_tx.send(WorkerEvent::Error(format!("설정 변경 실패: {e}")));
                                }
                            }
                        }
                    }
                    WorkerCmd::RefreshGallery => {
                        if let Some(ref mut c) = client {
                            thread::sleep(Duration::from_millis(350));
                            let host = c.host().to_string();
                            let tcp_items = c.list_media_files().ok();
                            let mut final_items = match tcp_items {
                                Some(list) if !list.is_empty() => list,
                                _ => list_media_via_http(&host, 80).unwrap_or_default(),
                            };
                            for item in &mut final_items {
                                if let Some(&cat) = captured_categories.get(&item.name) {
                                    item.category = cat;
                                }
                            }
                            let _ = evt_tx.send(WorkerEvent::GalleryLoaded(final_items));
                        }
                    }
                    WorkerCmd::DownloadFile { item, dest_dir } => {
                        if let Some(ref c) = client {
                            let host = c.host().to_string();
                            let tx_clone = evt_tx.clone();
                            thread::spawn(move || {
                                let dest_path = item.organized_dest_path(&dest_dir);
                                if let Some(parent) = dest_path.parent() {
                                    if let Err(e) = std::fs::create_dir_all(parent) {
                                        let _ = tx_clone.send(WorkerEvent::DownloadFailed {
                                            remote_path: item.remote_path,
                                            error: format!("저장 폴더 생성 실패: {e}"),
                                        });
                                        return;
                                    }
                                }
                                let rpath = item.remote_path.clone();
                                match download_file_http(
                                    &host,
                                    80,
                                    &item.http_path,
                                    item.size_bytes,
                                    &dest_path,
                                    |p| {
                                        let _ = tx_clone.send(WorkerEvent::DownloadProgress {
                                            remote_path: rpath.clone(),
                                            progress: p,
                                        });
                                    },
                                ) {
                                    Ok(_) => {
                                        let _ = tx_clone.send(WorkerEvent::DownloadFinished {
                                            remote_path: item.remote_path,
                                            saved_to: dest_path.display().to_string(),
                                        });
                                    }
                                    Err(e) => {
                                        let _ = tx_clone.send(WorkerEvent::DownloadFailed {
                                            remote_path: item.remote_path,
                                            error: format!("다운로드 실패 ({}): {e}", item.name),
                                        });
                                    }
                                }
                            });
                        }
                    }
                    WorkerCmd::DownloadMany { items, dest_dir } => {
                        if let Some(ref c) = client {
                            let host = c.host().to_string();
                            let tx_clone = evt_tx.clone();
                            thread::spawn(move || {
                                let total = items.len();
                                let mut ok_count = 0usize;
                                for item in items {
                                    let dest_path = item.organized_dest_path(&dest_dir);
                                    if let Some(parent) = dest_path.parent() {
                                        if let Err(e) = std::fs::create_dir_all(parent) {
                                            let _ = tx_clone.send(WorkerEvent::DownloadFailed {
                                                remote_path: item.remote_path,
                                                error: format!("저장 폴더 생성 실패: {e}"),
                                            });
                                            continue;
                                        }
                                    }
                                    let rpath = item.remote_path.clone();
                                    match download_file_http(
                                        &host,
                                        80,
                                        &item.http_path,
                                        item.size_bytes,
                                        &dest_path,
                                        |p| {
                                            let _ = tx_clone.send(WorkerEvent::DownloadProgress {
                                                remote_path: rpath.clone(),
                                                progress: p,
                                            });
                                        },
                                    ) {
                                        Ok(_) => {
                                            ok_count += 1;
                                            let _ = tx_clone.send(WorkerEvent::DownloadFinished {
                                                remote_path: item.remote_path,
                                                saved_to: dest_path.display().to_string(),
                                            });
                                        }
                                        Err(e) => {
                                            let _ = tx_clone.send(WorkerEvent::DownloadFailed {
                                                remote_path: item.remote_path,
                                                error: format!("다운로드 실패 ({}): {e}", item.name),
                                            });
                                        }
                                    }
                                }
                                let _ = tx_clone.send(WorkerEvent::Info(format!(
                                    "유형·날짜별 폴더로 {ok_count}/{total}개 저장 완료"
                                )));
                            });
                        }
                    }
                    WorkerCmd::DeleteFile(item) => {
                        if let Some(ref mut c) = client {
                            match c.delete_file(&item.remote_path) {
                                Ok(()) => {
                                    let _ = evt_tx.send(WorkerEvent::FileDeleted {
                                        remote_path: item.remote_path,
                                        name: item.name,
                                    });
                                    if let Ok(sd) = c.get_sd_space() {
                                        let _ = evt_tx.send(WorkerEvent::SdSpace(sd));
                                    }
                                }
                                Err(e) => {
                                    let _ = evt_tx.send(WorkerEvent::Error(format!("삭제 실패: {e}")));
                                }
                            }
                        }
                    }
                    WorkerCmd::FormatSd => {
                        if let Some(ref mut c) = client {
                            match c.format_sd_card() {
                                Ok(()) => {
                                    let sd = c.get_sd_space().ok();
                                    let _ = evt_tx.send(WorkerEvent::SdFormatted(sd));
                                }
                                Err(e) => {
                                    let _ = evt_tx.send(WorkerEvent::Error(format!("SD 포맷 실패: {e}")));
                                }
                            }
                        }
                    }
                },
                Err(RecvTimeoutError::Timeout) => {
                    if let Some(ref mut c) = client {
                        let notes = c.poll_notifications();
                        for n in notes {
                            match n.kind.as_str() {
                                "photo_taken" => {
                                    if let Some(fname) =
                                        n.param.as_deref().and_then(|p| p.rsplit('/').next())
                                    {
                                        captured_categories
                                            .insert(fname.to_string(), last_photo_category);
                                    }
                                    if !tl_photo_running {
                                        photo_deadline = None;
                                        let msg = match n
                                            .param
                                            .as_deref()
                                            .and_then(|p| p.rsplit('/').next())
                                        {
                                            Some(fname) => format!("사진 저장 완료: {fname}"),
                                            None => "사진이 SD카드에 저장되었습니다.".to_string(),
                                        };
                                        let _ = evt_tx.send(WorkerEvent::PhotoCaptureState {
                                            capturing: false,
                                            gallery_dirty: true,
                                            message: msg,
                                        });
                                        if let Ok(sd) = c.get_sd_space() {
                                            let _ = evt_tx.send(WorkerEvent::SdSpace(sd));
                                        }
                                    }
                                }
                                "video_record_complete" => {
                                    video_save_deadline = None;
                                    if let Some(fname) =
                                        n.param.as_deref().and_then(|p| p.rsplit('/').next())
                                    {
                                        captured_categories
                                            .insert(fname.to_string(), last_record_category);
                                    }
                                    let _ = evt_tx.send(WorkerEvent::RecordingState {
                                        recording: false,
                                        saving: false,
                                        secs: 0,
                                        gallery_dirty: true,
                                        message: "녹화가 SD카드에 안전하게 저장되었습니다.".to_string(),
                                    });
                                    if let Ok(sd) = c.get_sd_space() {
                                        let _ = evt_tx.send(WorkerEvent::SdSpace(sd));
                                    }
                                    if c.start_live_view().is_ok() {
                                        let _ = evt_tx.send(WorkerEvent::RestartLiveReceiver(c.rtsp_url()));
                                    }
                                }
                                "precise_cont_complete" => {
                                    tl_photo_running = false;
                                    let _ = evt_tx.send(WorkerEvent::TimelapsePhotoState {
                                        running: false,
                                        gallery_dirty: true,
                                        message: "타임랩스 사진 촬영이 저장·종료되었습니다.".to_string(),
                                    });
                                }
                                "card_removed" => {
                                    let _ = evt_tx.send(WorkerEvent::Error("SD카드가 분리되었습니다.".to_string()));
                                }
                                "card_insert" => {
                                    let _ = evt_tx.send(WorkerEvent::Info("SD카드가 인식되었습니다.".to_string()));
                                }
                                _ => {}
                            }
                        }

                        if let Some(deadline) = photo_deadline {
                            if Instant::now() >= deadline {
                                photo_deadline = None;
                                let _ = evt_tx.send(WorkerEvent::PhotoCaptureState {
                                    capturing: false,
                                    gallery_dirty: true,
                                    message: "사진 저장 처리가 완료되었습니다.".to_string(),
                                });
                                if let Ok(sd) = c.get_sd_space() {
                                    let _ = evt_tx.send(WorkerEvent::SdSpace(sd));
                                }
                            }
                        }
                        if let Some(deadline) = video_save_deadline {
                            if Instant::now() >= deadline {
                                video_save_deadline = None;
                                let _ = evt_tx.send(WorkerEvent::RecordingState {
                                    recording: false,
                                    saving: false,
                                    secs: 0,
                                    gallery_dirty: true,
                                    message: "녹화 저장 처리가 완료되었습니다.".to_string(),
                                });
                                if let Ok(sd) = c.get_sd_space() {
                                    let _ = evt_tx.send(WorkerEvent::SdSpace(sd));
                                }
                                if c.start_live_view().is_ok() {
                                    let _ = evt_tx.send(WorkerEvent::RestartLiveReceiver(c.rtsp_url()));
                                }
                            }
                        }

                        if photo_deadline.is_none()
                            && video_save_deadline.is_none()
                            && last_heartbeat.elapsed() >= Duration::from_secs(15)
                        {
                            last_heartbeat = Instant::now();
                            if let Ok(b) = c.get_battery() {
                                let _ = evt_tx.send(WorkerEvent::Battery(b));
                            }
                        }
                    }
                }
                Err(RecvTimeoutError::Disconnected) => break,
            }
        }
    });
}
__YI_EOF__

if [ "$MODE" = "workspace" ]; then
python3 - "$WS/Cargo.toml" "$APP_DIR/Cargo.toml" "$APP_DIR/src/main.rs" <<'PYEOF'
import sys, re
from pathlib import Path

ws_toml_path = Path(sys.argv[1])
app_toml_path = Path(sys.argv[2])
main_rs_path = Path(sys.argv[3])

ws_text = ws_toml_path.read_text(encoding="utf-8")

fallbacks = {
    "prefree-common": '{ path = "../../crates/prefree-common" }',
    "eframe": '"0.29"',
    "serde": '{ version = "1", features = ["derive"] }',
    "serde_json": '"1"',
    "anyhow": '"1"',
    "dirs": '"5"',
    "natord": '"1"',
    "rfd": '"0.15"',
}

ws_deps_section = ""
m_deps = re.search(r'\[workspace\.dependencies\](.*?)(\n\[|\Z)', ws_text, re.S)
if m_deps:
    ws_deps_section = m_deps.group(1)

dep_lines = []
for name, fb in fallbacks.items():
    if re.search(rf'(?m)^\s*{re.escape(name)}\s*=', ws_deps_section):
        dep_lines.append(f"{name} = {{ workspace = true }}")
    else:
        dep_lines.append(f"{name} = {fb}")

app_toml = (
    '[package]\n'
    'name = "yi-cam-rs"\n'
    'version = "1.3.0"\n'
    'edition = "2021"\n\n'
    '[dependencies]\n' + "\n".join(dep_lines) + "\n"
)
app_toml_path.write_text(app_toml, encoding="utf-8")

m_eframe = re.search(r'(?m)^\s*eframe\s*=\s*.*?"(\d+)\.(\d+)', ws_deps_section)
if m_eframe and (int(m_eframe.group(1)), int(m_eframe.group(2))) <= (0, 27):
    m_txt = main_rs_path.read_text(encoding="utf-8")
    m_txt = m_txt.replace("Box::new(|cc| Ok(Box::new(YiCamApp::new(cc))))", "Box::new(|cc| Box::new(YiCamApp::new(cc)))")
    main_rs_path.write_text(m_txt, encoding="utf-8")

if '"apps/*"' in ws_text or '"apps/yi-cam-rs"' in ws_text:
    print("워크스페이스 멤버 설정이 이미 준비되어 있습니다.")
else:
    m = re.search(r'(members\s*=\s*\[)([^\]]*)(\])', ws_text, re.S)
    if m:
        body = m.group(2).rstrip()
        sep = "" if body.endswith(",") or not body.strip() else ","
        new_text = ws_text[:m.start(2)] + body + sep + '\n    "apps/yi-cam-rs",\n' + ws_text[m.end(2):]
        ws_toml_path.write_text(new_text, encoding="utf-8")
        print("Cargo.toml members에 apps/yi-cam-rs를 추가했습니다.")
PYEOF
else
cat <<'__YI_EOF__' > "$APP_DIR/Cargo.toml"
[package]
name = "yi-cam-rs"
version = "1.3.0"
edition = "2021"

[dependencies]
eframe = "0.29"
serde = { version = "1", features = ["derive"] }
serde_json = "1"
anyhow = "1"
dirs = "5"
natord = "1"
rfd = "0.15"
__YI_EOF__

cat <<'__YI_EOF__' > "$APP_DIR/src/fonts.rs"
use eframe::egui;

pub fn setup_korean_fonts(ctx: &egui::Context) {
    let candidates = [
        "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
        "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
        "/usr/share/fonts/truetype/nanum/NanumGothic.ttf",
        "/usr/share/fonts/truetype/unfonts-core/UnDotum.ttf",
        "/System/Library/Fonts/AppleSDGothicNeo.ttc",
    ];
    for path in candidates {
        if let Ok(bytes) = std::fs::read(path) {
            let mut fonts = egui::FontDefinitions::default();
            fonts.font_data.insert(
                "korean".to_owned(),
                egui::FontData::from_owned(bytes),
            );
            fonts
                .families
                .entry(egui::FontFamily::Proportional)
                .or_default()
                .insert(0, "korean".to_owned());
            fonts
                .families
                .entry(egui::FontFamily::Monospace)
                .or_default()
                .push("korean".to_owned());
            ctx.set_fonts(fonts);
            break;
        }
    }
}
__YI_EOF__
python3 - "$APP_DIR/src/main.rs" "$APP_DIR/src/app.rs" <<'PYEOF'
import sys
from pathlib import Path
m = Path(sys.argv[1])
m.write_text("mod fonts;\n" + m.read_text(encoding="utf-8"), encoding="utf-8")
a = Path(sys.argv[2])
a.write_text(
    a.read_text(encoding="utf-8").replace(
        "prefree_common::fonts::setup_korean_fonts",
        "crate::fonts::setup_korean_fonts",
    ),
    encoding="utf-8",
)
PYEOF
fi

echo "[2/4] 테스트 및 릴리즈 빌드 중..."
if [ "$MODE" = "workspace" ]; then
    cd "$WS"
    cargo test -p yi-cam-rs
    cargo build --release -p yi-cam-rs
else
    cd "$APP_DIR"
    cargo test
    cargo build --release
fi

echo "[3/4] ~/.local/bin/yi-cam-rs 설치 중..."
TARGET_DIR="$(cargo metadata --format-version 1 --no-deps | python3 -c 'import sys,json; print(json.load(sys.stdin)["target_directory"])')"
install -m 755 "$TARGET_DIR/release/yi-cam-rs" "$HOME/.local/bin/yi-cam-rs"

if [ "$(uname -s)" = "Linux" ]; then
    echo "[4/4] 앱 메뉴 및 바탕화면 바로가기 생성 중..."
    mkdir -p "$HOME/.local/share/applications"
    DESKTOP_CONTENT="[Desktop Entry]
Type=Application
Name=샤오미 Yi 1세대 제어기
Comment=Xiaomi Yi 1세대 액션캠 Wi-Fi 제어 · 라이브뷰 · 다운로드
Exec=$HOME/.local/bin/yi-cam-rs
Icon=camera-video
Terminal=false
Categories=AudioVideo;Utility;
"
    printf '%s' "$DESKTOP_CONTENT" > "$HOME/.local/share/applications/yi-cam-rs.desktop"
    for DESK in "$HOME/바탕화면" "$HOME/Desktop"; do
        if [ -d "$DESK" ]; then
            printf '%s' "$DESKTOP_CONTENT" > "$DESK/yi-cam-rs.desktop"
            chmod +x "$DESK/yi-cam-rs.desktop"
        fi
    done
fi

if ! command -v ffmpeg >/dev/null 2>&1; then
    echo "안내: 내장 라이브뷰를 사용하려면 ffmpeg를 설치하세요 -> sudo apt install -y ffmpeg"
fi
echo "설치 완료! 실행: ~/.local/bin/yi-cam-rs"
