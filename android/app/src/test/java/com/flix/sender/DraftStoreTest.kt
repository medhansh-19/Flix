package com.flix.sender

import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DraftStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun item(directory: File, kind: ItemKind): SharedItem {
        val id = UUID.randomUUID()
        val bytes = byteArrayOf(0, 1, 2, -1)
        val file = File(directory, id.toString()).apply { writeBytes(bytes) }
        return SharedItem(id, file, "Fixture.pdf", file.length(),
            MessageDigest.getInstance("SHA-256").digest(bytes).hex(), "application/pdf", byteArrayOf(7, 8), kind)
    }

    @Test fun restoresSameIdsAndBytesAcrossAProcessRestart() {
        val directory = temporary.newFolder()
        val items = listOf(item(directory, ItemKind.Document), item(directory, ItemKind.Video))
        DraftStore(directory).save(items)
        val restored = DraftStore(directory).load()
        assertEquals(items.map { it.id }, restored.map { it.id })
        assertEquals(items.map { it.sha256 }, restored.map { it.sha256 })
        assertArrayEquals(items.first().previewBytes, restored.first().previewBytes)
        DraftStore(directory).save(restored.drop(1))
        DraftStore(directory).discard(restored.first())
        assertEquals(listOf(items.last().id), DraftStore(directory).load().map { it.id })
    }

    @Test fun removesExpiredTamperedAndUnreferencedOriginals() {
        val directory = temporary.newFolder()
        val expired = item(directory, ItemKind.Document)
        expired.file.setLastModified(System.currentTimeMillis() - 86_500_000)
        val tampered = item(directory, ItemKind.Video)
        DraftStore(directory).save(listOf(expired, tampered))
        tampered.file.writeBytes(byteArrayOf(9, 9, 9, 9))
        val orphan = File(directory, UUID.randomUUID().toString()).apply { writeText("orphan") }
        assertTrue(DraftStore(directory).load().isEmpty())
        assertFalse(expired.file.exists())
        assertFalse(tampered.file.exists())
        assertFalse(orphan.exists())
    }

    @Test fun linksAcceptOnlyOneWebDestination() {
        for (url in listOf("https://example.org/a?q=1", "http://example.org/")) assertTrue(SharedItem.validLink(url))
        for (url in listOf("file:///etc/passwd", "javascript:alert(1)", "https://u:p@example.org",
            "https://example.org some text", "https://example.org\nnext")) assertFalse(SharedItem.validLink(url))
    }

    @Test fun namesKeepTypeAndStayWithinUtf8Limit() {
        assertEquals("notes.pdf", SharedItem.fileName("../notes.bin", "application/pdf").substringAfterLast('_'))
        assertTrue(SharedItem.fileName("長い名前".repeat(100), "video/mp4").toByteArray().size <= 230)
        assertTrue(SharedItem.fileName("camera", "video/mp4").endsWith(".mp4"))
    }
}
