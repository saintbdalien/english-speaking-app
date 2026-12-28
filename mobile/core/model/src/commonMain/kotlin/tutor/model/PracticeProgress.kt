package tutor.model

data class PracticeProgress(
    val localDate: String,
    val timezone: String,
    val confirmedVoiceSeconds: Long,
    val estimatedVoiceSeconds: Long,
    val goalVoiceSeconds: Long,
    val completedTextTurns: Int,
)
