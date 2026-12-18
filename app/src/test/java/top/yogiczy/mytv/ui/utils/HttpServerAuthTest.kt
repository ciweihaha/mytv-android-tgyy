package top.yogiczy.mytv.ui.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpServerAuthTest {
    @Test
    fun `generated code is six digits`() {
        repeat(20) {
            val code = generateAccessCode()
            assertEquals(6, code.length)
            assertTrue(code.all { it.isDigit() })
        }
    }

    @Test
    fun `only the exact code is authorized`() {
        assertTrue(isAuthorizedAccessCode("123456", "123456"))
        assertFalse(isAuthorizedAccessCode("123457", "123456"))
        assertFalse(isAuthorizedAccessCode("", "123456"))
        assertFalse(isAuthorizedAccessCode("   ", "123456"))
        assertFalse(isAuthorizedAccessCode(null, "123456"))
    }

    @Test
    fun `five failures in a minute throttles`() {
        val now = 1_000_000L
        assertFalse(isAuthThrottled(emptyList(), now))
        assertFalse(
            isAuthThrottled(
                listOf(now - 10_000, now - 20_000, now - 30_000, now - 40_000),
                now,
            )
        )
        assertTrue(
            isAuthThrottled(
                listOf(now - 10_000, now - 20_000, now - 30_000, now - 40_000, now - 50_000),
                now,
            )
        )
        // 窗口外的旧失败不计入
        assertFalse(
            isAuthThrottled(
                listOf(now - 61_000, now - 62_000, now - 63_000, now - 64_000, now - 65_000),
                now,
            )
        )
    }

    @Test
    fun `upload size limit is exclusive`() {
        assertFalse(isUploadSizeExceeded(0))
        assertFalse(isUploadSizeExceeded(MAX_UPLOAD_APK_BYTES))
        assertTrue(isUploadSizeExceeded(MAX_UPLOAD_APK_BYTES + 1))
        assertFalse(isUploadSizeExceeded(100, maxBytes = 100))
        assertTrue(isUploadSizeExceeded(101, maxBytes = 100))
    }

    @Test
    fun `request body limit only rejects declared oversize`() {
        assertFalse(isRequestBodyTooLarge(null, MAX_SETTINGS_BODY_BYTES))
        assertFalse(isRequestBodyTooLarge(0, MAX_SETTINGS_BODY_BYTES))
        assertFalse(isRequestBodyTooLarge(MAX_SETTINGS_BODY_BYTES, MAX_SETTINGS_BODY_BYTES))
        assertTrue(isRequestBodyTooLarge(MAX_SETTINGS_BODY_BYTES + 1, MAX_SETTINGS_BODY_BYTES))
    }

    @Test
    fun `throttle is per client not global`() {
        // 一台设备连错 5 次只节流它自己，主人自己的手机不受连累
        val now = 1_000_000L
        val attempts = mutableMapOf<String, ArrayDeque<Long>>()
        repeat(5) { recordAuthFailure(attempts, "192.168.1.50", now - it * 1000L) }
        assertTrue(isAuthThrottledForClient(attempts, "192.168.1.50", now))
        assertFalse(isAuthThrottledForClient(attempts, "192.168.1.7", now))
        // 窗口滑过去后旧记录清掉、空桶移除，表不无限长
        assertFalse(isAuthThrottledForClient(attempts, "192.168.1.50", now + 61_000L))
        assertTrue(attempts.isEmpty())
    }

    @Test
    fun `stale upload temp only matches old temp files`() {
        val now = 10_000_000L
        val hour = 60L * 60 * 1000
        assertTrue(isStaleUploadTempFile("uploaded_apk_123.apk", now - hour - 1, now))
        // 正在传的临时文件 mtime 是新的，不误删
        assertFalse(isStaleUploadTempFile("uploaded_apk_123.apk", now - 1000, now))
        // 正式文件不匹配模式，永不被清
        assertFalse(isStaleUploadTempFile("uploaded_apk.apk", now - hour - 1, now))
        assertFalse(isStaleUploadTempFile("epg.json", now - hour - 1, now))
    }

    @Test
    fun `attempt exactly at window edge does not count`() {
        val now = 1_000_000L
        // 正好 60 秒前的失败已滑出窗口：5 次也不节流；若 < 写成 <=，这里会误判节流
        assertFalse(
            isAuthThrottled(
                listOf(now - 60_000, now - 60_000, now - 60_000, now - 60_000, now - 60_000),
                now,
            )
        )
        // 差 1 毫秒还在窗口内：5 次应节流
        assertTrue(
            isAuthThrottled(
                listOf(now - 59_999, now - 59_999, now - 59_999, now - 59_999, now - 59_999),
                now,
            )
        )
    }
}
