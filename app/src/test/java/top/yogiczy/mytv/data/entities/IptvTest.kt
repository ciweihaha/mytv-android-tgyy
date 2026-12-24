package top.yogiczy.mytv.data.entities

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test

class IptvTest {
    @Test
    fun `同名不同地址的频道列表键不同`() {
        val first = Iptv(
            name = "CCTV-1",
            channelName = "cctv1",
            urlList = listOf("http://a.example/1.m3u8"),
        )
        val second = first.copy(urlList = listOf("http://b.example/1.m3u8"))

        assertNotEquals(iptvLazyKey(first), iptvLazyKey(second))
    }

    @Test
    fun `字段带分隔符时列表键不拼错`() {
        val first = Iptv(name = "a|b", channelName = "c")
        val second = Iptv(name = "a", channelName = "b|c")

        assertNotEquals(iptvLazyKey(first), iptvLazyKey(second))
    }

    @Test
    fun `地址列表边界不同时列表键不同`() {
        val first = Iptv(name = "CCTV-1", urlList = listOf("a|b"))
        val second = Iptv(name = "CCTV-1", urlList = listOf("a", "b"))

        assertNotEquals(iptvLazyKey(first), iptvLazyKey(second))
    }

    @Test
    fun `内容相同的频道列表键相同`() {
        val iptv = Iptv(
            name = "CCTV-1",
            channelName = "cctv1",
            tvgId = "cctv1",
            urlList = listOf("http://a.example/1.m3u8"),
        )

        assertEquals(iptvLazyKey(iptv), iptvLazyKey(iptv.copy()))
    }

    @Test
    fun `缓存的列表键与现拼一致且只拼一次`() {
        val iptv = Iptv(
            name = "CCTV-1 综合",
            channelName = "cctv1",
            tvgId = "cctv1",
            urlList = listOf("http://a.example/1.m3u8"),
        )

        assertEquals(iptvLazyKey(iptv), iptv.lazyKey)
        assertSame(iptv.lazyKey, iptv.lazyKey)
        // copy 改了地址是新对象，键跟着新内容走，不串旧缓存
        assertNotEquals(iptv.lazyKey, iptv.copy(urlList = listOf("http://b.example/1.m3u8")).lazyKey)
    }

    @Test
    fun `搜索归一化文本缓存且内容正确`() {
        val iptv = Iptv(name = "CCTV-1 综合", channelName = "CCTV 综合", tvgId = "cctv1")

        assertEquals(listOf("cctv1综合", "cctv综合", "cctv1"), iptv.searchTexts)
        assertSame(iptv.searchTexts, iptv.searchTexts)
    }
}
