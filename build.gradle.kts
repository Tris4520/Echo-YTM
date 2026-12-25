plugins {
    kotlin("multiplatform") version "2.5.0"
    id("dev.brahmkshatriya.echo.wasm") version "0.1.0"
}

group = "dev.brahmkshatriya.echo.extension"
version = "1.1.1"

kotlin {
    jvmToolchain(21)
}

echoExtensionRepo {
    packageId = "dev.brahmkshatriya.echo.extension.ytm"
    version = "1.1.1"
    versionCode = 111
    minEchoVersion = "0.0.1"
    license = "GPL-3.0"
    repoUrl = "https://github.com/Tris4520/Echo-YTM"
    author("Echo Community")

    extension("ytm") {
        name = "YouTube Music"
        description = "Stream music, albums, artists, playlists, radio, and lyrics from YouTube Music"
        icon = "assets/icon.png"
        tags("music", "streaming", "youtube", "ytm")

        links {
            https("music.youtube.com")
            http("music.youtube.com")
        }

        permissions {
            http(
                "music.youtube.com",
                "youtube.com",
                "*.youtube.com",
                "googlevideo.com",
                "*.googlevideo.com",
                "googleusercontent.com",
                "*.googleusercontent.com",
                "ytimg.com",
                "*.ytimg.com",
            )
            storage()
            credentials()
            webView(
                "music.youtube.com",
                "youtube.com",
                "*.youtube.com",
                "google.com",
                "*.google.com",
                "accounts.google.com",
            )
        }
    }
}
