package dev.ahmed.savlino.playback.playlists

import dev.ahmed.savlino.playback.QueueEntry

internal data class Playlist(
    val id: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val entries: List<QueueEntry> = emptyList(),
)

internal fun validPlaylistName(name: String): Boolean = name.trim().let { it.codePointCount(0, it.length) in 1..60 }
