package top.yogiczy.mytv.data.utils

/**
 * 常量
 */
object Constants {
    /**
     * 应用 标题
     */
    const val APP_TITLE = "我的电视"

    /**
     * 应用 代码仓库
     */
    const val APP_REPO = "https://github.com/ciweihaha/mytv-android-tgyy"

    /**
     * IPTV源地址（2026-12-28：vod 子域名断开后默认源改走 workers.dev，
     * 不依赖 dpdns 子域名；天光无点播功能，直播列表走 iptv-live 的
     * workers.dev 地址，点播 okys-agg 地址见 TV/Orion 两端。
     * 拉取失败自动切备源，见 IptvRepository.fetchWithFallback）
     */
    const val IPTV_SOURCE_URL = "https://iptv-live.208526382.workers.dev/live.m3u"

    /** IPTV备源地址：主源拉取失败/内容无效时自动切换（原默认，实测可用） */
    const val IPTV_SOURCE_URL_BACKUP = "https://live.ciweihaha.dpdns.org/live.m3u"

    /** 点播配置主/备（记录用：本 App 无点播入口，与 TV/Orion 同口径） */
    const val VOD_CONFIG_URL = "https://okys-agg.208526382.workers.dev/vod.json"
    const val VOD_CONFIG_URL_BACKUP = "https://live.ciweihaha.dpdns.org/vod.json"

    /**
     * IPTV源缓存时间（毫秒）
     */
    const val IPTV_SOURCE_CACHE_TIME = 1000 * 60 * 60 * 24L // 24小时

    /**
     * 节目单XML地址
     */
    const val EPG_XML_URL = "https://ysp.ciweihaha.dpdns.org/epg.xml"

    /**
     * 备用节目单XML地址：主源拉取失败、或数据过期（解析后没有正在播
     * 的节目）时兜底。fanmingming 的 e.xml 覆盖 CCTV/卫视多天节目，
     * 2026-11-15 实测 5.8MB、133 台、今天 4,546 条
     */
    const val EPG_XML_URL_BACKUP = "https://live.fanmingming.com/e.xml"

    /**
     * 节目单刷新时间阈值（小时）
     */
    const val EPG_REFRESH_TIME_THRESHOLD = 2 // 不到2点不刷新

    /**
     * Git最新版本信息：查本 fork 的 releases。上游最新 release 还是
     * 2024 年的 tv2.2.7，比本 fork 的已发版本还旧，查上游的话应用内更新
     * 永远报无更新，本 fork 发的新版一个也推不到电视上；上游万一
     * 再发新版，还会把缺了本 fork 改动的包当更新推给用户
     */
    const val GIT_RELEASE_LATEST_URL =
        "https://api.github.com/repos/ciweihaha/mytv-android-tgyy/releases/latest"

    /**
     * GitHub加速代理地址：国内网络直连 GitHub 很慢甚至打不开，安装包
     * 下载先走这个代理，失败再回落 GitHub 直链（见 UpdateViewModel）。
     * 原先用 mirror.ghproxy.com，2026-11-19 已确认不通、本轮再测仍
     * 连不上（curl 直接 000）；ghfast.top 是已知的国内快镜像（云电脑
     * 在用），2026-11-24 实测可下到与 Release 完全一致的安装包
     * （大小与 SHA-256 均对得上），改走它
     */
    const val GITHUB_PROXY = "https://ghfast.top/"

    /**
     * HTTP请求重试次数
     */
    const val HTTP_RETRY_COUNT = 10L

    /**
     * HTTP请求重试间隔时间（毫秒）
     */
    const val HTTP_RETRY_INTERVAL = 3000L

    /**
     * 播放器 userAgent：默认用浏览器 UA，不能含 ExoPlayer——
     * 凤凰三个台（fh/fhzx、fh/fhzixun、fh/fhhk）走腾讯云函数中转到
     * fengshows 的 FLV 流：上游会拦截 UA 里含 ExoPlayer 的请求，
     * 改发一个 HTML 下载页（share.fengshows.com/download.html），
     * 播放器拿到的就不是 FLV 而是 HTML，解封装失败、三个台都播不了；
     * 浏览器/Dalvik UA 则正常拿到 FLV 流（实测）。用户在设置里改过
     * 的 UA 不受影响，这里只是没改过时的默认值。
     */
    const val VIDEO_PLAYER_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 11; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    /**
     * 日志历史最大保留条数
     */
    const val LOG_HISTORY_MAX_SIZE = 50

    /**
     * 播放器加载超时：加载看门狗、断流（位置冻住）计时、HTTP 连接/读取
     * 超时共用。SCF 中继现取票据 + 列表 + 分片实测 2–6 秒、慢时 9 秒多，
     * 15 秒档下单次慢请求 + 几次抖动就撞线、误报 LOAD_TIMEOUT/CUTOFF
     * 触发重连；30 秒档给慢中继留足余量，仍能在一个窗口内发现真死源
     * （看门狗续命总上限 3 倍 = 90 秒）。已存的旧值 15 秒由 SP 读取时
     * 迁移到新默认（见 SP.videoPlayerLoadTimeout）。
     */
    const val VIDEO_PLAYER_LOAD_TIMEOUT = 1000L * 30 // 30秒

    /**
     * 界面 超时未操作自动关闭界面
     */
    const val UI_SCREEN_AUTO_CLOSE_DELAY = 1000L * 15 // 15秒

    /**
     * 界面 时间显示前后范围
     */
    const val UI_TIME_SHOW_RANGE = 1000L * 30 // 前后30秒

    /**
     * 界面 临时面板界面显示时间
     */
    const val UI_TEMP_PANEL_SCREEN_SHOW_DURATION = 1500L // 1.5秒
}