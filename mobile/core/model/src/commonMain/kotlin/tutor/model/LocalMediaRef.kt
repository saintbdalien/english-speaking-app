package tutor.model

data class AudioBlobId(val value: String)

data class LocalMediaRef(
    val id: AudioBlobId,
    val mimeType: String,
    val durationMs: Long,
    val sizeBytes: Long,
)
