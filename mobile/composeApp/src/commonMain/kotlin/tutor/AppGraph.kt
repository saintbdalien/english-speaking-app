package tutor

import tutor.data.PracticeSession
import tutor.domain.RefreshPracticeProgress
import tutor.platform.SecureTokenStore

/** Created by the host after authentication. Close before switching accounts. */
internal class AppGraph(
    val session: PracticeSession,
    val tokens: SecureTokenStore,
) {
    val progress = session.progress
    val refreshProgress = RefreshPracticeProgress(progress)

    fun close() = session.close()
}
