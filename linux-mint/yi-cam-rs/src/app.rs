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
