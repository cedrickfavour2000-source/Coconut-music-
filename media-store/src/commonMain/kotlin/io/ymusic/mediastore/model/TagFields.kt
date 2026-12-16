package io.ymusic.mediastore.model

/** The editable tags of a local file (Coconut's tag editor). Null clears a field. */
data class TagFields(
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val genre: String? = null,
    val year: Int? = null,
    val trackNumber: Int? = null,
)
