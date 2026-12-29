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
