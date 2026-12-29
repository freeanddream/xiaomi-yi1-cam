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
