# Coconut

Coconut is a fork of [YMusic V4](https://github.com/ymusic-io/YMusicV4) re-skinned to the Coconut (Apple Music style) look.
All credit for the player engine, YouTube / YT Music scraping, downloads, SponsorBlock, ymix and everything under the hood
goes to the YMusic authors. Like YMusic, Coconut is free software under the GNU GPL v3.0 (see LICENSE).

Changes from upstream:
- App name Coconut, applicationId `io.coconut.music` (debug: `io.coconut.music.debug`), installs beside YMusic.
- Coconut palette (brand red #FA2D48, iOS grounds), rounded artwork (10dp large, 6dp small), floating glass mini player,
  bottom tab bar (Discover, YT Music, Library + round Search button). The drawer still holds every other section.
- SponsorBlock falls back to the public sponsor.ajay.app API when no YMusic service URL is set.
- No telemetry or remote config by default: Sentry DSN and the YMusic service URL are empty unless you set them.
- `.github/workflows/coconut-debug.yml` builds a debug APK on every push; the upstream release pipeline runs on tags only.

## Pass 3: local library features (Music Nest style)

Already in YMusic and kept: Folders tab with breadcrumbs, sort (name, date added, type, track number), multi-select
(add to playlist, delete, play/queue), 10-band EQ with presets + bass + virtualizer, three player widgets
(small, compact, large, square), Opus/Vorbis/FLAC/AAC/MP3/WAV playback through ExoPlayer, play history.

Added by Coconut:
- **Network sources** (Library toolbar, globe icon): SMB 2/3 shares (smbj), WebDAV (http/https, Basic auth) and
  Google Drive (drive.readonly). Browse folders, tap to stream (Range requests through a 127.0.0.1 proxy, so
  seeking works), "Play all", or download one / all into the Library's download folder.
- **Share → "Add to Coconut"**: audio files shared from any app (one or many) are copied into the download folder
  and indexed.
- **Songs filters**: All, Recently played, Unplayed (not in recent history), Top rated, Hi-Res, Lossless, and one
  chip per format in your library. **More sorts**: artist, album, year, length, file size.
- **Batch tag editing** from the selection bar (pencil): artist / album / genre / year / rating / artwork for many songs.
- **Tag editor** (song menu → Edit tags): title, artist, album, genre, year, track, rating, artwork, embedded lyrics.
  Written into the file with ffmpeg stream copy (no re-encode) for MP3, FLAC, M4A/ALAC, OGG/Opus, WAV, MKA.
- **MusicBrainz lookup** in the tag editor, with the front cover from the Cover Art Archive.
- **Star ratings** (0 to 5) in Song info and the tag editor; stored in Coconut's library database.
- **Song info**: codec, bit depth, sample rate, bitrate, channels, size, Hi-Res badge.
  Bit depth / sample rate are read during a scan; rescan a folder to fill them for older files.
- **Lyrics**: embedded tags (USLT / LYRICS / ©lyr), a same-name `.lrc` next to the file, or an imported `.lrc`.
  Synced LRC highlights and follows the current line in Now Playing; tap a line to seek.
- **Audiobook mode**: per folder (folder menu → Audiobook mode) and, by default, any file of 20+ minutes. Each file
  remembers where you stopped and resumes there.
- **EQ lock** (lock icon in the equalizer title bar) so the EQ can't be changed by accident.
- **Lyrics widget** (4x2) with the current line, the next line and prev / play / next.
- **Lossless fallback**: APE, DSF/DFF, WavPack, TTA, AIFF, CAF, W64 (and ALAC when the device decoder fails) are
  decoded once by the bundled ffmpeg to a cached FLAC (max 2 GB, DSD becomes 24-bit / 176.4 kHz) and then played.
  The ffmpeg build adds the needed demuxers and decoders (see the workflow's "Widen ffmpeg" step).

### Google Drive setup (Google Cloud)

Coconut uses Google's Android authorization API, so no client secret ships in the app. Google matches the app by its
package name and signing certificate. One-time setup:

1. Go to https://console.cloud.google.com/ and create a project (e.g. "Coconut").
2. APIs & Services → Library → enable **Google Drive API**.
3. APIs & Services → OAuth consent screen: User type **External**, app name Coconut, your email as support and
   developer contact. Add the scope `.../auth/drive.readonly`. Under **Test users** add every Google account that
   will sign in (while the app is in Testing, only these can).
4. APIs & Services → Credentials → Create credentials → OAuth client ID → **Android**:
   - Package name: `io.coconut.music.debug` (debug builds) and a second client for `io.coconut.music` if you
     build release.
   - SHA-1: `14:CE:66:F1:6C:A0:EF:DE:62:AE:91:07:E0:CC:A0:B4:22:49:1B:D4` (the committed debug key
     `androidApp/coconut-debug.keystore`; for a release key run `keytool -list -v -keystore <your.jks>`).
5. Optional: also create a **Web application** client and put its id in the repo variable `COCONUT_DRIVE_CLIENT_ID`
   (Settings → Secrets and variables → Actions → Variables) or `-Pcoconut.driveClientId=...`. It becomes
   `BuildConfig.DRIVE_WEB_CLIENT_ID`, kept for server-side/offline access later; the in-app sign-in doesn't need it.
6. In Coconut: Library → globe icon → Google Drive → pick the account → allow. Open a folder and tap
   "Use this folder as the Drive root" to pin it.

Note: SMB/WebDAV passwords are stored in the app's private preferences (not encrypted). Streams go through a proxy on
127.0.0.1 only; cleartext http is allowed so that proxy and home-network WebDAV servers work.
