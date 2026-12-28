package tutor

import tutor.data.PracticeSession
import tutor.domain.RefreshPracticeProgress
import tutor.platform.AudioHost
import tutor.platform.SecureTokenStore

/** Created by the host after authentication. Close before switching accounts. */
internal class AppGraph(
    val session: PracticeSession,
    val tokens: SecureTokenStore,
    private val audioHost: AudioHost,
) {
    val progress = session.progress
    val refreshProgress = RefreshPracticeProgress(progress)

    val audio = audioHost.session

    fun close() {
        try {
            audioHost.close()
        } finally {
            session.close()
        }
    }
}
