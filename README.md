# 인스타 저장 (InstaSaver)

갤럭시(안드로이드)에서 인스타그램 게시물·릴스·스토리를 **최고화질**로 저장하는 공유 단축 앱. (자매 앱: twitter-saver)

## 다운로드
**[⬇ InstaSaver.apk 다운로드 (최신 버전)](https://github.com/lcr0605/insta-saver/releases/latest/download/InstaSaver.apk)** · [모든 버전](https://github.com/lcr0605/insta-saver/releases)

비공개 저장소라서 권한이 있는 GitHub 계정으로 로그인한 브라우저에서만 받아집니다.
받은 파일을 폰에서 열고, 물어보면 "출처를 알 수 없는 앱 설치"를 허용하세요. (Android 8.0 이상)

## 사용법
1. 앱을 열어 **인스타그램 로그인** (처음 한 번. 비밀번호는 저장하지 않고 WebView 로그인 쿠키만 폰에 보관)
2. 인스타 앱에서 게시물 → 공유(종이비행기) → 하단 공유 목록에서 **인스타 저장**
3. 영상/릴스만 있는 게시물 → 바로 다운로드
4. 사진(캐러셀 포함) → 하단 시트 목록에서 선택 → **다운로드**

다운로드 창을 열어 두면 저장 후 갤러리 첫 화면을 1.5초 보여주고 원래 앱으로 자동 복귀 (창을 닫으면 저장만)

저장 위치: 사진 `Pictures/InstaSaver/`, 영상 `Movies/InstaSaver/` · 갤러리 날짜 = 다운로드 시점 · 다운로드 알림 없음
파일명: `<아이디>_<shortcode>[_<번호>].<확장자>`, 스토리는 `<아이디>_story_<id>`

지원 링크: `/p/`, `/reel/`, `/reels/`, `/tv/`, `/stories/<user>/<id>`, `/stories/highlights/<id>`, `/share/...`(리다이렉트 해석)

## 화질
- **사진**: `image_versions2.candidates` 중 가로×세로 최대 (인스타 서버 보관 최대치, 보통 1080~1440px)
- **영상**: 같은 게시물을 iOS 앱 / Android 앱 / 웹 방식으로 각각 조회해 가장 높은 해상도를 고름
  (인스타는 iOS 앱 요청에만 1440p를 주는 경우가 있음. 웹은 보통 720p 제한)
  - 일반 mp4(소리 포함)와 DASH(영상·소리 분리)를 비교 → 해상도 높은 쪽, 같으면 파일 크기 큰 쪽
  - DASH가 H.264/HEVC면 `MediaMuxer`로 재인코딩 없이 합침
  - DASH가 **AV1/VP9**(720p 초과 화질은 보통 이 둘뿐)이면 갤러리 재생·mp4 합치기가 안 돼서
    `Transcoder`가 **H.264 High**(하드웨어 인코더, 원본 비트레이트의 2.5배·최소 12Mbps)로 변환, 소리는 원본 복사
  - 합치기/변환은 `MediaJob`(JobService, 알림 없음)에서 실행

## 구조
| 파일 | 역할 |
|---|---|
| `InstaApi.kt` | 링크 파싱, shortcode→media id, `www.instagram.com/api/v1/...` 호출, DASH 파싱 |
| `Session.kt` / `LoginActivity.kt` | WebView 로그인, 쿠키(sessionid/csrftoken) |
| `ShareActivity.kt` | 공유 대상 하단 시트 UI |
| `Downloader.kt` | DownloadManager(알림 없음, 앱 임시 폴더) + Jobs 기록 |
| `DownloadReceiver.kt` | 완료 → (DASH면 합치기) → mp4 시각 수정 → MediaStore 등록 |
| `MediaJob.kt` | 합치기·변환 백그라운드 작업 |
| `Progress.kt` | 하단 시트에 띄우는 진행률 (변환이 있으면 다운로드 40% + 변환 60%) |
| `Transcoder.kt` | AV1/VP9 → H.264 변환 (디코더→Surface→인코더) |
| `Muxer.kt` / `Mp4Time.kt` / `Gallery.kt` | 영상+소리 합치기 / mp4 헤더 시각 덮어쓰기 / 갤러리 등록 |

## 빌드
```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
./gradlew assembleRelease   # app/build/outputs/apk/release/app-release.apk
adb install -r app/build/outputs/apk/release/app-release.apk
```

## 한계 / 유지보수
- 인스타 내부 API(웹 `X-IG-App-ID: 936619743392459`)를 쓰므로 구조가 바뀌면 `InstaApi.kt` 수정 필요
- 로그인 유지: 응답의 갱신 쿠키 반영 + 쿠키 백업/자동 복구 (직접 로그아웃 전엔 유지)
- 비공개 계정은 로그인 계정이 팔로우 중일 때만 가능
- 짧은 시간에 대량으로 받으면 계정이 일시 제한될 수 있음
