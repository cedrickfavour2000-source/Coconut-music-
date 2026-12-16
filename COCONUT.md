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
