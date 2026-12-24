# InstaSaver

An Android share-sheet app that saves Instagram posts, reels, and stories in the **highest quality** available. Built for and tested on a Samsung Galaxy phone.

## Download
**[⬇ Download InstaSaver.apk (latest)](https://github.com/lcr0605/insta-saver/releases/latest/download/InstaSaver.apk)** · [All releases](https://github.com/lcr0605/insta-saver/releases)

Open the downloaded file on your phone and allow "Install unknown apps" if prompted. (Android 8.0+)

## Usage
The app's interface is in Korean, and it appears on your phone as **인스타 저장**.

1. Open the app and **log in to Instagram** (first time only). Your password is not stored; only the WebView login cookies are kept on the phone.
2. In Instagram, tap share (paper plane) on a post and choose **인스타 저장** from the share sheet.
3. Posts with only videos or reels start downloading right away.
4. For photos, including carousels, pick the ones you want in the bottom sheet and tap **다운로드** (Download).

You can also open the app and paste a link.

The sheet shows download progress. If you keep it open, the gallery appears for 1.5 seconds after saving and you are then returned to the app you came from (Samsung Gallery only). If you close it, the download still finishes in the background.

- **Saved to:** photos in `Pictures/InstaSaver/`, videos in `Movies/InstaSaver/`
- **Gallery date:** the time of download
- **Notifications:** none
- **File names:** `<username>_<shortcode>[_<number>].<ext>`, or `<username>_story_<id>` for stories
- **Supported links:** `/p/`, `/reel/`, `/reels/`, `/tv/`, `/stories/<user>/<id>`, `/stories/highlights/<id>`, `/share/...` (redirects are resolved)

## Quality
- **Photos:** the largest width × height in `image_versions2.candidates`, usually 1080–1440px.
- **Videos:** the same post is requested as the iOS app, the Android app, and the web, and the highest resolution wins. Instagram sometimes returns 1440p only to the iOS app, while the web is usually limited to 720p.
  - Regular mp4 (with audio) is compared with DASH (separate video and audio). The higher resolution wins; if equal, the larger file wins.
  - H.264/HEVC DASH streams are merged with `MediaMuxer` without re-encoding.
  - **AV1/VP9** DASH streams (usually the only option above 720p) can't be played in the gallery or merged into mp4, so `Transcoder` converts them to **H.264 High** with the hardware encoder at 2.5× the source bitrate (12 Mbps minimum). Audio is copied as is.
  - Merging and conversion run in `MediaJob` (a JobService, with no notification).

## Code structure
| File | Role |
|---|---|
| `InstaApi.kt` | Link parsing, shortcode → media ID, Instagram API calls, DASH parsing |
| `Session.kt` / `LoginActivity.kt` | WebView login and cookies (sessionid/csrftoken) |
| `MainActivity.kt` | Home screen: login status, paste a link, instructions |
| `ShareActivity.kt` | Bottom sheet shown from the share menu |
| `Downloader.kt` | DownloadManager (no notification, app temp folder) and job records |
| `Progress.kt` | Progress shown in the sheet (40% download + 60% conversion when converting) |
| `DownloadReceiver.kt` | On completion: hands DASH files to `MediaJob`, publishes the rest to the gallery |
| `MediaJob.kt` | Background merging and conversion |
| `Transcoder.kt` | AV1/VP9 → H.264 (decoder → Surface → encoder) |
| `Muxer.kt` / `Mp4Time.kt` / `Gallery.kt` | Merge video and audio / rewrite mp4 header timestamps / add to MediaStore |

## Build
```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
./gradlew assembleRelease   # app/build/outputs/apk/release/app-release.apk
adb install -r app/build/outputs/apk/release/app-release.apk
```
`local.properties` must contain `sdk.dir=/Users/<you>/Library/Android/sdk`. Release builds are signed with the local debug key.

## Limitations
- The app uses Instagram's internal API, so `InstaApi.kt` may need updates when Instagram changes it.
- Login is kept by applying refreshed cookies and restoring them from a backup, until you log out yourself.
- Posts from private accounts can be saved only if the logged-in account follows them.
- Downloading a lot in a short time may get your account temporarily restricted.
