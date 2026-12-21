package app.familychat.android.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * The single account row plus an in-memory copy of its token for callers that cannot suspend
 * (OkHttp token providers). Use one instance per database, and call [load] once at start-up.
 */
class AccountStore(private val db: AppDb) {
    private val dao = db.accountDao()

    @Volatile
    private var token: String? = null

    /** Reads the stored account (if any) into the token cache and returns it. */
    suspend fun load(): AccountEntity? = dao.get().also { token = it?.token }

    suspend fun get(): AccountEntity? = dao.get()

    fun flow(): Flow<AccountEntity?> = dao.flow()

    /** Inserts or replaces the account row and updates the token cache. */
    suspend fun save(a: AccountEntity) {
        dao.upsert(a)
        token = a.token
    }

    suspend fun updateProfile(displayName: String, about: String) {
        dao.updateProfile(displayName, about)
    }

    /**
     * Returns the first of [count] unused one-time prekey ids and marks them as taken, atomically.
     * The first call returns 102 (ids 1..101 belong to the initial key set).
     *
     * @throws IllegalStateException if there is no account yet
     */
    suspend fun reservePreKeyIds(count: Int): Int {
        require(count >= 0) { "count must not be negative" }
        return dao.reservePreKeyIds(count)
    }

    /**
     * Wipes every table: account, contacts, messages, receipts and all Signal state. For when
     * this user was removed from the server. Afterwards the database is as good as new;
     * [RoomSignalStore] instances created before this call must be thrown away.
     */
    suspend fun clearEverything() {
        token = null
        withContext(Dispatchers.IO) { db.clearAllTables() }
        token = null
    }

    /** The current token as of the last [load] / [save] / [clearEverything]; never blocks, any thread. */
    fun cachedToken(): String? = token
}
