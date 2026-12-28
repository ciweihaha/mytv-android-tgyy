package top.yogiczy.mytv.ui.screens.leanback.video.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3BufferDurationsTest {
    @Test
    fun `直播缓冲 min 8 秒 max 60 秒 开播 2 秒 重缓冲 4 秒`() {
        // 原先 min/max 沿用 ExoPlayer 默认 50 秒，min 50 秒已超过
        // HLS 清单窗口（6 分片约 36–48 秒），播放器总想拉满窗口
        // 外、贴近直播边缘易重缓冲。min 8 秒够抗取票/网络抖动又
        // 不追旧分片，max 60 秒留后台攒缓冲上限；开播 2 秒、
        // 重缓冲 4 秒就续播，直播流实时到、门槛太高等于冻住
        assertEquals(8_000, LeanbackMedia3VideoPlayer.MIN_BUFFER_MS)
        assertEquals(60_000, LeanbackMedia3VideoPlayer.MAX_BUFFER_MS)
        assertEquals(2_000, LeanbackMedia3VideoPlayer.BUFFER_FOR_PLAYBACK_MS)
        assertEquals(4_000, LeanbackMedia3VideoPlayer.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
    }

    @Test
    fun `重缓冲门槛比开播门槛高且不超过 min 缓冲——续播多攒一点才稳`() {
        assertTrue(
            LeanbackMedia3VideoPlayer.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS >
                LeanbackMedia3VideoPlayer.BUFFER_FOR_PLAYBACK_MS,
        )
        assertTrue(
            LeanbackMedia3VideoPlayer.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS <=
                LeanbackMedia3VideoPlayer.MIN_BUFFER_MS,
        )
        assertTrue(
            LeanbackMedia3VideoPlayer.MAX_BUFFER_MS >=
                LeanbackMedia3VideoPlayer.MIN_BUFFER_MS,
        )
    }
}
