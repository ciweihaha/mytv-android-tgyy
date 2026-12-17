package top.yogiczy.mytv.utils

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import okhttp3.ResponseBody

/**
 * 封顶读取：节目单、直播源缓存这类数据来自远程服务器或可被外部
 * 写坏的缓存文件，原先 readBytes()/readText() 无上限整份读进内存，
 * 一个超大响应（或 gzip 解压后膨胀）就能把低内存盒子撑到 OOM，
 * 而且失败方式是整进程被杀、不是可恢复的加载失败。封顶后超限
 * 抛 IOException，走各调用方原有的失败/旧缓存兜底路。
 */
fun InputStream.readBytesLimited(maxBytes: Long): ByteArray {
    require(maxBytes >= 0) { "maxBytes 不能为负" }
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0L
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        total += count
        if (total > maxBytes) throw IOException("数据超过上限 $maxBytes 字节")
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

fun File.readTextLimited(maxBytes: Long): String {
    // 先看文件长度：明显超限时连读都不读；长度与实际读取之间
    // 文件仍可能变大，所以读取本身再封一次顶
    if (length() > maxBytes) throw IOException("文件超过上限 $maxBytes 字节")
    return inputStream().use { it.readBytesLimited(maxBytes).toString(Charsets.UTF_8) }
}

/** 封顶读响应体文本：字符集按 Content-Type，与 body.string() 一致 */
fun ResponseBody.readTextLimited(maxBytes: Long): String =
    byteStream().use { it.readBytesLimited(maxBytes).toString(contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8) }
