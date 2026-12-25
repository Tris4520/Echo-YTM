# Echo-YTM

YouTube Music `.ewasm` extension for the Compose Multiplatform version of [Echo](https://github.com/brahmkshatriya/echo/tree/compose).

## Features
- **Home feed** with mood/genre chip tabs and continuation pagination
- **Search** with live autocomplete suggestions and tabbed results (`All`, `Songs`, `Videos`, `Albums`, `Artists`, `Playlists`)
- **Opus audio streaming** (`audio/webm`) using `VISIONOS` / `ANDROID_VR` fallbacks for direct progressive playback *(AAC `audio/mp4` skipped in favor of Opus; video playback disabled until Echo ships its video player)*
- **Albums, Artists, Playlists** with continuation pagination
- **Radio** (`Up Next` / automix stations)
- **Lyrics** (unsynced YouTube Music lyrics)
- **Share links & deep links** (`music.youtube.com`)

## Building
This extension depends on the Echo SDK from the [`compose` branch of `brahmkshatriya/echo`](https://github.com/brahmkshatriya/echo/tree/compose) (not yet on Maven Central), plus JDK 21 and a Rust toolchain (GNU on Windows or default `gcc` on Linux).

See [`.github/workflows/build.yml`](.github/workflows/build.yml) for the exact build steps.
