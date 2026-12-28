package tutor.platform

/** Refresh credentials only. Access tokens stay in memory for the active session. */
interface SecureTokenStore {
    suspend fun load(): String?
    suspend fun save(refreshToken: String)
    suspend fun clear()
}
