# 샤오미 Yi 1세대(YDXJ01XY) 액션캠 제어 앱

공식 앱 지원이 종료된 **샤오미 Yi 액션캠 1세대(Ambarella A7LS)**를 계정·서버 없이 로컬 Wi-Fi(`192.168.42.1`)로 직접 제어하는 오픈소스 앱입니다.

### 주요 기능 (Linux Mint v1.3.0 / Android v1.2.0)
* **PC 제어기 내장 Wi-Fi 자동 검색·연결 (v1.3.0)**: Linux Mint(`nmcli`) · macOS(`networksetup`)에서 앱 안에서 바로 `YDXJ_` 카메라 Wi-Fi를 찾고 원클릭 연결·재시도·이전 Wi-Fi 복귀 지원
* **실시간 라이브뷰**: `rtsp://192.168.42.1/live` (UDP ↔ TCP 자동 복구)
* **백그라운드 실행 유지**: Android `connectedDevice` 포그라운드 서비스 + WakeLock/WifiLock / Linux Mint 독립 워커 스레드
* **안정적인 촬영 중지**: 녹화(`514`) 및 타임랩스 사진(`770` + `514` 폴백) 중지 최우선 처리 및 상태 자동 복구
* **타임랩스 영상·사진 간격 바로 설정**: 촬영 화면에서 `0.5초~60초` 간격을 원터치 설정 (`rec_mode`/`loop_record` 자동 선행 조정 포함)
* **유형별·날짜별 폴더 자동 정리 저장**:
  * `YiCam/사진/YYYY-MM-DD/`
  * `YiCam/동영상/YYYY-MM-DD/`
  * `YiCam/타임랩스_사진/YYYY-MM-DD/`
  * `YiCam/타임랩스_동영상/YYYY-MM-DD/`
  * `YiCam/연사/YYYY-MM-DD/`
* **촬영 중 SD카드 저장 보호**: 저장 완료(`photo_taken` / `video_record_complete`) 후 갤러리 자동 갱신

---

## Android 설치 / 업데이트 (APK v1.2.0)

1. 스마트폰에서 [yi1-cam-v1.2.0.apk 바로 다운로드](https://github.com/freeanddream/xiaomi-yi1-cam/raw/main/releases/yi1-cam-v1.2.0.apk)를 눌러 설치합니다. (기존 버전 위에 바로 업데이트 가능)
2. 처음 실행 시 **알림 권한**을 허용하면 상단바에서 백그라운드 연결·녹화 상태를 계속 확인할 수 있습니다.

---

## Linux Mint (iMac · 맥북에어) 설치 / 업데이트 (v1.3.0)

터미널에서 아래 명령어를 실행합니다 (`Ctrl+Shift+V` 또는 우클릭 붙여넣기):

```bash
rm -rf /tmp/yi1 && git clone --depth=1 https://github.com/freeanddream/xiaomi-yi1-cam.git /tmp/yi1 && bash /tmp/yi1/install.sh
```

> * 내장 라이브뷰에는 `ffmpeg`가 필요합니다: `sudo apt install -y ffmpeg`
> * **참고**: 샤오미 Yi 1세대는 한 번에 **1대의 기기**만 제어 연결을 허용합니다. 스마트폰 앱이 백그라운드에서 연결 중이라면 스마트폰에서 먼저 **[연결 해제]**한 뒤 PC에서 연결해 주세요.

