package top.yogiczy.mytv.ui.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import top.yogiczy.mytv.data.utils.Constants

class VideoPlayerLoadTimeoutMigrationTest {
    @Test
    fun `old default migrates once to the new default`() {
        assertEquals(
            Constants.VIDEO_PLAYER_LOAD_TIMEOUT,
            migratedVideoPlayerLoadTimeout(15_000L, migrationDone = false),
        )
    }

    @Test
    fun `explicit fifteen seconds survives after migration`() {
        // 迁移做过之后，15 秒是用户主动选的档位，不能再被换成 30 秒
        assertEquals(15_000L, migratedVideoPlayerLoadTimeout(15_000L, migrationDone = true))
    }

    @Test
    fun `other values are untouched either way`() {
        assertEquals(5_000L, migratedVideoPlayerLoadTimeout(5_000L, migrationDone = false))
        assertEquals(30_000L, migratedVideoPlayerLoadTimeout(30_000L, migrationDone = false))
        assertEquals(10_000L, migratedVideoPlayerLoadTimeout(10_000L, migrationDone = true))
    }
}
