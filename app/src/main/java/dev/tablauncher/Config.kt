package dev.tablauncher

/**
 * Default values. Most of these can also be changed on the tablet itself
 * by typing  :config  in the input field (no rebuild needed).
 */
object Config {
    const val VERSION = "2.0"

    // Weather (Open-Meteo, no key needed)
    const val CITY = "თბილისი"
    const val LAT = 41.6938
    const val LON = 44.8015

    // Claude
    const val CLAUDE_MODEL = "claude-haiku-5-5"
    const val CLAUDE_MAX_TOKENS = 700
    const val CLAUDE_SYSTEM =
        "You are a concise assistant built into a developer's Android tablet launcher. " +
            "Reply in the user's language (Georgian if they write in Georgian). " +
            "Keep answers short (up to about 6 sentences) unless asked for more. " +
            "Use plain text; short code snippets are fine, no markdown headers."

    // Voice input language
    const val SPEECH_LANG = "ka-GE"

    // Light-blue accent (matches the face)
    const val ACCENT = "#7CD4FF"

    // Bottom row on first launch (first 5 that are installed)
    val DEFAULT_FAVORITES = listOf(
        "com.termux",
        "com.github.android",
        "com.sec.android.app.sbrowser",
        "com.android.chrome",
        "com.sec.android.app.myfiles",
        "com.android.settings",
        "com.spotify.music",
        "com.google.android.youtube",
    )

    val SHORT_NAMES = mapOf(
        "com.termux" to "term",
        "com.github.android" to "git",
        "com.sec.android.app.sbrowser" to "web",
        "com.android.chrome" to "web",
        "com.sec.android.app.myfiles" to "files",
        "com.android.settings" to "config",
        "com.spotify.music" to "music",
        "com.google.android.youtube" to "video",
        "com.sec.android.app.camera" to "cam",
        "com.sec.android.gallery3d" to "photos",
        "com.samsung.android.messaging" to "msg",
        "com.android.vending" to "store",
        "org.telegram.messenger" to "tg",
        "com.whatsapp" to "chat",
    )
}
