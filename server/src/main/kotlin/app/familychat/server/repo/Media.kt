package app.familychat.server.repo

import app.familychat.server.Db
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

class MediaTooLargeException : Exception("file is too large")
class MediaQuotaException : Exception("storage allowance used up")
class MediaStorageFullException : Exception("the server's disk is nearly full")
class MediaBusyException : Exception("too many uploads at once")
class MediaUploadMissingException : Exception("no such upload")
/** The piece does not begin where the file so far ends. [received]: how much there is. */
class MediaWrongOffsetException(val received: Long) : Exception("the piece does not continue the file")
class MediaIncompleteException : Exception("the file is not all there yet")

/** Encrypted files members send each other: opaque bytes on disk, one row each for ownership, quota and expiry. */
class Media(
    private val db: Db, private val dir: File, private val maxBytes: Long, private val quotaBytes: Long,
    /** Uploads are refused while storing them would leave less than this much free on the disk. */
    private val reserveBytes: Long = 0,
    /** How many uploads one member may have running at the same moment. */
    private val parallelPerOwner: Int = 2,
    /** How many files in pieces one member may have on their way at a time. */
    private val pendingPerOwner: Int = 20,
) {
    /** One piece at a time per upload. A lock lives exactly as long as somebody holds or wants it. */
    private class UploadLock { val lock = java.util.concurrent.locks.ReentrantLock(); var wanted = 0 }
    private val uploadLocks = java.util.concurrent.ConcurrentHashMap<UUID, UploadLock>()
    /** For tests: how many uploads the server holds a lock for right now. */
    internal fun heldUploadLocks(): Int = uploadLocks.size

    /**
     * Runs [block] as the only one working on this upload. Nobody queues behind a piece that is being written, which
     * may take as long as its sender likes: a second request is turned away after [waitMs] at most.
     * @throws MediaBusyException somebody else is working on the upload
     */
    private fun <T> alone(id: UUID, waitMs: Long = 0, block: () -> T): T {
        val mine = uploadLocks.compute(id) { _, l -> (l ?: UploadLock()).also { it.wanted++ } }!!
        try {
            if (!mine.lock.tryLock(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS)) throw MediaBusyException()
            try { return block() } finally { mine.lock.unlock() }
        } finally {
            uploadLocks.compute(id) { _, l -> if (l == null || --l.wanted <= 0) null else l }
        }
    }

    /** What unfinished uploads have announced and not yet written: room on the disk that is spoken for. */
    private fun promised(c: java.sql.Connection): Long {
        val announcedInAll = c.prepareStatement("SELECT COALESCE(SUM(size), 0) FROM media_uploads").use { it.executeQuery().use { rs -> rs.next(); rs.getLong(1) } }
        val written = tmp.listFiles()?.filter { it.name.startsWith("up-") }?.sumOf { it.length() } ?: 0L
        return (announcedInAll - written).coerceAtLeast(0)
    }

    /** The stored size of [owner]'s file [id], or null. A finished upload keeps its id as the file's. */
    private fun storedSize(owner: UUID, id: UUID): Long? = db.tx { c ->
        c.prepareStatement("SELECT size FROM media WHERE id = ? AND owner = ?").use {
            it.setObject(1, id); it.setObject(2, owner)
            it.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else null }
        }
    }
    private fun partial(id: UUID) = File(tmp, "up-$id")

    private fun lockOwner(c: java.sql.Connection, owner: UUID) =
        c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 1))").use { it.setString(1, "media/$owner"); it.execute() }

    private fun used(c: java.sql.Connection, owner: UUID): Long = c.prepareStatement(
        "SELECT (SELECT COALESCE(SUM(size), 0) FROM media WHERE owner = ?) + (SELECT COALESCE(SUM(size), 0) FROM media_uploads WHERE owner = ?)",
    ).use { it.setObject(1, owner); it.setObject(2, owner); it.executeQuery().use { rs -> rs.next(); rs.getLong(1) } }

    /** The announced size of [owner]'s upload, or null if there is none with this id. */
    private fun announced(owner: UUID, id: UUID): Pair<Long, Int>? = db.tx { c ->
        c.prepareStatement("SELECT size, readers FROM media_uploads WHERE id = ? AND owner = ?").use {
            it.setObject(1, id); it.setObject(2, owner)
            it.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) to rs.getInt(2) else null }
        }
    }

    /**
     * Begins a file of [size] bytes that will arrive in pieces. Its size counts against the allowance from now on.
     * @throws MediaTooLargeException, MediaQuotaException, MediaStorageFullException as for [store]
     * @throws MediaBusyException the member has too many unfinished uploads
     */
    fun begin(owner: UUID, size: Long, readers: Int = 1): UUID {
        if (size <= 0 || size > maxBytes) throw MediaTooLargeException()
        dir.mkdirs(); tmp.mkdirs()
        val id = UUID.randomUUID()
        db.tx { c ->
            lockOwner(c, owner)
            if (used(c, owner) + size > quotaBytes) throw MediaQuotaException()
            val pending = c.prepareStatement("SELECT count(*) FROM media_uploads WHERE owner = ?").use {
                it.setObject(1, owner); it.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
            }
            if (pending >= pendingPerOwner) throw MediaBusyException()
            if (reserveBytes > 0) {
                // One member after the other, so that two who begin at the same moment do not both count on the same room.
                c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended('media/reserve', 1))").use { it.execute() }
                // What everybody's unfinished uploads will still write is spoken for, too.
                if (dir.usableSpace - promised(c) - size < reserveBytes) throw MediaStorageFullException()
            }
            c.prepareStatement("INSERT INTO media_uploads (id, owner, size, readers) VALUES (?, ?, ?, ?)").use {
                it.setObject(1, id); it.setObject(2, owner); it.setLong(3, size); it.setInt(4, readers); it.executeUpdate()
            }
        }
        return id
    }

    /**
     * How much of [owner]'s upload is here, or null if there is none with this id. An upload that was finished
     * answers with its whole size: a phone that never heard the answer to "finish" then simply asks for it again.
     */
    fun received(owner: UUID, id: UUID): Long? = announced(owner, id)?.let { partial(id).length() } ?: storedSize(owner, id)

    /**
     * Adds [length] bytes of [input] at [offset], which must be where the file so far ends. Returns how much is here now.
     * If the connection drops, what did arrive stays, and the next piece goes on from there.
     * @throws MediaUploadMissingException no such upload of this member
     * @throws MediaWrongOffsetException the piece does not begin where the file ends
     * @throws MediaTooLargeException the file would become longer than announced
     * @throws MediaBusyException a piece of this upload is being written, or the member has too many pieces running
     * @throws MediaStorageFullException the disk has become too full meanwhile
     */
    fun append(owner: UUID, id: UUID, offset: Long, input: InputStream, length: Long): Long {
        // Pieces are written as they come in, however slowly: what one member may have running at once is limited.
        if (!enter(owner)) throw MediaBusyException()
        try {
            return alone(id) { appendNow(owner, id, offset, input, length) }
        } finally {
            leave(owner)
        }
    }

    private fun appendNow(owner: UUID, id: UUID, offset: Long, input: InputStream, length: Long): Long {
            val (size, _) = announced(owner, id) ?: throw MediaUploadMissingException()
            val file = partial(id)
            val have = file.length()
            if (offset != have) throw MediaWrongOffsetException(have)
            if (length < 0 || have + length > size) throw MediaTooLargeException()
            // The room was promised when the upload began, but the disk is shared: never write into the reserve.
            if (reserveBytes > 0 && dir.usableSpace - length < reserveBytes) throw MediaStorageFullException()
            tmp.mkdirs()
            java.io.FileOutputStream(file, true).use { out ->
                val buf = ByteArray(64 * 1024)
                var left = length
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) throw IOException("the piece ended $left bytes early")
                    out.write(buf, 0, n)
                    left -= n
                }
            }
            return file.length()
    }

    /**
     * Turns a complete upload into a stored file and returns its id — the upload's own, so that asking a second
     * time, after an answer that got lost, gives the same file instead of a second copy.
     * @throws MediaUploadMissingException no such upload of this member
     * @throws MediaIncompleteException not all of it has arrived
     */
    fun finish(owner: UUID, id: UUID): UUID {
        if (announced(owner, id) == null) return if (storedSize(owner, id) != null) id else throw MediaUploadMissingException()
        return alone(id) {
            val (size, readers) = announced(owner, id) ?: return@alone if (storedSize(owner, id) != null) id else throw MediaUploadMissingException()
            val file = partial(id)
            if (file.length() != size) throw MediaIncompleteException()
            val mediaId = id
            val target = path(mediaId)
            target.parentFile.mkdirs()
            try {
                db.tx { c ->
                    lockOwner(c, owner)
                    c.prepareStatement("DELETE FROM media_uploads WHERE id = ?").use { it.setObject(1, id); it.executeUpdate() }
                    c.prepareStatement("INSERT INTO media (id, owner, size, readers) VALUES (?, ?, ?, ?)").use {
                        it.setObject(1, mediaId); it.setObject(2, owner); it.setLong(3, size); it.setInt(4, readers); it.executeUpdate()
                    }
                    Files.move(file.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                }
            } catch (e: Throwable) {
                // The rows were rolled back: the upload is as it was, so the bytes go back to where it looks for them.
                if (target.isFile && !file.exists()) runCatching { Files.move(target.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE) }
                target.delete()
                throw e
            }
            mediaId
        }
    }

    /** Gives an upload up: its bytes go and its size is free again. Nothing happens if it is not this member's. */
    fun cancel(owner: UUID, id: UUID) {
        if (announced(owner, id) == null) return
        // A piece that is just arriving is waited for a moment; if it takes longer, the daily clean-up removes the upload.
        try {
            alone(id, waitMs = 3_000) {
                val mine = db.tx { c ->
                    c.prepareStatement("DELETE FROM media_uploads WHERE id = ? AND owner = ?").use { it.setObject(1, id); it.setObject(2, owner); it.executeUpdate() } > 0
                }
                if (mine) partial(id).delete()
            }
        } catch (e: MediaBusyException) { }
    }

    /** Clears away uploads that were begun more than a day ago and have not received a piece for a day. */
    private fun purgeAbandonedUploads() {
        val stale = System.currentTimeMillis() - 24L * 3600 * 1000
        val old = db.tx { c ->
            c.prepareStatement("SELECT id FROM media_uploads WHERE created_at < now() - interval '1 day'").use {
                it.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getObject(1, UUID::class.java)) } }
            }
        }
        for (id in old) try {
            alone(id) {
                val file = partial(id)
                if (!file.exists() || file.lastModified() < stale) {
                    db.tx { c -> c.prepareStatement("DELETE FROM media_uploads WHERE id = ?").use { it.setObject(1, id); it.executeUpdate() } }
                    file.delete()
                }
            }
        } catch (e: MediaBusyException) { }   // a piece is being written this moment: it is not abandoned
    }

    private val tmp = File(dir, "tmp")
    private val running = java.util.concurrent.ConcurrentHashMap<UUID, Int>()

    /** Takes one of the member's upload places, or returns false if all are taken. */
    private fun enter(owner: UUID): Boolean {
        var entered = false
        running.compute(owner) { _, n -> if ((n ?: 0) < parallelPerOwner) { entered = true; (n ?: 0) + 1 } else n }
        return entered
    }

    private fun leave(owner: UUID) { running.compute(owner) { _, n -> if (n == null || n <= 1) null else n - 1 } }

    /** Ids are random UUIDs, so the path never contains anything a client chose. */
    private fun path(id: UUID): File = id.toString().let { File(File(dir, it.take(2)), it) }

    /**
     * Stores exactly [declaredSize] bytes of [input] and returns the new id.
     * @throws MediaTooLargeException over the per-file limit, or the stream holds more than declared
     * @throws MediaQuotaException the owner's allowance would be exceeded
     * @throws MediaBusyException the owner already has as many uploads running as allowed
     * @throws MediaStorageFullException the disk is too full to take it
     * @throws java.io.IOException the stream ended early
     */
    fun store(owner: UUID, input: InputStream, declaredSize: Long, readers: Int = 1,
              /** A lifetime of its own, in hours (see [purgeExpired]); null: the general one. */
              keepHours: Int? = null): UUID {
        if (declaredSize < 0 || declaredSize > maxBytes) throw MediaTooLargeException()
        // Cheap early answer, before anything is written; the binding check is under the lock below.
        if (usedBy(owner) + declaredSize > quotaBytes) throw MediaQuotaException()   // uploads on their way count, too
        // Uploads are written to disk before the allowance check can bind, so what may be in flight at once is
        // limited per member; with that, files being written can never add up to more than the reserve below.
        if (!enter(owner)) throw MediaBusyException()
        try {
            return storeNow(owner, input, declaredSize, readers, keepHours)
        } finally {
            leave(owner)
        }
    }

    private fun storeNow(owner: UUID, input: InputStream, declaredSize: Long, readers: Int, keepHours: Int?): UUID {
        // This disk is shared with the database (and with whatever else runs on the machine): never fill it.
        dir.mkdirs()
        if (reserveBytes > 0 && dir.usableSpace - db.tx { c -> promised(c) } - declaredSize < reserveBytes) throw MediaStorageFullException()
        val id = UUID.randomUUID()
        tmp.mkdirs()
        val part = File(tmp, id.toString())
        try {
            part.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var left = declaredSize
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) throw IOException("upload ended $left bytes early")
                    out.write(buf, 0, n)
                    left -= n
                }
                if (input.read() >= 0) throw MediaTooLargeException()
            }
            val target = path(id)
            target.parentFile.mkdirs()
            try {
                db.tx { c ->
                    // One upload at a time per member, so two parallel uploads cannot both slip under the allowance.
                    lockOwner(c, owner)
                    if (used(c, owner) + declaredSize > quotaBytes) throw MediaQuotaException()
                    c.prepareStatement("INSERT INTO media (id, owner, size, readers, expires_at) VALUES (?, ?, ?, ?, now() + make_interval(hours => ?))").use {
                        it.setObject(1, id); it.setObject(2, owner); it.setLong(3, declaredSize); it.setInt(4, readers)
                        if (keepHours == null) it.setNull(5, java.sql.Types.INTEGER) else it.setInt(5, keepHours)   // no hours: no lifetime of its own
                        it.executeUpdate()
                    }
                    Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                }
            } catch (e: Throwable) {
                target.delete()   // the row was rolled back, so the file must not stay
                throw e
            }
            return id
        } finally {
            part.delete()
        }
    }

    /** The stored file, or null if there is none with this id. */
    fun file(id: UUID): File? = path(id).takeIf { it.isFile }

    /** What counts against the member's allowance: files stored, and files on their way at their full announced size. */
    fun usedBy(owner: UUID): Long = db.tx { c -> used(c, owner) }

    /** Removes the file, bytes and row. Nothing happens if it is already gone. */
    /**
     * [user] has the file safely on their phone. The file goes once as many different members have said so as the
     * uploader announced readers. The uploader counts like anyone else: the echo contact sends files straight back.
     */
    fun done(id: UUID, user: UUID) {
        val gone = db.tx { c ->
            val readers = c.prepareStatement("SELECT readers FROM media WHERE id = ? FOR UPDATE").use {
                it.setObject(1, id)
                it.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else null }
            } ?: return@tx false
            c.prepareStatement("INSERT INTO media_done (media_id, user_id) VALUES (?, ?) ON CONFLICT DO NOTHING").use {
                it.setObject(1, id); it.setObject(2, user); it.executeUpdate()
            }
            val confirmed = c.prepareStatement("SELECT count(*) FROM media_done WHERE media_id = ?").use {
                it.setObject(1, id); it.executeQuery().use { rs -> rs.next(); rs.getInt(1) }
            }
            confirmed >= readers
        }
        if (gone) delete(id)
    }

    fun delete(id: UUID) {
        path(id).delete()
        db.tx { c -> c.prepareStatement("DELETE FROM media WHERE id = ?").use { it.setObject(1, id); it.executeUpdate() } }
    }

    /** Deletes the files whose own lifetime is over, rows and bytes. Returns how many. */
    fun purgeExpired(): Int {
        val over = db.tx { c ->
            c.prepareStatement("SELECT id FROM media WHERE expires_at < now()").use {
                it.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getObject(1, UUID::class.java)) } }
            }
        }
        over.forEach { delete(it) }
        return over.size
    }

    /** Deletes files older than [days] days, rows and bytes, and abandoned partial uploads. Returns how many files. */
    fun purgeOlderThan(days: Int): Int {
        val old = db.tx { c ->
            c.prepareStatement("SELECT id FROM media WHERE created_at < now() - make_interval(days => ?)").use {
                it.setInt(1, days)
                it.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getObject(1, UUID::class.java)) } }
            }
        }
        old.forEach { delete(it) }
        purgeAbandonedUploads()
        val stale = System.currentTimeMillis() - 24L * 3600 * 1000
        tmp.listFiles()?.filter { it.lastModified() < stale }?.forEach { it.delete() }
        return old.size
    }
}
