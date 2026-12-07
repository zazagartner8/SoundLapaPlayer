package com.example.data.remote

import androidx.compose.runtime.Immutable

@Immutable
enum class SearchPlatform(val id: String) {
    ALL("all"),
    YOUTUBE_MUSIC("youtube_music"),
    SOUNDCLOUD("soundcloud"),
    DEEZER("deezer"),
    AUDIUS("audius"),
    LOCAL("local"),
}
