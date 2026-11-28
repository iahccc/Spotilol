package com.project.lol.webview.helpers

private val ANALYTICS_DOMAINS = listOf(
    "doubleclick.net",
    "googlesyndication.com",
    "fastly-insights.com",
    "sentry.io",
    "t.6sc.co",
    "tracker.samplicio.us",
    "adsrvr.org",
    "aet.spotify.com",
    "adeventtracker.spotify.com",
    "pixel-static.spotify.com",
    "pixel.spotify.com",
    "retargeting-pixels",
    "spotify.com/gabo-receiver-service/public/v3/events"
    // workbox-window REMOVED: Spotify now loads it as a lazy webpack chunk
    // (chunk 6201) during web-player init. Blocking it caused ChunkLoadError
    // -> React error boundary -> "Something wrong with page".
)

private val POWER_HOG_HOSTS = listOf(
    "canvasset.scdn.co",
    "video-ak.spotify.com",
    "video-provider.net"
)

private val VIDEO_EXTENSIONS = listOf(".mp4", ".m4s", ".m3u8", ".webm")

// Explicit ad media CDNs. Generic Spotify music CDNs (/audio/) are intentionally
// excluded here and handled only via exact ad file IDs from AdStateHook.
private val AD_CDN_PATTERNS = listOf(
    "scdn.co/mp3-ad/",
    "mp3ad.scdn.co",
    "audio-ads.spotify.com",
    "ads-akp.spotify.com",
    "ads-fa.spotify.com",
    "adstudio-assets.scdn.co",
    "amillionads.com",
    "2mdn.net",
    "adxcel.com"
)

// Resources with these extensions are not MP3 audio; returning silent.mp3 for
// them breaks MSE/video decoders, cover images, or JSON/VAST config requests.
private val NON_MP3_ASSET_EXTENSIONS = listOf(
    ".mp4", ".m4s", ".m4a", ".webm", ".ogg", ".opus", ".m3u8", ".mpd",
    ".jpg", ".jpeg", ".png", ".webp", ".gif", ".svg",
    ".json", ".xml", ".js", ".css", ".vtt"
)

fun isAnalyticsDomain(url: String): Boolean =
    ANALYTICS_DOMAINS.any { url.contains(it) }

fun isPowerHogUrl(url: String): Boolean {
    if (POWER_HOG_HOSTS.any { url.contains(it) }) return true
    if (url.contains("/audio/")) return false
    val path = url.substringBefore('?').substringBefore('#')
    return VIDEO_EXTENSIONS.any { path.endsWith(it, ignoreCase = true) }
}

fun matchAdCdn(url: String): String? =
    AD_CDN_PATTERNS.firstOrNull { url.contains(it) }

fun isNonMp3AssetUrl(url: String): Boolean {
    val path = url.substringBefore('?').substringBefore('#')
    return NON_MP3_ASSET_EXTENSIONS.any { path.endsWith(it, ignoreCase = true) }
}

fun shouldSilenceAdAudio(url: String, matchedAdId: Boolean): Boolean {
    if (!matchedAdId && matchAdCdn(url) == null) return false
    if (url.contains("podz-content") || url.contains("gew4-spclient")) return false
    if (isNonMp3AssetUrl(url)) return false
    return true
}
