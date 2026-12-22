# 인스타 저장 (InstaSaver)

갤럭시(안드로이드)에서 인스타그램 게시물·릴스·스토리를 **최고화질**로 저장하는 공유 단축 앱. (자매 앱: twitter-saver)

## 사용법
1. 앱을 열어 **인스타그램 로그인** (처음 한 번. 비밀번호는 저장하지 않고 WebView 로그인 쿠키만 폰에 보관)
2. 인스타 앱에서 게시물 → 공유(종이비행기) → 하단 공유 목록에서 **인스타 저장**
3. 영상/릴스만 있는 게시물 → 바로 다운로드
4. 사진(캐러셀 포함) → 하단 시트 목록에서 선택 → **다운로드**

저장 위치: 사진 `Pictures/InstaSaver/`, 영상 `Movies/InstaSaver/` · 갤러리 날짜 = 다운로드 시점 · 다운로드 알림 없음
파일명: `<아이디>_<shortcode>[_<번호>].<확장자>`, 스토리는 `<아이디>_story_<id>`

지원 링크: `/p/`, `/reel/`, `/reels/`, `/tv/`, `/stories/<user>/<id>`, `/stories/highlights/<id>`, `/share/...`(리다이렉트 해석)

## 화질
- **사진**: `image_versions2.candidates` 중 가로×세로 최대 (인스타 서버 보관 최대치, 보통 1080~1440px)
- **영상**: `video_versions`(소리 포함 mp4) 최고 해상도와 `video_dash_manifest`(영상·소리 분리) 최고 해상도를 비교.
  DASH가 더 높으면 영상·소리를 따로 받아 `MediaMuxer`로 **재인코딩 없이** 합침 (화질 손실 없음)

## 구조
| 파일 | 역할 |
|---|---|
| `InstaApi.kt` | 링크 파싱, shortcode→media id, `www.instagram.com/api/v1/...` 호출, DASH 파싱 |
| `Session.kt` / `LoginActivity.kt` | WebView 로그인, 쿠키(sessionid/csrftoken) |
| `ShareActivity.kt` | 공유 대상 하단 시트 UI |
| `Downloader.kt` | DownloadManager(알림 없음, 앱 임시 폴더) + Jobs 기록 |
| `DownloadReceiver.kt` | 완료 → (DASH면 합치기) → mp4 시각 수정 → MediaStore 등록 |
| `Muxer.kt` / `Mp4Time.kt` | 영상+소리 합치기 / mp4 헤더 시각 덮어쓰기 |

## 빌드
```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
./gradlew assembleRelease   # app/build/outputs/apk/release/app-release.apk
adb install -r app/build/outputs/apk/release/app-release.apk
```

## 한계 / 유지보수
- 인스타 내부 API(웹 `X-IG-App-ID: 936619743392459`)를 쓰므로 구조가 바뀌면 `InstaApi.kt` 수정 필요
- 비공개 계정은 로그인 계정이 팔로우 중일 때만 가능
- 짧은 시간에 대량으로 받으면 계정이 일시 제한될 수 있음
