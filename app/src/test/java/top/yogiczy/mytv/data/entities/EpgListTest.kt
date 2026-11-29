package top.yogiczy.mytv.data.entities

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 节目单按 tvg-id 兜底查：默认直播源和默认节目单是同一批台，但名字写法
 * 不一样（直播源“CCTV综合”、节目单“CCTV-1 综合”），只按名查时 19 个台
 * 显示“无节目”；tvg-id 和节目单 channel 的 id 是同一套，按 id 能找回。
 * 用例里的名字和 id 取自真实默认源（live.m3u / epg.xml，2026-11-11 核对）。
 */
class EpgListTest {
    private fun liveEpg(channel: String, id: String = ""): Epg {
        val now = System.currentTimeMillis()
        return Epg(
            channel = channel,
            id = id,
            programmes = EpgProgrammeList(
                listOf(
                    EpgProgramme(
                        startAt = now - 1800_000,
                        endAt = now + 1800_000,
                        title = "正在播",
                    ),
                )
            ),
        )
    }

    @Test
    fun `name match still wins`() {
        val epgList = EpgList(listOf(liveEpg("湖南卫视", "hnws")))
        val iptv = Iptv(name = "湖南卫视", channelName = "湖南卫视", tvgId = "hnws")

        assertEquals("正在播", epgList.currentProgrammes(iptv)?.now?.title)
        assertEquals("湖南卫视", epgList.epgFor(iptv)?.channel)
    }

    @Test
    fun `name match wins over id match pointing at a different entry`() {
        // 按名查到和按 id 查到指向不同条目：名字对上“湖南卫视”，
        // id 却指向“湖南卫视备”（上游 id 标错的同款）；现有“按名
        // 查到就赢”那档名字与 id 指向同一条，分不清先按名还是
        // 先按 id——先按 id 的话复核不过会回 null、好节目单丢了
        val now = System.currentTimeMillis()
        val epgList = EpgList(
            listOf(
                liveEpg("湖南卫视", "hnws").copy(
                    programmes = EpgProgrammeList(
                        listOf(EpgProgramme(startAt = now - 1800_000, endAt = now + 1800_000, title = "正份"))
                    )
                ),
                liveEpg("湖南卫视备", "hnws2").copy(
                    programmes = EpgProgrammeList(
                        listOf(EpgProgramme(startAt = now - 1800_000, endAt = now + 1800_000, title = "备份"))
                    )
                ),
            )
        )
        val iptv = Iptv(name = "湖南卫视", channelName = "湖南卫视", tvgId = "hnws2")

        assertEquals("湖南卫视", epgList.epgFor(iptv)?.channel)
        assertEquals("正份", epgList.currentProgrammes(iptv)?.now?.title)
    }

    @Test
    fun `falls back to tvg-id when names differ in spelling`() {
        val epgList = EpgList(listOf(liveEpg("CCTV-1 综合", "cctv1")))
        val iptv = Iptv(name = "CCTV综合", channelName = "CCTV综合", tvgId = "cctv1")

        assertEquals("正在播", epgList.currentProgrammes(iptv)?.now?.title)
        assertEquals("CCTV-1 综合", epgList.epgFor(iptv)?.channel)
    }

    @Test
    fun `falls back to tvg-id when channel name is lowercase`() {
        // 壳 816 轮姊妹检查：直播源里小写写的“cctv综合”，按名查不到、
        // 按 tvg-id=cctv1 找回后名字复核要过大小写这一关；1940 轮只
        // 钉了比对函数本身，这档走完整匹配、名字复核在 epgFor 里
        val epgList = EpgList(listOf(liveEpg("CCTV-1 综合", "cctv1")))
        val iptv = Iptv(name = "cctv综合", channelName = "cctv综合", tvgId = "cctv1")

        assertEquals("正在播", epgList.currentProgrammes(iptv)?.now?.title)
        assertEquals("CCTV-1 综合", epgList.epgFor(iptv)?.channel)
    }

    @Test
    fun `falls back to tvg-id when tvg-name is a bare id`() {
        // tvg-name 是纯 id（"cctv1"）的源：拿它对节目单名 "CCTV-1 综合"
        // 永远对不上，id 兜底等于没开；显示名和节目单名是同一套叫法，
        // 拿显示名复核一次就能认出来
        val epgList = EpgList(listOf(liveEpg("CCTV-1 综合", "cctv1")))
        val iptv = Iptv(name = "CCTV-1 综合", channelName = "cctv1", tvgId = "cctv1")

        assertEquals("正在播", epgList.currentProgrammes(iptv)?.now?.title)
        assertEquals("CCTV-1 综合", epgList.epgFor(iptv)?.channel)
    }

    @Test
    fun `falls back to tvg-id ignoring id case`() {
        // 备用源的频道 id 是大写（CCTV1）、直播源的 tvg-id 是小写
        // （cctv1）：id 表的键原样存、查不到；键与查都小写后对上，
        // 显示名 CCTV1 与 tvg-id 相等也过了复核
        val epgList = EpgList(listOf(liveEpg("CCTV1", "CCTV1")))
        val iptv = Iptv(name = "CCTV综合", channelName = "CCTV综合", tvgId = "cctv1")

        assertEquals("正在播", epgList.currentProgrammes(iptv)?.now?.title)
        assertEquals("CCTV1", epgList.epgFor(iptv)?.channel)
    }

    @Test
    fun `id fallback accepts hong kong display names for phoenix and bbc`() {
        // 2026-11-28 节目单补充源给凤凰/BBC 的显示名是港澳写法
        // （鳳凰衛視中文台、鳳凰衛視資訊台、BBC News），直播源写
        // 简体短名（凤凰中文、凤凰资讯、BBC 新闻）。id 已对上时，
        // 名字复核要认繁简、卫视/台后缀与 News/新闻，否则补充的
        // 节目单在界面上仍显示无节目。
        val epgList = EpgList(
            listOf(
                liveEpg("鳳凰衛視中文台", "fhzx"),
                liveEpg("鳳凰衛視資訊台", "fhzixun"),
                liveEpg("BBC News", "bbc"),
            ),
        )

        assertEquals(
            "鳳凰衛視中文台",
            epgList.epgFor(Iptv(name = "凤凰中文", channelName = "凤凰中文", tvgId = "fhzx"))?.channel,
        )
        assertEquals(
            "鳳凰衛視資訊台",
            epgList.epgFor(Iptv(name = "凤凰资讯", channelName = "凤凰资讯", tvgId = "fhzixun"))?.channel,
        )
        assertEquals(
            "BBC News",
            epgList.epgFor(Iptv(name = "BBC 新闻", channelName = "BBC 新闻", tvgId = "bbc"))?.channel,
        )
        // 核心名不同仍不认：中文台的节目单不能贴到资讯台上。
        assertNull(
            epgList.epgFor(Iptv(name = "凤凰资讯", channelName = "凤凰资讯", tvgId = "fhzx")),
        )
    }

    @Test
    fun `id match still rejected when display-name differs from tvg-id`() {
        // 复核新接受“显示名 == tvg-id”那档，不能把原来拦错台的
        // 口子撕开：显示名是别的台名、id 碰巧对上时仍拒绝；这里
        // id 还是大写，顺带锁死大小写不敏感的查表没放宽复核
        val epgList = EpgList(listOf(liveEpg("湖南卫视备", "HNWS2")))
        val iptv = Iptv(name = "海南卫视", channelName = "海南卫视", tvgId = "hnws2")

        assertNull(epgList.epgFor(iptv))
        assertNull(epgList.currentProgrammes(iptv))
    }

    @Test
    fun `id match rejected when display-name is another channel's tvg-id`() {
        // 壳 846 轮姊妹检查：节目单显示名本身就是个 tvg-id
        // （cctv1），但它是另一个台的 id、不是当前这台的
        // （cctv5）：复核新接受的“显示名 == tvg-id”那档只认当
        // 前这台的 tvg-id，别的台的 id 不能把节目单贴过来。
        // 显示名是台名时拒绝的那档（上一条用例）盖不住这条——
        // 显示名长得像 id 时，错写成“只要显示名像 id 就认”也会
        // 把这台贴错
        val epgList = EpgList(listOf(liveEpg("cctv1", "cctv5")))
        val iptv = Iptv(name = "CCTV-1 综合", channelName = "CCTV-1 综合", tvgId = "cctv5")

        assertNull(epgList.epgFor(iptv))
        assertNull(epgList.currentProgrammes(iptv))
    }

    @Test
    fun `id match with unrelated names is rejected`() {
        // 上游把海南卫视的 id 写成了湖南卫视备的 id（hnws2）：只按 id 认会
        // 把湖南卫视备的节目单贴到海南卫视上；名字对不上就宁可不贴
        val epgList = EpgList(listOf(liveEpg("湖南卫视备", "hnws2")))
        val iptv = Iptv(name = "海南卫视", channelName = "海南卫视", tvgId = "hnws2")

        assertNull(epgList.epgFor(iptv))
        assertNull(epgList.currentProgrammes(iptv))
    }

    @Test
    fun `id match with only digits differing is rejected`() {
        // 节目单里 "CCTV-4K 超高清"（cctv4k）和 "CCTV-8K 超高清"（cctv8k）
        // 去掉数字后都变成 "cctvk超高清"：只按去数字后的名字复核会把 4K 的
        // 节目单贴到 8K 上；数字串 4 对 8 对不上就宁可不贴
        val epgList = EpgList(listOf(liveEpg("CCTV-4K 超高清", "cctv8k")))
        val iptv = Iptv(name = "CCTV8K超高清", channelName = "CCTV8K超高清", tvgId = "cctv8k")

        assertNull(epgList.epgFor(iptv))
        assertNull(epgList.currentProgrammes(iptv))
    }

    @Test
    fun `returns null when channel has no tvg-id and name does not match`() {
        val epgList = EpgList(listOf(liveEpg("CCTV-1 综合", "cctv1")))
        val iptv = Iptv(name = "凤凰中文", channelName = "凤凰中文", tvgId = "")

        assertNull(epgList.epgFor(iptv))
    }

    @Test
    fun `entries without a usable id stay out of the id map`() {
        // byChannelId 注释：没 id 的条目不进表。只断言 epgFor 找不到盖不
        // 住这条——epgFor 对空 tvgId 本来就直接回 null；直接断言表里
        // 没有 "" 这个键，守卫被删时这里会失败。空串与只有空白的 id
        // 都不进：守卫是 isNotBlank，写成 isNotEmpty 时 " " 那条会溜进来
        val epgList = EpgList(
            listOf(
                liveEpg("CCTV-1 综合"),
                liveEpg("CCTV-2 综合", "   "),
            )
        )

        assertTrue(epgList.byChannelId.isEmpty())
        // 空 id 的节目单不是废数据：按名仍能查到
        val iptv = Iptv(name = "CCTV-1 综合", channelName = "CCTV-1 综合", tvgId = "")
        assertEquals("正在播", epgList.currentProgrammes(iptv)?.now?.title)
    }

    @Test
    fun `returns null for unknown tvg-id`() {
        val epgList = EpgList(listOf(liveEpg("CCTV-1 综合", "cctv1")))
        val iptv = Iptv(name = "CCTV综合", channelName = "CCTV综合", tvgId = "cctv99")

        assertNull(epgList.epgFor(iptv))
    }

    @Test
    fun `gap between programmes still shows the next one`() {
        // 节目空档（上一档播完、下一档还没开始）时，原先直接回 null，
        // 面板里“正在播放”和“稍后播放”都显示“无节目”；现在把最近
        // 的下一个节目带上，正在播放仍是空
        val now = System.currentTimeMillis()
        val epgList = EpgList(
            listOf(
                Epg(
                    channel = "CCTV-1 综合",
                    id = "cctv1",
                    programmes = EpgProgrammeList(
                        listOf(
                            EpgProgramme(
                                startAt = now - 7200_000,
                                endAt = now - 3600_000,
                                title = "上一档",
                            ),
                            EpgProgramme(
                                startAt = now + 3600_000,
                                endAt = now + 7200_000,
                                title = "下一档",
                            ),
                        )
                    ),
                )
            )
        )
        val iptv = Iptv(name = "CCTV综合", channelName = "CCTV综合", tvgId = "cctv1")

        val current = epgList.currentProgrammes(iptv)
        assertNull(current?.now)
        assertEquals("下一档", current?.next?.title)
    }

    @Test
    fun `before first programme of the day still shows the next one`() {
        val now = System.currentTimeMillis()
        val epgList = EpgList(
            listOf(
                Epg(
                    channel = "CCTV-1 综合",
                    id = "cctv1",
                    programmes = EpgProgrammeList(
                        listOf(
                            EpgProgramme(
                                startAt = now + 3600_000,
                                endAt = now + 7200_000,
                                title = "首档",
                            ),
                        )
                    ),
                )
            )
        )
        val iptv = Iptv(name = "CCTV综合", channelName = "CCTV综合", tvgId = "cctv1")

        val current = epgList.currentProgrammes(iptv)
        assertNull(current?.now)
        assertEquals("首档", current?.next?.title)
    }

    @Test
    fun `returns null when all programmes have ended`() {
        val now = System.currentTimeMillis()
        val epgList = EpgList(
            listOf(
                Epg(
                    channel = "CCTV-1 综合",
                    id = "cctv1",
                    programmes = EpgProgrammeList(
                        listOf(
                            EpgProgramme(
                                startAt = now - 7200_000,
                                endAt = now - 3600_000,
                                title = "已播完",
                            ),
                        )
                    ),
                )
            )
        )
        val iptv = Iptv(name = "CCTV综合", channelName = "CCTV综合", tvgId = "cctv1")

        assertNull(epgList.currentProgrammes(iptv))
    }

    @Test
    fun `live programme with nothing after has no next programme`() {
        // 只有一档正在播、后面没有下一档：nextAfterEnd 与 earliestFuture
        // 都取不到，next 应回 null——“稍后播放”那行显示“无节目”。
        // 之前所有单档正在播的用例只断言了 now，没断言 next；兜底
        // `?: earliestFuture` 被改掉时这里会失败
        val epgList = EpgList(listOf(liveEpg("CCTV-1 综合", "cctv1")))
        val iptv = Iptv(name = "CCTV综合", channelName = "CCTV综合", tvgId = "cctv1")

        val current = epgList.currentProgrammes(iptv)
        assertEquals("正在播", current?.now?.title)
        assertNull(current?.next)
    }

    @Test
    fun `next programme does not depend on list order`() {
        // 节目单顺序不保证按时间排：列表里先写晚的、后写早的，最近的
        // 下一个仍应是开始时间最早的那档，而不是列表里的第一档
        val now = System.currentTimeMillis()
        val epgList = EpgList(
            listOf(
                Epg(
                    channel = "CCTV-1 综合",
                    id = "cctv1",
                    programmes = EpgProgrammeList(
                        listOf(
                            EpgProgramme(
                                startAt = now + 7200_000,
                                endAt = now + 10800_000,
                                title = "晚一档",
                            ),
                            EpgProgramme(
                                startAt = now + 3600_000,
                                endAt = now + 7200_000,
                                title = "早一档",
                            ),
                        )
                    ),
                )
            )
        )
        val iptv = Iptv(name = "CCTV综合", channelName = "CCTV综合", tvgId = "cctv1")

        val current = epgList.currentProgrammes(iptv)
        assertNull(current?.now)
        assertEquals("早一档", current?.next?.title)
    }

    @Test
    fun `next programme after live one does not depend on list order`() {
        // 正在播那条分支之前拿列表里正在播的下一条当“稍后播放”：
        // 顺序一乱，下邻居可能是已播完的那档；现在按时间取，取开始
        // 时间在当前节目结束时刻之后、最早的那档
        val now = System.currentTimeMillis()
        val epgList = EpgList(
            listOf(
                Epg(
                    channel = "CCTV-1 综合",
                    id = "cctv1",
                    programmes = EpgProgrammeList(
                        listOf(
                            EpgProgramme(
                                startAt = now + 7200_000,
                                endAt = now + 10800_000,
                                title = "晚一档",
                            ),
                            EpgProgramme(
                                startAt = now - 3600_000,
                                endAt = now + 3600_000,
                                title = "正在播",
                            ),
                            EpgProgramme(
                                startAt = now - 7200_000,
                                endAt = now - 3600_000,
                                title = "已播完",
                            ),
                            EpgProgramme(
                                startAt = now + 3600_000,
                                endAt = now + 7200_000,
                                title = "下一档",
                            ),
                        )
                    ),
                )
            )
        )
        val iptv = Iptv(name = "CCTV综合", channelName = "CCTV综合", tvgId = "cctv1")

        val current = epgList.currentProgrammes(iptv)
        assertEquals("正在播", current?.now?.title)
        assertEquals("下一档", current?.next?.title)
    }

    @Test
    fun `next programme after live one still works when list is in order`() {
        // 顺序正常时行为不变：下邻居就是紧挨着播的那档
        val now = System.currentTimeMillis()
        val epgList = EpgList(
            listOf(
                Epg(
                    channel = "CCTV-1 综合",
                    id = "cctv1",
                    programmes = EpgProgrammeList(
                        listOf(
                            EpgProgramme(
                                startAt = now - 7200_000,
                                endAt = now - 3600_000,
                                title = "上一档",
                            ),
                            EpgProgramme(
                                startAt = now - 3600_000,
                                endAt = now + 3600_000,
                                title = "正在播",
                            ),
                            EpgProgramme(
                                startAt = now + 3600_000,
                                endAt = now + 7200_000,
                                title = "下一档",
                            ),
                        )
                    ),
                )
            )
        )
        val iptv = Iptv(name = "CCTV综合", channelName = "CCTV综合", tvgId = "cctv1")

        val current = epgList.currentProgrammes(iptv)
        assertEquals("正在播", current?.now?.title)
        assertEquals("下一档", current?.next?.title)
    }

    @Test
    fun `overlapping next programme is still shown when nothing starts after current ends`() {
        // 脏数据：后面那档和正在播的重叠了（开始时间在当前节目结束
        // 之前），按“开始在当前结束之后”筛不到，就退一步取还没开始
        // 的最早那档，别直接显示“无节目”
        val now = System.currentTimeMillis()
        val epgList = EpgList(
            listOf(
                Epg(
                    channel = "CCTV-1 综合",
                    id = "cctv1",
                    programmes = EpgProgrammeList(
                        listOf(
                            EpgProgramme(
                                startAt = now - 3600_000,
                                endAt = now + 3600_000,
                                title = "正在播",
                            ),
                            EpgProgramme(
                                startAt = now + 1800_000,
                                endAt = now + 5400_000,
                                title = "重叠档",
                            ),
                        )
                    ),
                )
            )
        )
        val iptv = Iptv(name = "CCTV综合", channelName = "CCTV综合", tvgId = "cctv1")

        val current = epgList.currentProgrammes(iptv)
        assertEquals("正在播", current?.now?.title)
        assertEquals("重叠档", current?.next?.title)
    }

    @Test
    fun `duplicate channel names keep the first entry`() {
        // 同名频道（两个源都叫一个名）：按名查留第一次出现的，跟原来
        // firstOrNull 取到的那条一致；putIfAbsent 换成 put 会反悔
        val now = System.currentTimeMillis()
        val epgList = EpgList(
            listOf(
                liveEpg("CCTV-1 综合", "cctv1").copy(
                    programmes = EpgProgrammeList(
                        listOf(EpgProgramme(startAt = now - 1800_000, endAt = now + 1800_000, title = "第一份"))
                    )
                ),
                liveEpg("CCTV-1 综合", "cctv1b").copy(
                    programmes = EpgProgrammeList(
                        listOf(EpgProgramme(startAt = now - 1800_000, endAt = now + 1800_000, title = "第二份"))
                    )
                ),
            )
        )
        val iptv = Iptv(name = "CCTV-1 综合", channelName = "CCTV-1 综合", tvgId = "cctv1")

        assertEquals("第一份", epgList.currentProgrammes(iptv)?.now?.title)
    }

    @Test
    fun `duplicate channel ids keep the first entry`() {
        // 同 id 的两条节目单：按 id 查也留第一次出现的；名字复核走
        // 第一份的频道名（tvg-name 写法不同时才走到 id 这条路）
        val now = System.currentTimeMillis()
        val epgList = EpgList(
            listOf(
                liveEpg("CCTV-1 综合", "cctv1").copy(
                    programmes = EpgProgrammeList(
                        listOf(EpgProgramme(startAt = now - 1800_000, endAt = now + 1800_000, title = "第一份"))
                    )
                ),
                liveEpg("CCTV-1 综合", "cctv1").copy(
                    programmes = EpgProgrammeList(
                        listOf(EpgProgramme(startAt = now - 1800_000, endAt = now + 1800_000, title = "第二份"))
                    )
                ),
            )
        )
        val iptv = Iptv(name = "CCTV综合", channelName = "CCTV综合", tvgId = "cctv1")

        assertEquals("第一份", epgList.currentProgrammes(iptv)?.now?.title)
    }

    @Test
    fun `duplicate channel ids differing only by case keep the first entry`() {
        // 910d613 把 id 表的键统一存小写：同一台在两个源里 id 大小写
        // 不同（主源 cctv1、备用源 CCTV1），小写后键撞车；putIfAbsent
        // 仍留第一次出现的，跟按名那份一致。键没小写时两条都进表、
        // 查小写 id 只对上第二条；putIfAbsent 写成 put 时第一份被
        // 第二份盖掉——两种回退这里都会失败
        val now = System.currentTimeMillis()
        val epgList = EpgList(
            listOf(
                liveEpg("CCTV-1 综合", "CCTV1").copy(
                    programmes = EpgProgrammeList(
                        listOf(EpgProgramme(startAt = now - 1800_000, endAt = now + 1800_000, title = "第一份"))
                    )
                ),
                liveEpg("CCTV-1 综合", "cctv1").copy(
                    programmes = EpgProgrammeList(
                        listOf(EpgProgramme(startAt = now - 1800_000, endAt = now + 1800_000, title = "第二份"))
                    )
                ),
            )
        )

        assertEquals(1, epgList.byChannelId.size)
        val iptv = Iptv(name = "CCTV综合", channelName = "CCTV综合", tvgId = "cctv1")
        assertEquals("第一份", epgList.currentProgrammes(iptv)?.now?.title)
    }

    @Test
    fun `name spelling check ignores digits spaces dash and plus`() {
        assertTrue(isSameEpgChannelName("CCTV综合", "CCTV-1 综合"))
        assertTrue(isSameEpgChannelName("CCTV体育赛事", "CCTV-5+ 体育赛事"))
        assertTrue(isSameEpgChannelName("CCTV8K超高清", "CCTV-8K 超高清"))
        assertTrue(isSameEpgChannelName("湖南卫视", "湖南卫视"))
        assertTrue(isSameEpgChannelName("凤凰中文", "鳳凰衛視中文台"))
        assertTrue(isSameEpgChannelName("凤凰资讯", "鳳凰衛視資訊台"))
        assertTrue(isSameEpgChannelName("BBC 新闻", "BBC News"))
        assertFalse(isSameEpgChannelName("凤凰资讯", "鳳凰衛視中文台"))
        assertFalse(isSameEpgChannelName("海南卫视", "湖南卫视备"))
        assertFalse(isSameEpgChannelName("CCTV综合", "CCTV财经"))
        assertFalse(isSameEpgChannelName("1", "2"))
        // 只差数字的台：4K 和 8K 去数字后名字一模一样，数字串对不上就不能算同一个台
        assertFalse(isSameEpgChannelName("CCTV8K超高清", "CCTV-4K 超高清"))
    }

    @Test
    fun `name spelling check ignores letter case`() {
        // 注释里写了“先把大小写去掉再比”，但已有用例只覆盖了数字、
        // 空白、“-”“+”，大小写那档一次也没断言过：源里小写写的
        // 台名（“cctv综合”）对节目单里大写的“CCTV-1 综合”，归一
        // 化要先转小写才对得上；转小写写漏时这里会失败
        assertTrue(isSameEpgChannelName("cctv综合", "CCTV-1 综合"))
        assertTrue(isSameEpgChannelName("cctv-8k 超高清", "CCTV-8K 超高清"))
        // 大小写不同、但本来就不是一个台：还是不能算对上
        assertFalse(isSameEpgChannelName("cctv综合", "CCTV财经"))
    }
}
