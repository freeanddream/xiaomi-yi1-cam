# 샤오미 Yi 1세대(YDXJ01XY) 액션캠 제어 앱

공식 앱 지원이 종료된 **샤오미 Yi 액션캠 1세대(Ambarella A7LS)**를 계정·서버 없이 로컬 Wi-Fi(`192.168.42.1`)로 직접 제어하는 오픈소스 앱입니다.

* **실시간 라이브뷰**: `rtsp://192.168.42.1/live` (UDP ↔ TCP 자동 복구)
* **백그라운드 실행 유지 (v1.1.0)**:
  * Android: `connectedDevice` 포그라운드 서비스 + WakeLock/WifiLock으로 화면 꺼짐·앱 전환 중에도 연결·녹화·다운로드 유지
  * Linux Mint: 창 최소화/백그라운드 상태에서도 독립 워커 스레드가 카메라 알림·하트비트·다운로드 유지
* **촬영 중 SD카드 저장 보호 (v1.1.0)**: 사진/영상 저장 완료(`photo_taken` / `video_record_complete`) 전이나 녹화 중 갤러리 이동 시 SD카드 조회 충돌을 차단하고 저장 완료 즉시 갤러리를 자동 갱신
* **원격 촬영 제어**: 동영상, 타임랩스 영상, 사진, 타임랩스 사진, 연사, 타이머, 녹화 타이머
* **전체 설정 & 시간 자동 동기화**: 연결 시 카메라 시계 자동 맞춤, 카메라 허용 옵션 동적 조회·변경, SD 포맷
* **SD카드 갤러리**: 목록 조회(TCP + HTTP 폴백), 진행률 표시 다운로드, 삭제

---

## Linux Mint (iMac · 맥북에어) 설치 / 업데이트

터미널에 아래 한 줄을 복사해 붙여넣으면 자동으로 환경을 감지해 설치(또는 v1.1.0 덮어쓰기 업데이트)합니다.

```bash
curl -fsSL --http1.1 -o /tmp/install_yi_cam_rs.sh https://raw.githubusercontent.com/freeanddream/xiaomi-yi1-cam/main/install_yi_cam_rs.sh && bash /tmp/install_yi_cam_rs.sh
```

> 내장 라이브뷰에는 `ffmpeg`가 필요합니다: `sudo apt install -y ffmpeg`

---

## Android 설치 / 업데이트 (APK v1.1.0)

1. 스마트폰에서 [yi1-cam-v1.1.0.apk 바로 다운로드](https://github.com/freeanddream/xiaomi-yi1-cam/raw/main/releases/yi1-cam-v1.1.0.apk)를 눌러 설치합니다. (기존 v1.0.0 위에 바로 업데이트 가능)
2. 처음 실행 시 **알림 권한**을 허용하면 상단바에서 백그라운드 연결·녹화 상태를 계속 확인할 수 있습니다.
3. 카메라 Wi-Fi를 켜고 앱에서 **YDXJ_ Wi-Fi 자동 검색 및 연결**(기본 비밀번호 `1234567890`)을 누릅니다.
