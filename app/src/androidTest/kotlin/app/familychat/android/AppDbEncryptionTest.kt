package app.familychat.android

import app.familychat.android.data.AppDb
import app.familychat.android.data.RoomMessageStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.security.SecureRandom
import java.util.UUID
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppDbEncryptionTest {
    private val canary = "PLAINTEXT-CANARY-7f3a9c-Zwetschgenkuchen"

    @Test
    fun databaseFilesDoNotContainMessagePlaintext() = runBlocking {
        val t = TestDb()
        try {
            val db = t.open()
            RoomMessageStore(db).insert(msg("m1", body = canary))
            val needle = canary.toByteArray()
            val needle16 = canary.toByteArray(Charsets.UTF_16LE)
            // while open (write-ahead log still holds the row) …
            assertTrue(t.files().isNotEmpty())
            for (f in t.files()) {
                assertEquals(-1, f.readBytes().indexOfSequence(needle), "plaintext in ${f.name} (open)")
            }
            db.close()
            // … and after a clean close
            val main = ctx().getDatabasePath(t.name)
            assertTrue(main.length() > 0)
            for (f in t.files()) {
                val bytes = f.readBytes()
                assertEquals(-1, bytes.indexOfSequence(needle), "plaintext in ${f.name}")
                assertEquals(-1, bytes.indexOfSequence(needle16), "utf-16 plaintext in ${f.name}")
            }
            assertFalse(main.readBytes().copyOfRange(0, 15).contentEquals("SQLite format 3".toByteArray()), "file is a plain SQLite database")

            // sanity: the scan would have found it — the message is really in there
            val again = t.open()
            assertEquals(canary, RoomMessageStore(again).messages("bob-id").first().single().body)
            again.close()
        } finally {
            t.delete()
        }
    }

    @Test
    fun reopeningWithTheStoredKeyWorks() = runBlocking {
        val name = "test-${UUID.randomUUID()}.db"
        try {
            val db = AppDb.open(ctx(), name) // key from DbKey
            RoomMessageStore(db).insert(msg("m1", body = "kept"))
            db.close()

            val again = AppDb.open(ctx(), name)
            assertEquals("kept", RoomMessageStore(again).messages("bob-id").first().single().body)
            again.close()
        } finally {
            TestDb(name).delete()
        }
    }

    @Test
    fun aWrongKeyCannotOpenTheDatabase() {
        runBlocking {
            val t = TestDb()
            try {
                val db = t.open()
                RoomMessageStore(db).insert(msg("m1"))
                db.close()

                val wrong = ByteArray(32).also { SecureRandom().nextBytes(it) }
                assertFails {
                    val bad = AppDb.open(ctx(), t.name, wrong)
                    try {
                        RoomMessageStore(bad).messages("bob-id").first()
                    } finally {
                        bad.close()
                    }
                }

                // the right key still works afterwards
                val good = t.open()
                assertEquals(1, RoomMessageStore(good).messages("bob-id").first().size)
                good.close()
            } finally {
                t.delete()
            }
        }
    }

    @Test
    fun openDoesNotWipeTheCallersKeyArray() {
        val t = TestDb()
        try {
            val copy = t.key.copyOf()
            val db = t.open()
            db.openHelper.writableDatabase
            db.close()
            assertTrue(copy.contentEquals(t.key))
        } finally {
            t.delete()
        }
    }
}
