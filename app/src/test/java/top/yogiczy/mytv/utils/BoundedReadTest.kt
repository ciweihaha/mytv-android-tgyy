package top.yogiczy.mytv.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

class BoundedReadTest {

    @Test
    fun `上限内原样读回`() {
        val data = ByteArray(100_000) { (it % 251).toByte() }
        val read = ByteArrayInputStream(data).readBytesLimited(100_000)
        assertEquals(data.toList(), read.toList())
    }

    @Test
    fun `恰好等于上限不抛错`() {
        assertEquals(3, ByteArrayInputStream(byteArrayOf(1, 2, 3)).readBytesLimited(3).size)
    }

    @Test
    fun `超过上限抛 IOException 而不是整份读进内存`() {
        assertThrows(IOException::class.java) {
            ByteArrayInputStream(ByteArray(100_000)).readBytesLimited(1024)
        }
    }

    @Test
    fun `空流读回空数组`() {
        assertEquals(0, ByteArrayInputStream(ByteArray(0)).readBytesLimited(0).size)
    }

    @Test
    fun `文件封顶读文本`() {
        val dir = Files.createTempDirectory("bounded-read").toFile()
        try {
            val file = File(dir, "cache.txt").apply { writeText("节目单") }
            assertEquals("节目单", file.readTextLimited(1024))
            assertThrows(IOException::class.java) { file.readTextLimited(2) }
        } finally {
            dir.deleteRecursively()
        }
    }
}
