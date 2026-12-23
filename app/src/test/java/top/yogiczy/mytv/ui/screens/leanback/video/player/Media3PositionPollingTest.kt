package top.yogiczy.mytv.ui.screens.leanback.video.player

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3PositionPollingTest {
    @Test
    fun `ended stream stops the position polling loop`() {
        assertTrue(shouldStopPositionPolling(Player.STATE_ENDED))
    }

    @Test
    fun `idle player stops the position polling loop`() {
        assertTrue(shouldStopPositionPolling(Player.STATE_IDLE))
    }

    @Test
    fun `ready keeps polling to watch for stalls`() {
        assertFalse(shouldStopPositionPolling(Player.STATE_READY))
    }

    @Test
    fun `buffering keeps polling to watch for stalls`() {
        assertFalse(shouldStopPositionPolling(Player.STATE_BUFFERING))
    }

    @Test
    fun `恢复播放时已就绪才重起位置轮询`() {
        // 暂停退后台停掉的轮询，回前台已 READY 必须重起（断流盯
        // 位置、帧率补值靠它）；没播起来/已播完不起，READY 回调
        // 之后会自己起
        assertTrue(shouldResumePositionPolling(Player.STATE_READY))
        assertFalse(shouldResumePositionPolling(Player.STATE_BUFFERING))
        assertFalse(shouldResumePositionPolling(Player.STATE_IDLE))
        assertFalse(shouldResumePositionPolling(Player.STATE_ENDED))
    }

    @Test
    fun `tag 没给帧率时用一秒内实测帧数补`() {
        assertEquals(24f, supplementFrameRate(0f, 24), 0.001f)
    }

    @Test
    fun `卡顿时帧数为零留着旧值不清零`() {
        assertEquals(0f, supplementFrameRate(0f, 0), 0.001f)
    }

    @Test
    fun `tag 给了帧率就不动实测值`() {
        assertEquals(25f, supplementFrameRate(25f, 24), 0.001f)
    }
}
