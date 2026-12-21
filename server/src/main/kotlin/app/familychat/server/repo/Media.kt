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

/** Encrypted files members send each other: opaque bytes on disk, one row each for ownership, quota and expiry. */
class Media(
    private val db: Db, private val dir: File, private val maxBytes: Long, private val quotaBytes: Long,
    /** Uploads are refused while storing them would leave less than this much free on the disk. */
    private val reserveBytes: Long = 0,
    /** How many uploads one member may have running at the same moment. */
    private val parallelPerOwner: Int = 2,
) {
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
    fun store(owner: UUID, input: InputStream, declaredSize: Long, readers: Int = 1): UUID {
        if (declaredSize < 0 || declaredSize > maxBytes) throw MediaTooLargeException()
        // Cheap early answer, before anything is written; the binding check is under the lock below.
        if (usedBy(owner) + declaredSize > quotaBytes) throw MediaQuotaException()
        // Uploads are written to disk before the allowance check can bind, so what may be in flight at once is
        // limited per member; with that, files being written can never add up to more than the reserve below.
        if (!enter(owner)) throw MediaBusyException()
        try {
            return storeNow(owner, input, declaredSize, readers)
        } finally {
            leave(owner)
        }
    }

    private fun storeNow(owner: UUID, input: InputStream, declaredSize: Long, readers: Int): UUID {
        // This disk is shared with the database (and with whatever else runs on the machine): never fill it.
        dir.mkdirs()
        if (reserveBytes > 0 && dir.usableSpace - declaredSize < reserveBytes) throw MediaStorageFullException()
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
                    c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 1))").use { it.setString(1, "media/$owner"); it.execute() }
                    val used = c.prepareStatement("SELECT COALESCE(SUM(size), 0) FROM media WHERE owner = ?").use {
                        it.setObject(1, owner); it.executeQuery().use { rs -> rs.next(); rs.getLong(1) }
                    }
                    if (used + declaredSize > quotaBytes) throw MediaQuotaException()
                    c.prepareStatement("INSERT INTO media (id, owner, size, readers) VALUES (?, ?, ?, ?)").use {
                        it.setObject(1, id); it.setObject(2, owner); it.setLong(3, declaredSize); it.setInt(4, readers); it.executeUpdate()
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

    fun usedBy(owner: UUID): Long = db.tx { c ->
        c.prepareStatement("SELECT COALESCE(SUM(size), 0) FROM media WHERE owner = ?").use {
            it.setObject(1, owner); it.executeQuery().use { rs -> rs.next(); rs.getLong(1) }
        }
    }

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

    /** Deletes files older than [days] days, rows and bytes, and abandoned partial uploads. Returns how many files. */
    fun purgeOlderThan(days: Int): Int {
        val old = db.tx { c ->
            c.prepareStatement("SELECT id FROM media WHERE created_at < now() - make_interval(days => ?)").use {
                it.setInt(1, days)
                it.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getObject(1, UUID::class.java)) } }
            }
        }
        old.forEach { delete(it) }
        val stale = System.currentTimeMillis() - 24L * 3600 * 1000
        tmp.listFiles()?.filter { it.lastModified() < stale }?.forEach { it.delete() }
        return old.size
    }
}
