package top.yogiczy.mytv.data.utils

/**
 * 域名迁移（2026-12-15）：旧域名 ciweihaha.win 已过期，已存的直播源/
 * 节目单地址若在旧域名下，读出时改写到新域名 ciweihaha.dpdns.org，
 * 子域名与路径不变；用户自己的其他地址原样返回。顶层函数方便单测。
 * 原先放在 ui.utils.SP 里，缓存的直播源内容里频道播放地址也要迁移
 * （见 IptvRepository），data 层不能反过来依赖 ui 层，挪到这里共用。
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
