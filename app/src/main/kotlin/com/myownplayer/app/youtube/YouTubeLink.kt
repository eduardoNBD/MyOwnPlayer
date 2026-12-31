package com.myownplayer.app.youtube

object YouTubeLink {
    private val id = Regex("[A-Za-z0-9_-]{11}")
    private val link = Regex(
        """(?:https?://)?(?:www\.|m\.|music\.)?(?:youtu\.be/|youtube\.com/(?:watch\?(?:[^\s#]*&)?v=|shorts/|live/|embed/))([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])""",
    )
    /** Encuentra el video en un enlace, o en el texto que comparte la app de YouTube. */
    fun videoId(text: String): String? = link.find(text.take(2_000))?.groupValues?.get(1) ?: text.trim().takeIf(id::matches)
}
