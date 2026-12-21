package app.familychat.android

import app.familychat.android.data.DbKey
import java.io.File
import java.security.KeyStore
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DbKeyTest {
    @Test
    fun returnsTheSame32BytesOnEveryCall() {
        val first = DbKey.getOrCreate(ctx())
        val second = DbKey.getOrCreate(ctx())
        assertEquals(32, first.size)
        assertContentEquals(first, second)
        assertFalse(first.all { it == 0.toByte() })
    }

    @Test
    fun fileOnDiskDoesNotContainTheKeyInClear() {
        val key = DbKey.getOrCreate(ctx())
        val file = File(ctx().filesDir, "db.key")
        assertTrue(file.exists())
        val onDisk = file.readBytes()
        assertEquals(-1, onDisk.indexOfSequence(key))
        // not even a recognisable part of it
        assertEquals(-1, onDisk.indexOfSequence(key.copyOfRange(0, 8)))
        assertEquals(-1, onDisk.indexOfSequence(key.copyOfRange(24, 32)))
    }

    @Test
    fun wrappingKeyLivesInTheAndroidKeystore() {
        DbKey.getOrCreate(ctx())
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertTrue(ks.containsAlias("familychat_db_key"))
        // a Keystore-held secret key never reveals its material
        assertEquals(null, ks.getKey("familychat_db_key", null).encoded)
    }

    @Test
    fun concurrentCallersAllGetTheSameKey() {
        val results = java.util.Collections.synchronizedList(ArrayList<ByteArray>())
        val threads = (1..8).map { Thread { results += DbKey.getOrCreate(ctx()) } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(8, results.size)
        results.forEach { assertContentEquals(results[0], it) }
    }
}
