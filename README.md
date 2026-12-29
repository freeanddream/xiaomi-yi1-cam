# 샤오미 Yi 1세대(YDXJ01XY) 액션캠 제어 앱

공식 앱 지원이 종료된 **샤오미 Yi 액션캠 1세대(Ambarella A7LS)**를 계정·서버 없이 로컬 Wi-Fi(`192.168.42.1`)로 직접 제어하는 오픈소스 앱입니다.

* **실시간 라이브뷰**: `rtsp://192.168.42.1/live` (UDP ↔ TCP 자동 복구)
* **원격 촬영 제어**: 동영상, 타임랩스 영상, 사진, 타임랩스 사진, 연사, 타이머, 녹화 타이머
* **전체 설정 & 시간 자동 동기화**: 연결 시 카메라 시계 자동 맞춤, 카메라 허용 옵션 동적 조회·변경, SD 포맷
* **SD카드 갤러리**: 목록 조회(TCP + HTTP 폴백), 진행률 표시 다운로드, 삭제

---

## Linux Mint (iMac · 맥북에어) 한 줄 설치

터미널에 아래 한 줄을 복사해 붙여넣으면 자동으로 환경을 감지해 설치합니다.
* `~/apps-workspace`가 있으면(iMac): `~/apps-workspace/apps/yi-cam-rs` 워크스페이스 앱으로 설치
* `~/apps-workspace`가 없으면(맥북에어 등): `~/yi-cam-rs` 독립 앱으로 설치 (내장 한글 폰트 로더 포함)

```bash
curl -fsSL https://raw.githubusercontent.com/freeanddream/xiaomi-yi1-cam/main/install_yi_cam_rs.sh | bash
```

> 내장 라이브뷰에는 `ffmpeg`가 필요합니다: `sudo apt install -y ffmpeg`

설치 후 앱 메뉴 또는 바탕화면의 **샤오미 Yi 1세대 제어기** 아이콘(또는 `~/.local/bin/yi-cam-rs`)으로 실행하세요.

---

## Android 설치 (APK)

1. 스마트폰에서 [yi1-cam-v1.0.0.apk 바로 다운로드](https://github.com/freeanddream/xiaomi-yi1-cam/raw/main/releases/yi1-cam-v1.0.0.apk)를 눌러 설치합니다.
2. 카메라 Wi-Fi를 켜고 앱에서 **YDXJ_ Wi-Fi 자동 검색 및 연결**(기본 비밀번호 `1234567890`)을 누릅니다.
