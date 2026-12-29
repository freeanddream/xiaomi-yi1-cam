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
