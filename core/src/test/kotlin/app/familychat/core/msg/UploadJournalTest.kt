package app.familychat.core.msg

import app.familychat.core.crypto.AttachmentCipher
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UploadJournalTest {
    private val dir = Files.createTempDirectory("fc-journal").toFile()
    private val journal = UploadJournal(dir)
    private fun source(bytes: Int = 5000): File = File.createTempFile("fc-src", ".bin").apply { writeBytes(ByteArray(bytes) { it.toByte() }) }

    /** Encrypts [source] to where the journal wants it and notes it, as the engine does. */
    private fun keep(id: String, source: File): ByteArray {
        val key = AttachmentCipher.newKey()
        dir.mkdirs()
        val digest = source.inputStream().use { input -> journal.sealedFile(id).outputStream().use { out -> AttachmentCipher.encrypt(key, input, source.length(), out) } }
        journal.put(id, key, digest, source)
        return key
    }

    @Test fun `what was kept is found again, key and all, also by a journal opened later`() {
        val src = source()
        val key = keep("m1", src)
        journal.setUploadId("m1", "upload-7")
        val found = assertNotNull(UploadJournal(dir).find("m1", src))
        assertContentEquals(key, found.key)
        assertEquals("upload-7", found.uploadId)
        assertEquals(5000, found.plainSize)
        assertEquals(AttachmentCipher.encryptedSize(5000), found.sealed.length())
        assertNull(journal.find("m2", src), "another message has nothing")
    }

    @Test fun `a file that changed since it was encrypted is not continued`() {
        val src = source()
        keep("m1", src)
        src.appendBytes(ByteArray(10))
        assertNull(journal.find("m1", src))
        assertTrue(dir.listFiles().isNullOrEmpty(), "and nothing of the old copy stays")
    }

    @Test fun `a file written anew with the same length is not continued either`() {
        val src = source()
        keep("m1", src)
        src.setLastModified(src.lastModified() + 5000)
        assertNull(journal.find("m1", src))
    }

    @Test fun `an encrypted copy that is not whole is thrown away`() {
        val src = source()
        keep("m1", src)
        journal.sealedFile("m1").writeBytes(ByteArray(100))
        assertNull(journal.find("m1", src))
        assertTrue(dir.listFiles().isNullOrEmpty())
    }

    @Test fun `forgetting the upload keeps the copy`() {
        val src = source()
        keep("m1", src)
        journal.setUploadId("m1", "u"); journal.setUploadId("m1", null)
        assertNull(assertNotNull(journal.find("m1", src)).uploadId)
    }

    @Test fun `noting an upload for a message nothing is kept of creates nothing`() {
        journal.setUploadId("gone", "u")
        assertTrue(dir.listFiles().isNullOrEmpty())
        assertNull(journal.uploadId("gone"))
    }

    @Test fun `clearing up removes what no waiting message needs, but nothing fresh`() {
        val a = source(); val b = source(); val c = source()
        keep("waiting", a); keep("orphan", b); keep("just-begun", c)
        val longAgo = System.currentTimeMillis() - 3600_000
        dir.listFiles()!!.filter { journal.find("just-begun", c)!!.sealed.nameWithoutExtension != it.name.substringBefore('.') }.forEach { it.setLastModified(longAgo) }
        journal.keepOnly(listOf("waiting"))
        assertNotNull(journal.find("waiting", a))
        assertNull(journal.find("orphan", b))
        assertNotNull(journal.find("just-begun", c), "a message queued a moment ago may not be in the list yet")
    }

    @Test fun `ids of any shape are safe as file names`() {
        val src = source()
        keep("../../etc/passwd", src)
        assertTrue(dir.listFiles()!!.all { it.parentFile == dir && it.name.matches(Regex("up-[0-9a-f-]{36}\\.(sealed|json)")) }, dir.list()!!.toList().toString())
        assertNotNull(journal.find("../../etc/passwd", src))
    }
}
