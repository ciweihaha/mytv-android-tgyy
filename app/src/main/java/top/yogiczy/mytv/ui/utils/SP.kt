package top.yogiczy.mytv.ui.utils

import android.content.Context
import android.content.SharedPreferences
import top.yogiczy.mytv.data.entities.decodeRecentChannels
import top.yogiczy.mytv.data.entities.encodeRecentChannels
import top.yogiczy.mytv.data.utils.Constants
import top.yogiczy.mytv.utils.StoredValue
import top.yogiczy.mytv.utils.nextEnum
import top.yogiczy.mytv.utils.storedEnumFromValue

/**
 * 播放器加载超时的旧默认迁移：15 秒是旧默认档，迁移只做一次——
 * 没迁移过时把存着的 15 秒换成新默认 30 秒；迁移过之后用户主动
 * 选的 15 秒原样保留。原先每次读都把 15 秒换成 30 秒，设置里
 * 选到 15 秒也永远生效不了（界面显示 15 秒、播放器用 30 秒，
 * 重开设置又变回 30 秒）。顶层函数方便单元测试直接调用。
 */
internal fun migratedVideoPlayerLoadTimeout(storedMs: Long, migrationDone: Boolean): Long =
    if (!migrationDone && storedMs == 15_000L) Constants.VIDEO_PLAYER_LOAD_TIMEOUT else storedMs

/**
 * 域名迁移（2026-12-15）：旧域名 ciweihaha.win 已过期，已存的直播源/
 * 节目单地址若在旧域名下，读出时改写到新域名 ciweihaha.dpdns.org，
 * 子域名与路径不变；用户自己的其他地址原样返回。顶层函数方便单测。
 *
 * 只改主机名部分：原先整串 replace 会把路径/参数里出现的
 * ".ciweihaha.win" 也改掉，还会把 ciweihaha.win.evil.com 这类
 * 仿冒主机改成 ciweihaha.dpdns.org.evil.com（仍是别人的站，
 * 却看着像自家的）。主机名恰为旧域名或其子域名才改。
 */
internal fun migrateLegacyDomain(url: String): String {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd < 0) return url
    val authorityStart = schemeEnd + 3
    val authorityEnd = url.indexOfAny(charArrayOf('/', '?', '#'), authorityStart)
        .let { if (it < 0) url.length else it }
    // authority 里可能有 userinfo@ 与 :端口，主机名在 @ 之后、: 之前
    val hostStart = url.lastIndexOf('@', authorityEnd - 1)
        .let { if (it >= authorityStart) it + 1 else authorityStart }
    val hostEnd = url.indexOf(':', hostStart)
        .let { if (it in hostStart until authorityEnd) it else authorityEnd }
    val newHost = migrateLegacyHost(url.substring(hostStart, hostEnd))
    if (newHost == url.substring(hostStart, hostEnd)) return url
    return url.substring(0, hostStart) + newHost + url.substring(hostEnd)
}

/** 裸主机名版迁移（可播域名记忆里存的就是裸主机名）。 */
internal fun migrateLegacyHost(host: String): String {
    val lower = host.lowercase()
    return when {
        lower == "ciweihaha.win" -> "ciweihaha.dpdns.org"
        lower.endsWith(".ciweihaha.win") ->
            lower.removeSuffix(".ciweihaha.win") + ".ciweihaha.dpdns.org"
        else -> host
    }
}

/**
 * 应用配置存储
 */
object SP {
    private const val SP_NAME = "mytv"
    private const val SP_MODE = Context.MODE_PRIVATE
    private lateinit var sp: SharedPreferences

    fun getInstance(context: Context): SharedPreferences =
        context.getSharedPreferences(SP_NAME, SP_MODE)

    fun init(context: Context) {
        sp = getInstance(context)
    }

    enum class KEY {
        /** ==================== 应用 ==================== */
        /** 开机自启 */
        APP_BOOT_LAUNCH,

        /** 应用上一次启动时间（毫秒）：开机重试拉起时判断这次开机后起来过没有 */
        APP_LAST_LAUNCH_AT,

        /** 上一次最新版本 */
        APP_LAST_LATEST_VERSION,

        /** 设备显示类型 */
        APP_DEVICE_DISPLAY_TYPE,

        /** ==================== 调式 ==================== */
        /** 显示fps */
        DEBUG_SHOW_FPS,

        /** 播放器详细信息 */
        DEBUG_SHOW_VIDEO_PLAYER_METADATA,

        /** ==================== 直播源 ==================== */
        /** 上一次直播源序号 */
        IPTV_LAST_IPTV_IDX,

        /** 换台反转 */
        IPTV_CHANNEL_CHANGE_FLIP,

        /** 直播源精简 */
        IPTV_SOURCE_SIMPLIFY,

        /** 直播源url */
        IPTV_SOURCE_URL,

        /** 直播源缓存时间（毫秒） */
        IPTV_SOURCE_CACHE_TIME,

        /** 直播源可播放host列表 */
        IPTV_PLAYABLE_HOST_LIST,

        /** 直播源历史列表 */
        IPTV_SOURCE_URL_HISTORY_LIST,

        /** 是否启用数字选台 */
        IPTV_CHANNEL_NO_SELECT_ENABLE,

        /** 是否启用直播源频道收藏 */
        IPTV_CHANNEL_FAVORITE_ENABLE,

        /** 显示直播源频道收藏列表 */
        IPTV_CHANNEL_FAVORITE_LIST_VISIBLE,

        /** 直播源频道收藏列表 */
        IPTV_CHANNEL_FAVORITE_LIST,

        /** 最近观看的频道名列表（最近看过的在最前面） */
        IPTV_RECENT_CHANNEL_LIST,

        /** ==================== 节目单 ==================== */
        /** 启用节目单 */
        EPG_ENABLE,

        /** 节目单 xml url */
        EPG_XML_URL,

        /** 节目单刷新时间阈值（小时） */
        EPG_REFRESH_TIME_THRESHOLD,

        /** 节目单历史列表 */
        EPG_XML_URL_HISTORY_LIST,

        /** ==================== 界面 ==================== */
        /** 显示节目进度 */
        UI_SHOW_EPG_PROGRAMME_PROGRESS,

        /** 使用经典选台界面 */
        UI_USE_CLASSIC_PANEL_SCREEN,

        /** 界面密度缩放比例 */
        UI_DENSITY_SCALE_RATIO,

        /** 界面字体缩放比例 */
        UI_FONT_SCALE_RATIO,

        /** 时间显示模式 */
        UI_TIME_SHOW_MODE,

        /** 画中画模式 */
        UI_PIP_MODE,

        /** ==================== 更新 ==================== */
        /** 更新强提醒（弹窗形式） */
        UPDATE_FORCE_REMIND,

        /** ==================== 播放器 ==================== */
        /** 播放器 自定义ua */
        VIDEO_PLAYER_USER_AGENT,

        /** 播放器 加载超时 */
        VIDEO_PLAYER_LOAD_TIMEOUT,

        /** 播放器 加载超时旧默认是否已迁移 */
        VIDEO_PLAYER_LOAD_TIMEOUT_MIGRATED,

        /** 播放器 画面比例 */
        VIDEO_PLAYER_ASPECT_RATIO,
    }

    /** ==================== 应用 ==================== */
    /** 开机自启（默认开：装好不用再进设置翻开关，不想自启再去关） */
    var appBootLaunch: Boolean
        get() = sp.getBoolean(KEY.APP_BOOT_LAUNCH.name, true)
        set(value) = sp.edit().putBoolean(KEY.APP_BOOT_LAUNCH.name, value).apply()

    /** 应用上一次启动时间（毫秒），默认 0 表示从未记录 */
    var appLastLaunchAt: Long
        get() = sp.getLong(KEY.APP_LAST_LAUNCH_AT.name, 0)
        set(value) = sp.edit().putLong(KEY.APP_LAST_LAUNCH_AT.name, value).apply()

    /** 上一次最新版本 */
    var appLastLatestVersion: String
        get() = sp.getString(KEY.APP_LAST_LATEST_VERSION.name, "") ?: ""
        set(value) = sp.edit().putString(KEY.APP_LAST_LATEST_VERSION.name, value).apply()

    /** 设备显示类型 */
    var appDeviceDisplayType: AppDeviceDisplayType
        get() = AppDeviceDisplayType.fromValue(sp.getInt(KEY.APP_DEVICE_DISPLAY_TYPE.name, 0))
        set(value) = sp.edit().putInt(KEY.APP_DEVICE_DISPLAY_TYPE.name, value.value).apply()

    /** ==================== 调式 ==================== */
    /** 显示fps */
    var debugShowFps: Boolean
        get() = sp.getBoolean(KEY.DEBUG_SHOW_FPS.name, false)
        set(value) = sp.edit().putBoolean(KEY.DEBUG_SHOW_FPS.name, value).apply()

    /** 播放器详细信息 */
    var debugShowVideoPlayerMetadata: Boolean
        get() = sp.getBoolean(KEY.DEBUG_SHOW_VIDEO_PLAYER_METADATA.name, false)
        set(value) = sp.edit().putBoolean(KEY.DEBUG_SHOW_VIDEO_PLAYER_METADATA.name, value).apply()

    /** ==================== 直播源 ==================== */
    /** 上一次直播源序号 */
    var iptvLastIptvIdx: Int
        get() = sp.getInt(KEY.IPTV_LAST_IPTV_IDX.name, 0)
        set(value) = sp.edit().putInt(KEY.IPTV_LAST_IPTV_IDX.name, value).apply()

    /** 换台反转 */
    var iptvChannelChangeFlip: Boolean
        get() = sp.getBoolean(KEY.IPTV_CHANNEL_CHANGE_FLIP.name, false)
        set(value) = sp.edit().putBoolean(KEY.IPTV_CHANNEL_CHANGE_FLIP.name, value).apply()

    /** 直播源精简 */
    var iptvSourceSimplify: Boolean
        get() = sp.getBoolean(KEY.IPTV_SOURCE_SIMPLIFY.name, false)
        set(value) = sp.edit().putBoolean(KEY.IPTV_SOURCE_SIMPLIFY.name, value).apply()

    /** 直播源 url */
    var iptvSourceUrl: String
        get() = migrateLegacyDomain(
            (sp.getString(KEY.IPTV_SOURCE_URL.name, "")
                ?: "").ifBlank { Constants.IPTV_SOURCE_URL }
        )
        set(value) = sp.edit().putString(KEY.IPTV_SOURCE_URL.name, value).apply()

    /** 直播源缓存时间（毫秒） */
    var iptvSourceCacheTime: Long
        get() = sp.getLong(KEY.IPTV_SOURCE_CACHE_TIME.name, Constants.IPTV_SOURCE_CACHE_TIME)
        set(value) = sp.edit().putLong(KEY.IPTV_SOURCE_CACHE_TIME.name, value).apply()

    /** 直播源可播放host列表（旧域名条目读出时一并迁移，否则永远对不上新地址） */
    var iptvPlayableHostList: Set<String>
        get() = (sp.getStringSet(KEY.IPTV_PLAYABLE_HOST_LIST.name, emptySet()) ?: emptySet())
            .map(::migrateLegacyHost).toSet()
        set(value) = sp.edit().putStringSet(KEY.IPTV_PLAYABLE_HOST_LIST.name, value).apply()

    /** 直播源历史列表（旧域名条目读出时一并迁移，选历史不会再选到死地址） */
    var iptvSourceUrlHistoryList: Set<String>
        get() = (sp.getStringSet(KEY.IPTV_SOURCE_URL_HISTORY_LIST.name, emptySet()) ?: emptySet())
            .map(::migrateLegacyDomain).toSet()
        set(value) = sp.edit().putStringSet(KEY.IPTV_SOURCE_URL_HISTORY_LIST.name, value).apply()

    /** 是否启用数字选台 */
    var iptvChannelNoSelectEnable: Boolean
        get() = sp.getBoolean(KEY.IPTV_CHANNEL_NO_SELECT_ENABLE.name, true)
        set(value) = sp.edit().putBoolean(KEY.IPTV_CHANNEL_NO_SELECT_ENABLE.name, value).apply()

    /** 是否启用直播源频道收藏 */
    var iptvChannelFavoriteEnable: Boolean
        get() = sp.getBoolean(KEY.IPTV_CHANNEL_FAVORITE_ENABLE.name, true)
        set(value) = sp.edit().putBoolean(KEY.IPTV_CHANNEL_FAVORITE_ENABLE.name, value).apply()

    /** 显示直播源频道收藏列表 */
    var iptvChannelFavoriteListVisible: Boolean
        get() = sp.getBoolean(KEY.IPTV_CHANNEL_FAVORITE_LIST_VISIBLE.name, false)
        set(value) = sp.edit().putBoolean(KEY.IPTV_CHANNEL_FAVORITE_LIST_VISIBLE.name, value)
            .apply()

    /** 直播源频道收藏列表 */
    var iptvChannelFavoriteList: Set<String>
        get() = sp.getStringSet(KEY.IPTV_CHANNEL_FAVORITE_LIST.name, emptySet()) ?: emptySet()
        set(value) = sp.edit().putStringSet(KEY.IPTV_CHANNEL_FAVORITE_LIST.name, value).apply()

    /**
     * 最近观看的频道名列表（最近看过的在最前面，最多 10 个）：
     * StringSet 不保序，顺序就是最近列表的价值，用单个字符串存，
     * 编解码见 data.entities.RecentChannels；老版本没这个键时读空列表
     */
    var iptvRecentChannelList: List<String>
        get() = decodeRecentChannels(sp.getString(KEY.IPTV_RECENT_CHANNEL_LIST.name, ""))
        set(value) = sp.edit()
            .putString(KEY.IPTV_RECENT_CHANNEL_LIST.name, encodeRecentChannels(value)).apply()

    /** ==================== 节目单 ==================== */
    /** 启用节目单 */
    var epgEnable: Boolean
        get() = sp.getBoolean(KEY.EPG_ENABLE.name, true)
        set(value) = sp.edit().putBoolean(KEY.EPG_ENABLE.name, value).apply()

    /** 节目单 xml url */
    var epgXmlUrl: String
        get() = migrateLegacyDomain((sp.getString(KEY.EPG_XML_URL.name, "") ?: "").ifBlank { Constants.EPG_XML_URL })
        set(value) = sp.edit().putString(KEY.EPG_XML_URL.name, value).apply()

    /** 节目单刷新时间阈值（小时） */
    var epgRefreshTimeThreshold: Int
        get() = sp.getInt(KEY.EPG_REFRESH_TIME_THRESHOLD.name, Constants.EPG_REFRESH_TIME_THRESHOLD)
        set(value) = sp.edit().putInt(KEY.EPG_REFRESH_TIME_THRESHOLD.name, value).apply()

    /** 节目单历史列表（旧域名条目读出时一并迁移） */
    var epgXmlUrlHistoryList: Set<String>
        get() = (sp.getStringSet(KEY.EPG_XML_URL_HISTORY_LIST.name, emptySet()) ?: emptySet())
            .map(::migrateLegacyDomain).toSet()
        set(value) = sp.edit().putStringSet(KEY.EPG_XML_URL_HISTORY_LIST.name, value).apply()

    /** ==================== 界面 ==================== */
    /** 显示节目进度 */
    var uiShowEpgProgrammeProgress: Boolean
        get() = sp.getBoolean(KEY.UI_SHOW_EPG_PROGRAMME_PROGRESS.name, true)
        set(value) = sp.edit().putBoolean(KEY.UI_SHOW_EPG_PROGRAMME_PROGRESS.name, value).apply()

    /** 使用经典选台界面 */
    var uiUseClassicPanelScreen: Boolean
        get() = sp.getBoolean(KEY.UI_USE_CLASSIC_PANEL_SCREEN.name, false)
        set(value) = sp.edit().putBoolean(KEY.UI_USE_CLASSIC_PANEL_SCREEN.name, value).apply()

    /** 界面密度缩放比例 */
    var uiDensityScaleRatio: Float
        get() = sp.getFloat(KEY.UI_DENSITY_SCALE_RATIO.name, 1f)
        set(value) = sp.edit().putFloat(KEY.UI_DENSITY_SCALE_RATIO.name, value).apply()

    /** 界面字体缩放比例 */
    var uiFontScaleRatio: Float
        get() = sp.getFloat(KEY.UI_FONT_SCALE_RATIO.name, 1f)
        set(value) = sp.edit().putFloat(KEY.UI_FONT_SCALE_RATIO.name, value).apply()

    /** 时间显示模式 */
    var uiTimeShowMode: UiTimeShowMode
        get() = UiTimeShowMode.fromValue(sp.getInt(KEY.UI_TIME_SHOW_MODE.name, 0))
        set(value) = sp.edit().putInt(KEY.UI_TIME_SHOW_MODE.name, value.value).apply()

    /** 画中画模式 */
    var uiPipMode: Boolean
        get() = sp.getBoolean(KEY.UI_PIP_MODE.name, false)
        set(value) = sp.edit().putBoolean(KEY.UI_PIP_MODE.name, value).apply()

    /** ==================== 更新 ==================== */
    /** 更新强提醒（弹窗形式） */
    var updateForceRemind: Boolean
        get() = sp.getBoolean(KEY.UPDATE_FORCE_REMIND.name, false)
        set(value) = sp.edit().putBoolean(KEY.UPDATE_FORCE_REMIND.name, value).apply()

    /** ==================== 播放器 ==================== */
    /** 播放器 自定义ua */
    var videoPlayerUserAgent: String
        get() = (sp.getString(KEY.VIDEO_PLAYER_USER_AGENT.name, "") ?: "").ifBlank {
            Constants.VIDEO_PLAYER_USER_AGENT
        }
        set(value) = sp.edit().putString(KEY.VIDEO_PLAYER_USER_AGENT.name, value).apply()

    /**
     * 播放器 加载超时：v2.2.36 起默认 30 秒（原 15 秒）。旧默认的
     * 迁移只做一次（见 migratedVideoPlayerLoadTimeout）：没迁移过
     * 时存着的 15 秒换成 30 秒并记下已迁移；之后用户主动选的
     * 15 秒原样保留，不再被每次读取换掉。
     */
    var videoPlayerLoadTimeout: Long
        get() {
            val stored = sp.getLong(
                KEY.VIDEO_PLAYER_LOAD_TIMEOUT.name,
                Constants.VIDEO_PLAYER_LOAD_TIMEOUT,
            )
            if (sp.getBoolean(KEY.VIDEO_PLAYER_LOAD_TIMEOUT_MIGRATED.name, false)) {
                return stored
            }
            val migrated = migratedVideoPlayerLoadTimeout(stored, migrationDone = false)
            sp.edit()
                .putLong(KEY.VIDEO_PLAYER_LOAD_TIMEOUT.name, migrated)
                .putBoolean(KEY.VIDEO_PLAYER_LOAD_TIMEOUT_MIGRATED.name, true)
                .apply()
            return migrated
        }
        set(value) = sp.edit()
            .putLong(KEY.VIDEO_PLAYER_LOAD_TIMEOUT.name, value)
            .putBoolean(KEY.VIDEO_PLAYER_LOAD_TIMEOUT_MIGRATED.name, true)
            .apply()

    /** 播放器 画面比例 */
    var videoPlayerAspectRatio: VideoPlayerAspectRatio
        get() = VideoPlayerAspectRatio.fromValue(
            sp.getInt(KEY.VIDEO_PLAYER_ASPECT_RATIO.name, VideoPlayerAspectRatio.ORIGINAL.value)
        )
        set(value) = sp.edit().putInt(KEY.VIDEO_PLAYER_ASPECT_RATIO.name, value.value).apply()

    /**
     * 时间显示模式：短名字（隐藏 / 常显 / 整点 / 半点）原来只在设置页
     * “界面”里写了一份 when，点一下换下一档又在旁边按 entries 下标
     * 现算——和画面比例第 165 轮之前一个毛病。名字和下一档都挂在
     * 模式自己身上，设置页只调它；以后加一档或改名只改这一处。
     * 循环顺序就是声明顺序：隐藏→常显→整点→半点→隐藏。
     * 下面那份长的说明（不显示时间 / 总是显示时间 / 整点前后几秒…）
     * 带动态秒数、字不一样，仍留在设置页不动。
     */
    enum class UiTimeShowMode(override val value: Int, val label: String) : StoredValue {
        /** 隐藏 */
        HIDDEN(0, "隐藏"),

        /** 常显 */
        ALWAYS(1, "常显"),

        /** 整点 */
        EVERY_HOUR(2, "整点"),

        /** 半点 */
        HALF_HOUR(3, "半点");

        /** 下一档：按声明顺序循环，到头回第一档（共用的 nextEnum） */
        fun next(): UiTimeShowMode = nextEnum()

        companion object {
            fun fromValue(value: Int): UiTimeShowMode {
                // 未知值回落到 HIDDEN：与存储默认值（0）一致；
                // 原先回落到 ALWAYS，脏数据会让时钟常驻屏幕
                return storedEnumFromValue(value, HIDDEN)
            }
        }
    }

    /**
     * 设备显示类型：中文名原来只在设置页“应用”里写了一份 when（TV / Pad /
     * 手机），和时间显示、画面比例两个档位之前一个毛病——档位自己的名字
     * 散在界面里，以后加一种设备或改名容易只改一处、两边走样。现在名字
     * 挂在档位自己身上，设置页只管取它；切换功能仍是关着的（点按只提示
     * “暂未开放”），这里不动它。存盘值和声明顺序一字没动，老数据读出来
     * 还是同一档。
     */
    enum class AppDeviceDisplayType(override val value: Int, val label: String) : StoredValue {
        /** tv端 */
        LEANBACK(0, "TV"),

        /** 手机端 */
        MOBILE(1, "手机"),

        /** 平板端 */
        PAD(2, "Pad");

        companion object {
            fun fromValue(value: Int): AppDeviceDisplayType =
                storedEnumFromValue(value, LEANBACK)
        }
    }

    /**
     * 画面比例：中文名和“下一档”原来在快捷面板和设置页各写了一份——
     * 两处 when 的分支一字不差，循环顺序也各写一遍（快捷面板写死
     * when、设置页按 entries 下标算），以后加一档或改名容易只改一处、
     * 两边走样。名字和下一档都挂在档位自己身上，两处只调它。
     * 循环顺序就是声明顺序：原始→16:9→4:3→自动拉伸→原始。
     */
    enum class VideoPlayerAspectRatio(override val value: Int, val label: String) : StoredValue {
        /** 原始 */
        ORIGINAL(0, "原始"),

        /** 16:9 */
        SIXTEEN_NINE(1, "16:9"),

        /** 4:3 */
        FOUR_THREE(2, "4:3"),

        /** 自动拉伸 */
        AUTO(3, "自动拉伸");

        /** 下一档：按声明顺序循环，到头回第一档（共用的 nextEnum） */
        fun next(): VideoPlayerAspectRatio = nextEnum()

        companion object {
            fun fromValue(value: Int): VideoPlayerAspectRatio =
                storedEnumFromValue(value, ORIGINAL)
        }
    }
}