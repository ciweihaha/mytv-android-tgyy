package top.yogiczy.mytv.ui.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import top.yogiczy.mytv.data.utils.Constants
import top.yogiczy.mytv.data.utils.iptvSourceCandidates
import top.yogiczy.mytv.data.utils.migrateIptvSourceUrl
import top.yogiczy.mytv.data.utils.migrateLegacyDomain
import top.yogiczy.mytv.data.utils.migrateLegacyHost

/** 域名迁移：已存旧域名地址读出时改写新域名，其他地址不动。 */
class LegacyDomainMigrationTest {
    @Test
    fun `旧域名子域名地址改写到新域名`() {
        assertEquals(
            "https://live.ciweihaha.dpdns.org/live.m3u",
            migrateLegacyDomain("https://live.ciweihaha.win/live.m3u"),
        )
        assertEquals(
            "https://ysp.ciweihaha.dpdns.org/epg.xml",
            migrateLegacyDomain("https://ysp.ciweihaha.win/epg.xml"),
        )
    }

    @Test
    fun `新域名与用户自己的地址原样返回`() {
        assertEquals(
            "https://live.ciweihaha.dpdns.org/live.m3u",
            migrateLegacyDomain("https://live.ciweihaha.dpdns.org/live.m3u"),
        )
        assertEquals(
            "https://example.com/live.m3u",
            migrateLegacyDomain("https://example.com/live.m3u"),
        )
        assertEquals("", migrateLegacyDomain(""))
    }

    @Test
    fun `只改主机名，路径参数与仿冒主机不动`() {
        // 路径/参数里出现旧域名不改
        assertEquals(
            "https://example.com/.ciweihaha.win/live.m3u?u=//ciweihaha.win",
            migrateLegacyDomain("https://example.com/.ciweihaha.win/live.m3u?u=//ciweihaha.win"),
        )
        // 仿冒主机：旧域名只是别人域名的子域，不改
        assertEquals(
            "https://ciweihaha.win.evil.com/live.m3u",
            migrateLegacyDomain("https://ciweihaha.win.evil.com/live.m3u"),
        )
        assertEquals(
            "https://notciweihaha.win/live.m3u",
            migrateLegacyDomain("https://notciweihaha.win/live.m3u"),
        )
        // 带端口与裸域名
        assertEquals(
            "https://live.ciweihaha.dpdns.org:8443/live.m3u",
            migrateLegacyDomain("https://live.ciweihaha.win:8443/live.m3u"),
        )
        assertEquals(
            "https://ciweihaha.dpdns.org/live.m3u",
            migrateLegacyDomain("https://ciweihaha.win/live.m3u"),
        )
        // 无 scheme 的串原样返回
        assertEquals("live.ciweihaha.win", migrateLegacyDomain("live.ciweihaha.win"))
    }

    @Test
    fun `裸主机名迁移`() {
        assertEquals("live.ciweihaha.dpdns.org", migrateLegacyHost("live.ciweihaha.win"))
        assertEquals("ciweihaha.dpdns.org", migrateLegacyHost("ciweihaha.win"))
        assertEquals("example.com", migrateLegacyHost("example.com"))
        assertEquals("ciweihaha.win.evil.com", migrateLegacyHost("ciweihaha.win.evil.com"))
    }

    @Test
    fun `断开 vod 子域名与旧默认直播源改到 workers dev 主源`() {
        assertEquals(
            Constants.IPTV_SOURCE_URL,
            migrateIptvSourceUrl("https://vod.ciweihaha.dpdns.org/live.m3u"),
        )
        assertEquals(
            Constants.IPTV_SOURCE_URL,
            migrateIptvSourceUrl("https://vod.ciweihaha.win/live.m3u"),
        )
        assertEquals(
            Constants.IPTV_SOURCE_URL,
            migrateIptvSourceUrl(Constants.IPTV_SOURCE_URL_BACKUP),
        )
        assertEquals(
            "https://example.com/live.m3u",
            migrateIptvSourceUrl("https://example.com/live.m3u"),
        )
    }

    @Test
    fun `直播源候选主备顺序且自填源不换`() {
        assertEquals(
            listOf(Constants.IPTV_SOURCE_URL, Constants.IPTV_SOURCE_URL_BACKUP),
            iptvSourceCandidates(Constants.IPTV_SOURCE_URL),
        )
        assertEquals(
            listOf(Constants.IPTV_SOURCE_URL, Constants.IPTV_SOURCE_URL_BACKUP),
            iptvSourceCandidates("https://vod.ciweihaha.dpdns.org/live.m3u"),
        )
        assertEquals(
            listOf("https://example.com/live.m3u"),
            iptvSourceCandidates("https://example.com/live.m3u"),
        )
    }
}
