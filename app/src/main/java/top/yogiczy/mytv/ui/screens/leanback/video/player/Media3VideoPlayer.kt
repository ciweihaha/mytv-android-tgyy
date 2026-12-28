package top.yogiczy.mytv.ui.screens.leanback.video.player

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.util.EventLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import top.yogiczy.mytv.BuildConfig
import top.yogiczy.mytv.data.utils.sharedHttpClient
import top.yogiczy.mytv.ui.utils.SP
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import androidx.media3.common.PlaybackException as Media3PlaybackException

/**
 * 只用于媒体播放的信任全部证书管理器。
 * 部分用户配置的直播源使用自签/过期证书，播放器必须能播；但它只作用于播放器自己的
 * OkHttp 客户端，不再像以前那样替换进程全局的 HttpsURLConnection 默认值
 * （以前的 UnsafeTrustManager 会让进程内所有 HTTPS 连接都跳过证书校验）。
 */
@SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
private object TrustAllCertsManager : X509TrustManager {
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
        // 信任全部证书（仅限媒体播放）
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        // 信任全部证书（仅限媒体播放）
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/**
 * Media3 的 Format 用 NO_VALUE（-1）表示未知：直接进 Metadata 会在调试
 * 信息里显示成 "-1.0" 帧率、"-1" 声道数、"-1 Hz" 采样率、"-1x-1" 分辨
 * 率。归一到 Metadata 的默认值 0（0 即未知，与未收到元数据时一致）。
 * 顶层函数方便单元测试直接调用。
 */
internal fun Int.noValueToZero(): Int = if (this == Format.NO_VALUE) 0 else this

internal fun Float.noValueToZero(): Float = if (this == Format.NO_VALUE.toFloat()) 0f else this

/**
 * Media3 Format 转界面元数据（视频那路）：原来是 metadataListener 回调里
 * 内联的 copy，单测够不着；抽到顶层方便单元测试直接调用，行为逐字不变。
 * Format 里未知值是 NO_VALUE(-1)，经 noValueToZero 归一到 0（0 即未知，
 * 与未收到元数据时一致）；没 colorInfo 时颜色写空串。
 * 现有元数据传进来时只覆盖视频这 6 个字段，音频、解码器原样保留（copy）；
 * 颜色是例外——没 colorInfo 时会被写成空串，因为 copy 里颜色字段是无条件
 * 覆盖的。
 * 顶层函数方便单元测试直接调用。
 */
internal fun Format.toVideoMetadata(
    metadata: LeanbackVideoPlayer.Metadata = LeanbackVideoPlayer.Metadata(),
): LeanbackVideoPlayer.Metadata = metadata.copy(
    videoMimeType = sampleMimeType ?: "",
    videoWidth = width.noValueToZero(),
    videoHeight = height.noValueToZero(),
    videoColor = colorInfo?.toLogString() ?: "",
    // 比特率目前仍从 tag 里取，有的返回空，后续需要实时计算；
    // 帧率已在 1 秒采样循环里用实测渲染帧数补（tag 缺失时）
    videoFrameRate = frameRate.noValueToZero(),
    videoBitrate = bitrate.noValueToZero(),
)

/**
 * Media3 Format 转界面元数据（音频那路）：同上，只覆盖音频 3 个字段，
 * 视频、解码器原样保留。
 * 顶层函数方便单元测试直接调用。
 */
internal fun Format.toAudioMetadata(
    metadata: LeanbackVideoPlayer.Metadata = LeanbackVideoPlayer.Metadata(),
): LeanbackVideoPlayer.Metadata = metadata.copy(
    audioMimeType = sampleMimeType ?: "",
    audioChannels = channelCount.noValueToZero(),
    audioSampleRate = sampleRate.noValueToZero(),
)

/**
 * 播完/回到空闲时位置轮询该不该停：READY 时起的 1 秒轮询只在播放
 * 中才有意义——流一播完（STATE_ENDED，如有限时长的源）位置就
 * 再也不会变，轮询每秒空转、还一直占着协程；回到空闲（STATE_IDLE）
 * 时同理。原先只在 prepare/release/再次 READY 时才停，播完不切
 * 台就一直空转到下次切台。BUFFERING/READY 不停：缓冲时位置
 * 轮询还要继续盯断流。
 * 顶层函数方便单元测试直接调用。
 */
internal fun shouldStopPositionPolling(playbackState: Int): Boolean =
    playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE

/**
 * 恢复播放时位置轮询该不该重起：暂停（退后台）时轮询已停（见
 * pause），回前台 play() 时只有已 READY 才重起——BUFFERING/IDLE/
 * ENDED 时还没播起来或已播完，重起只是空转；之后真播起来 READY
 * 回调会自己起轮询。原先 pause 根本不停轮询：暂停后 playbackState
 * 仍是 READY，1 秒轮询在后台无限空转（每秒报位置、算帧率），
 * app 退后台几天就空转几天。
 * 顶层函数方便单元测试直接调用。
 */
internal fun shouldResumePositionPolling(playbackState: Int): Boolean =
    playbackState == Player.STATE_READY

/**
 * 位置轮询里帧率的实测补值：tag 没给帧率（0）时用 1 秒内渲染的帧数
 * 补；卡顿时帧数为 0 就留着旧值，别把帧率清成 0；tag 给了帧率就
 * 不动。顶层函数方便单元测试直接调用，行为逐字不变。
 */
internal fun supplementFrameRate(currentFrameRate: Float, framesInWindow: Int): Float =
    if (currentFrameRate == 0f && framesInWindow > 0) framesInWindow.toFloat() else currentFrameRate

/**
 * 容器解析失败后下一个要试的类型：按 HLS、普通、RTSP 的顺序，
 * 三种都试过返回 null，上层上报错误走换线。
 * 顶层函数方便单元测试直接调用。
 */
internal fun nextUntriedContentType(attempts: Map<Int, Boolean>): Int? = when {
    attempts[C.CONTENT_TYPE_HLS] != true -> C.CONTENT_TYPE_HLS
    attempts[C.CONTENT_TYPE_OTHER] != true -> C.CONTENT_TYPE_OTHER
    attempts[C.CONTENT_TYPE_RTSP] != true -> C.CONTENT_TYPE_RTSP
    else -> null
}

/**
 * 直播流播完该不该在同一条线路上再试一次：60 秒窗口内累计
 * 的播完还没到上限就再试，超过上限就按断流报、走换线/报错。
 * 窗口外的旧记录先清掉——播稳一阵子后偶尔一次源抖不该和几小时前
 * 的记录叠加计数，否则播得越久越容易被一次小抖动判死刑；窗口内
 * 连着断才说明这条线现在就是死的。
 * 凤凰 FLV 每条连接几秒就关：单次播完直接报 CUTOFF 会让
 * 只有一条线路的台立刻冻住；先重拉几次（每次都是 SCF 现取新票据
 * 的新连接），扛住偶发断流，超限才报。
 * v2.2.29 之前只认“就绪 10 秒内播完”：播稳超 10 秒才断的落回原有
 * 断流计时（15 秒等一次、3 次就报），v2.2.28 平板实测 72 秒照样报
 * CUTOFF——上限提到 100 次也没用，瓶颈在那条慢路。直播流没有
 * “播完”这一说，播多久断了都是源死了：现在不分 10 秒内外，直播
 * 流播完一律走这条快路重拉（1–3 秒退避、上限 100 次）。
 * 上限 100 次不是拍脑袋：实测凤凰每条连接只活 2–3 秒、加 1–3 秒
 * 退避，60 秒窗口里稳态就有约 20 次；20 次正好卡在稳态上、65 秒
 * 就烧完上限、照样报 CUTOFF（v2.2.27 平板实测：64 秒还在播，72 秒
 * 已报）。100 次是稳态的 5 倍余量，正常抖动永远碰不到，只防
 * 0.6 秒内连断这种真死源。真正死掉的源不用怕上限太高：播不起来
 * 根本到不了就绪，播完这支不触发，30 秒加载超时那路会先报；
 * 上限只管“播几秒又断”这种半死不活的线。
 * 顶层函数方便单元测试直接调用，写法照搬断流计数 nextCutoffStreak。
 */
internal fun nextPrematureEndRetry(
    previous: List<Long>,
    now: Long,
    windowMs: Long,
    maxRetries: Int,
): Pair<List<Long>, Boolean> = nextWindowedRetry(previous, now, windowMs, maxRetries)

/**
 * 窗口内重试计数（过早播完、瞬时网络错、直播位置落后共用）：把本次
 * 失败计入、清掉窗口外的旧记录，窗口内累计超过上限就放弃。计数
 * 只按时间窗口衰减、READY 不清零——原先瞬时网络错与位置落后的计数
 * 每次 READY 就清零，一条播几秒就报错、重试又播几秒的半死线路
 * 永远攒不到上限，永不换线、永不自动重调，画面几秒一冻无限循环；
 * 凤凰过早播完早就是窗口计数（见 nextPrematureEndRetry），这两路
 * 跟上。播稳超过窗口后偶尔一次抖动，旧记录已滑出窗口、重新数，
 * 不会被判死刑。顶层函数方便单元测试直接调用。
 */
internal fun nextWindowedRetry(
    previous: List<Long>,
    now: Long,
    windowMs: Long,
    maxRetries: Int,
): Pair<List<Long>, Boolean> {
    val kept = previous.filter { now - it <= windowMs } + now
    return kept to (kept.size > maxRetries)
}

/**
 * 过早播完第几次重拉前等多久：第 1、2 次 1 秒，第 3、4 次 2 秒，
 * 第 5 次起 3 秒封顶。不共用 retryDelayMs 那档（1/2/3/5/8 秒）：
 * 过早播完是“播起来了、连接被源站掐了”，不是上游一时抖动——
 * 等 8 秒不会让下一条连接活得更久，只会让“正在重连”占掉大半
 * 时间；重拉本身就是新连接，等 1–3 秒够了。调用处先把本次过早
 * 播完计入再算，入参就是第几次重试；纯算式，抽出来方便单元测试
 * 锁死档位。
 */
internal fun prematureEndRetryDelayMs(retryNumber: Int): Long = when {
    retryNumber <= 0 -> 0L
    retryNumber <= 2 -> 1000L
    retryNumber <= 4 -> 2000L
    else -> 3000L
}

/**
 * 瞬时网络错：拉列表或分片时 HTTP 回了错误状态（上游一抖回 503、
 * 票据过期那一下回 403）、连接失败或超时。ExoPlayer 内部已重试
 * 过几次才上报，但直接判死刑会让只有一条线路的台永久卡死；
 * 同 BEHIND_LIVE_WINDOW 的模式，在同一条线路上再试几次。
 * 顶层函数方便单元测试直接调用。
 */
internal fun isTransientIoError(errorCode: Int): Boolean =
    errorCode == Media3PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
        errorCode == Media3PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        errorCode == Media3PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT

/**
 * 瞬时网络错该不该在同一条线路上再试一次：是瞬时网络错、且计数
 * 窗口内已经试过的次数还没到上限。retriesInWindow 是窗口内已重试
 * 次数（调用方先按 nextWindowedRetry 的窗口口径清掉旧记录再数），
 * 不是这条线路一生试过的总次数——播稳超过窗口后计数自然归零。
 * 顶层函数方便单元测试直接调用。
 */
internal fun shouldRetryTransientIoError(errorCode: Int, retriesInWindow: Int): Boolean =
    isTransientIoError(errorCode) && retriesInWindow < LeanbackMedia3VideoPlayer.MAX_IO_ERROR_RETRIES

/**
 * 第几次延迟重试前等多久：第 1 次 1 秒、第 2 次 2 秒、第 3 次 3 秒、
 * 第 4 次 5 秒、第 5 次 8 秒（斐波那契式递增，总等待约 19 秒）。
 * 上游票据轮换的毛刺经常超过 6 秒，旧的 3 次（1/2/3 秒）会在毛刺
 * 里全部烧完；拉长到 5 次、窗口约 19 秒才能扛住更长的轮换。
 * 瞬时网络错和直播位置落后两条延迟重试共用这一档位表。
 * 调用处先把重试计数加一再算，入参就是第几次重试；等多久是纯算式，
 * 抽出来方便单元测试直接调用、锁死档位，免得以后改了倍数或先加后算
 * 的顺序、重试节奏悄悄变了没人知道。
 */
internal fun retryDelayMs(retryNumber: Int): Long = when {
    retryNumber <= 0 -> 0L
    retryNumber == 1 -> 1000L
    retryNumber == 2 -> 2000L
    retryNumber == 3 -> 3000L
    retryNumber == 4 -> 5000L
    else -> 8000L
}

/**
 * 直播位置落后该不该在同一条线路上再试一次：是 BEHIND_LIVE_WINDOW、
 * 且计数窗口内已经试过的次数还没到上限（MAX_BEHIND_LIVE_WINDOW_RETRIES = 5，
 * 最多重试 5 次，与瞬时网络错同档）。调用处先判后加，入参是“窗口内
 * 已重试次数”。顶层函数方便单元测试直接调用，锁死上限；同款写法见
 * 瞬时网络错那支。
 */
internal fun shouldRetryBehindLiveWindow(errorCode: Int, retriesInWindow: Int): Boolean =
    errorCode == Media3PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
        retriesInWindow < LeanbackMedia3VideoPlayer.MAX_BEHIND_LIVE_WINDOW_RETRIES

@OptIn(UnstableApi::class)
class LeanbackMedia3VideoPlayer(
    private val context: Context,
    private val coroutineScope: CoroutineScope,
) : LeanbackVideoPlayer(coroutineScope) {
    private val videoPlayer = ExoPlayer.Builder(
        context,
        DefaultRenderersFactory(context).setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
    ).setLoadControl(
        // 直播缓冲：min 8 秒 / max 60 秒 / 开播 2 秒 / 重缓冲 4 秒。
        // 原先 min/max 沿用 ExoPlayer 默认 50 秒，min 50 秒已超过
        // HLS 清单窗口（6 分片约 36–48 秒），播放器总想拉满窗口外、
        // 贴近直播边缘易重缓冲；min 降到 8 秒不再追窗口外的旧分片，
        // max 60 秒留足后台攒缓冲的上限。开播攒 2 秒、重缓冲攒
        // 4 秒就续播：直播流实时到（凤凰约 1Mbps），门槛太高等于
        // 冻住等攒够，4 秒比原 3 秒多一点抗抖又不至于冻太久。
        DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                MIN_BUFFER_MS,
                MAX_BUFFER_MS,
                BUFFER_FOR_PLAYBACK_MS,
                BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            )
            .build()
    ).build().apply {
        playWhenReady = true
    }

    private val contentTypeAttempts = mutableMapOf<Int, Boolean>()
    private var updatePositionJob: Job? = null

    /**
     * 实测帧率：VideoFrameMetadataListener 每渲染一帧回调一次，1 秒
     * 采样一次就是实测帧率；tag 里没给帧率时（0）用它补。回调在播放
     * 线程、采样在协程里，各一侧读写，用 AtomicInteger
     */
    private val renderedFrameCount = AtomicInteger(0)

    /**
     * 直播位置落后重试计数（时间戳列表，60 秒窗口）：BEHIND_LIVE_WINDOW
     * 原先无条件 seek + prepare 死循环——过期不再更新的 HLS 列表会永远
     * 缓冲在同一条线路上，既不显示错误也不切下一条线路；窗口内超过
     * 上限就上报错误走正常换线流程。READY 不清零（见 nextWindowedRetry）：
     * 播几秒又落后的半死线路靠 READY 清零永远攒不到上限
     */
    private var behindLiveWindowRetryTimestamps: List<Long> = emptyList()

    /**
     * 瞬时网络错重试计数（时间戳列表，60 秒窗口）：与 BEHIND_LIVE_WINDOW
     * 同模式——窗口内最多重试 5 次，READY 不清零、只按窗口衰减（见
     * nextWindowedRetry）；超限上报原始错误走正常换线流程。切台/换线
     * （公开 prepare）与释放时清零
     */
    private var ioErrorRetryTimestamps: List<Long> = emptyList()

    /**
     * 就绪时是不是直播流（时长未知）：直播流播完的判断用。每次
     * prepare 清零，就绪时才记
     */
    private var readyAsLive: Boolean = false

    /**
     * 直播流播完重试计数（时间戳列表）：直播流播完先不报
     * 断流，在同一条线路上重拉（见 nextPrematureEndRetry）；60 秒
     * 窗口内累计 100 次还稳不住才报 CUTOFF。切台/换线/释放时清零，
     * 新台的新一轮失败重新数；READY 不清零——凤凰那种每条连接
     * 2–5 秒就断的源，每次重拉都会就绪，清零等于无限重试
     */
    private var prematureEndTimestamps: List<Long> = emptyList()

    /**
     * 延迟重试任务：瞬时网络错与直播位置落后共用。出错后不等就立刻重拉，
     * 几次会在几毫秒内烧完——上游故障（分片签名刚过期、CDN 抖动、SCF 换票、
     * 列表过期）一般持续一两秒，立刻重拉撞上的还是同一个故障。改成可取消的
     * 协程任务，按重试次数递增等待（第 1 次 1 秒、第 2 次 2 秒、第 3 次 3 秒、
     * 第 4 次 5 秒、第 5 次 8 秒）再重拉，给上游留出恢复时间；切台/播稳/
     * 释放时取消，避免旧任务在新台上误触发。同一时刻最多一个延迟重试在
     * 排队：报错只发生在空闲态，新一轮 prepare 会先取消旧任务
     */
    private var delayedRetryJob: Job? = null

    companion object {
        const val MAX_BEHIND_LIVE_WINDOW_RETRIES = 5
        const val MAX_IO_ERROR_RETRIES = 5

        /**
         * 瞬时网络错/直播位置落后重试的计数窗口：60 秒内的失败才累计，
         * 窗口外的旧记录清掉（见 nextWindowedRetry）；与过早播完同窗口。
         * 播稳超过一分钟后偶尔一次抖动重新数，不和旧记录叠加判死刑
         */
        const val ERROR_RETRY_WINDOW_MS = 60_000L

        /**
         * 直播流播完在同一条线路上最多重拉几次：100 次（见
         * nextPrematureEndRetry）。凤凰每条连接只活 2–3 秒、加 1–3 秒
         * 退避，60 秒窗口里稳态就有约 20 次；20 次正好卡在稳态上，
         * 65 秒就烧完、照样报 CUTOFF（v2.2.27 平板实测：64 秒还在播，
         * 72 秒已报）。100 次是稳态的 5 倍余量，正常抖动永远碰不到，
         * 只防 0.6 秒内连断这种真死源
         */
        const val MAX_PREMATURE_END_RETRIES = 100

        /**
         * 过早播完重试的计数窗口：60 秒内的过早播完才累计，窗口外
         * 的旧记录清掉（见 nextPrematureEndRetry）；播稳一阵子后
         * 偶尔一次源抖不和旧记录叠加，免得播得越久越容易被判死刑
         */
        const val PREMATURE_END_RETRY_WINDOW_MS = 60_000L

        /**
         * 最小缓冲：8 秒。原先沿用 ExoPlayer 默认 50 秒，已超过 HLS
         * 清单窗口（6 分片约 36–48 秒），播放器总想拉满窗口外、贴近
         * 直播边缘易重缓冲；8 秒够抗取票/网络抖动，又不追旧分片。
         */
        const val MIN_BUFFER_MS = 8_000

        /**
         * 最大缓冲：60 秒。后台能攒到的上限，给长时连播留余量；
         * 实际攒多少受清单窗口限制，不会因此贴直播边缘。
         */
        const val MAX_BUFFER_MS = 60_000

        /**
         * 开播前要攒的缓冲：2 秒。直播流是实时到的，攒 5 秒要等约 4 秒
         * 才开播；2 秒够起播，起播后 min 缓冲在后台继续攒。
         */
        const val BUFFER_FOR_PLAYBACK_MS = 2_000

        /**
         * 重缓冲后要攒的缓冲：4 秒。凤凰这类约 1Mbps 的实时流，攒
         * 10 秒等于冻住约 8 秒才续播；4 秒比原 3 秒多一点抗抖，
         * 冻住时间仍可控。HLS 按整段加载（一段 6–11 秒），攒 4 秒
         * 不超过等第一段到货，不吃亏。真正的缓冲余量靠 min/max
         * 缓冲（8/60 秒）续播后在后台继续攒，不是靠续播门槛。
         */
        const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 4_000

        /**
         * P7：SSLContext 只建一次：首次建时 SSLContext.init 配全新
         * SecureRandom 可能在低端 SoC 上因熵池阻塞，拖慢首台起播；
         * 单例后切台/重建数据源工厂都不再重建。OkHttpClient 仍按设置变化重建。
         */
        private val sharedSslContext: SSLContext by lazy {
            SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(TrustAllCertsManager), SecureRandom())
            }
        }
    }

    /**
     * 数据源工厂缓存：原先每次 prepare（每次切台）都新建 SSLContext +
     * OkHttpClient + DefaultDataSource.Factory；按（加载超时，UA）缓存，
     * 设置改了才重建，切台直接复用
     */
    private var cachedDataSourceFactory: DataSource.Factory? = null
    private var cachedDataSourceFactoryKey: Pair<Long, String>? = null

    private fun getDataSourceFactory(): DataSource.Factory {
        val key = SP.videoPlayerLoadTimeout to SP.videoPlayerUserAgent
        val cached = cachedDataSourceFactory
        if (cached != null && cachedDataSourceFactoryKey == key) return cached
        // 直接返回新建的工厂并顺手缓存：原先先赋值再 `!!` 取回，
        // 全仓唯一的非空断言，后续改这里的条件一不小心就会 NPE，
        // 让编译器直接保证非空
        cachedDataSourceFactoryKey = key
        return DefaultDataSource.Factory(context, createHttpDataSourceFactory())
            .also { cachedDataSourceFactory = it }
    }

    /**
     * 播放器专用的 OkHttp 客户端（随数据源工厂一起建）：预取用同一个
     * 客户端，连接池复用，换台时 TCP/TLS 已是热的；首次 prepare 前还
     * 没建出来时回落到共用客户端。
     */
    private var playerHttpClient: OkHttpClient? = null

    /**
     * 已预取过的列表地址：换台时相邻台的地址不变就不再重复拉；
     * 上限 64 条，满了清空重记，避免无限增长
     */
    private val prefetchedPlaylistUrls = mutableSetOf<String>()

    /**
     * 预取相邻台的 HLS 列表（P2）：当前台播稳后提前拉，换台时少一次
     * DNS + TCP + TLS + 请求往返。只拉 master 列表（几 KB），不拉分片；
     * 只认 .m3u8 地址，其他类型不预取。用播放器自己的 OkHttp 客户端，
     * 连接池与真正播放复用；失败时允许下次再试。
     */
    override fun prefetchPlaylist(url: String) {
        if (!url.contains(".m3u8", ignoreCase = true)) return
        synchronized(prefetchedPlaylistUrls) {
            if (!prefetchedPlaylistUrls.add(url)) return
            if (prefetchedPlaylistUrls.size > 64) prefetchedPlaylistUrls.clear()
        }
        coroutineScope.launch(Dispatchers.IO) {
            try {
                val client = playerHttpClient ?: sharedHttpClient
                client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    // 只预热连接，不取 body 内容；close 即丢弃
                    response.body?.close()
                }
            } catch (_: Exception) {
                // 预取失败不影响播放：换台时正常拉取；允许下次再试
                synchronized(prefetchedPlaylistUrls) { prefetchedPlaylistUrls.remove(url) }
            }
        }
    }

    /**
     * 播放器专用的 HTTP 数据源工厂：用独立的 OkHttp 客户端拉流，证书校验只对播放流量放行。
     * 超时、User-Agent 与原 DefaultHttpDataSource 配置保持一致；
     * OkHttp 默认跟随重定向（含跨协议），与原 setAllowCrossProtocolRedirects(true) 等效。
     */
    @OptIn(UnstableApi::class)
    private fun createHttpDataSourceFactory(): DataSource.Factory {
        val okHttpClient = OkHttpClient.Builder()
            .sslSocketFactory(sharedSslContext.socketFactory, TrustAllCertsManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(SP.videoPlayerLoadTimeout, TimeUnit.MILLISECONDS)
            .readTimeout(SP.videoPlayerLoadTimeout, TimeUnit.MILLISECONDS)
            .build()
            .also { playerHttpClient = it }
        return OkHttpDataSource.Factory(okHttpClient).apply {
            setUserAgent(SP.videoPlayerUserAgent)
        }
    }

    @OptIn(UnstableApi::class)
    private fun prepare(uri: Uri, contentType: Int? = null) {
        val dataSourceFactory = getDataSourceFactory()

        // 新一轮准备：直播标志清零，等这次就绪再记；否则上一条台的
        // 标志会留到这条台上，播完误判
        readyAsLive = false

        val mediaItem = MediaItem.fromUri(uri)

        // 源类型只推断一次：原先 when 里算一次、记尝试表时又算一次，
        // 同一个地址两次推断结果必然相同
        val resolvedContentType = contentType ?: Util.inferContentType(uri)
        val mediaSource = when (resolvedContentType) {
            C.CONTENT_TYPE_HLS -> {
                HlsMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            }

            C.CONTENT_TYPE_RTSP -> {
                RtspMediaSource.Factory().createMediaSource(mediaItem)
            }

            C.CONTENT_TYPE_OTHER -> {
                ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            }

            else -> {
                // 不支持的容器类型：先停掉上一条流再报错。原先只报错
                // 不停播放器，上一台继续播、界面显示报错屏，旧流的
                // 回调还会记到新台头上
                stopCurrentStream()
                triggerError(
                    PlaybackException.UNSUPPORTED_TYPE.copy(
                        errorCodeName = "${PlaybackException.UNSUPPORTED_TYPE.message}_$resolvedContentType"
                    )
                )
                null
            }
        }

        if (mediaSource != null) {
            contentTypeAttempts[resolvedContentType] = true
            lastResolvedContentType = resolvedContentType
            videoPlayer.setMediaSource(mediaSource)
            videoPlayer.prepare()
            triggerPrepared()
        }
        updatePositionJob?.cancel()
        updatePositionJob = null
    }

    /**
     * 重连时用全新媒体源重备：同一条线路重试不能只调
     * videoPlayer.prepare()——它复用旧媒体源，旧列表里的分片签名
     * 已过期（SCF 中继的票据几分钟就失效，分片 403/404），重试几次
     * 都还是同一个错、白白烧掉 5 次预算、屏幕上“正在重连…”闪个不停。
     * 按当前地址新建一个媒体源（prepare(uri) 会重新拉一次列表拿新
     * 票据、并重启加载超时 watchdog），再播。当前地址拿不到时回退到
     * 旧做法（同源重备），不让重连直接断掉。调用方在退避等待后调，
     * 不在这里等。
     */
    // 当前媒体源实际用的容器类型：地址推断错、靠回退试出来的类型
    // 也记在这里。重连重备时带上它——原先 reprepareFresh 重新按
    // 地址推断，又回到最初推断错的类型，尝试表里两种都已标记，
    // 最终报不支持、把本来能播的线弄死。切台/换线（公开 prepare）
    // 时清掉、重新推断
    private var lastResolvedContentType: Int? = null

    /** 停掉当前流并清媒体源、取消排队中的延迟重试（见基类 stop） */
    private fun stopCurrentStream() {
        delayedRetryJob?.cancel()
        delayedRetryJob = null
        triggerReconnecting(false)
        videoPlayer.stop()
        videoPlayer.clearMediaItems()
    }

    override fun stop() {
        super.stop()
        stopCurrentStream()
    }

    private fun reprepareFresh() {
        val uri = videoPlayer.currentMediaItem?.localConfiguration?.uri
        if (uri != null) {
            prepare(uri, lastResolvedContentType)
        } else {
            videoPlayer.seekToDefaultPosition()
            videoPlayer.prepare()
            triggerPrepared()
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            triggerResolution(videoSize.width, videoSize.height)
        }

        override fun onPlayerError(ex: Media3PlaybackException) {
            // 如果是直播加载位置错误，先带等待重试几次；一直落后说明该线路的
            // 列表已过期不再更新，继续重试只是无限缓冲，交给上层换线。
            // 重试带递增等待：原先立即 seek + prepare 连试，列表过期时
            // 几毫秒内就烧完上限、直接报 BEHIND_LIVE_WINDOW；列表跳变
            // （票据轮换那一下）一般一两秒就恢复，等一等再重拉才有意义
            if (ex.errorCode == Media3PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                // 窗口计数：先把本次失败计入 60 秒窗口（旧记录滑出），
                // 窗口内累计没超过上限（5 次）才再试一次；超过才上报
                // 原始错误走换线。READY 不清零，播几秒又落后的半死
                // 线路也能攒满上限（见 nextWindowedRetry）
                val (streak, giveUp) = nextWindowedRetry(
                    behindLiveWindowRetryTimestamps,
                    SystemClock.elapsedRealtime(),
                    ERROR_RETRY_WINDOW_MS,
                    MAX_BEHIND_LIVE_WINDOW_RETRIES,
                )
                behindLiveWindowRetryTimestamps = streak
                if (!giveUp && shouldRetryBehindLiveWindow(ex.errorCode, streak.size - 1)) {
                    // 内部重试只显示缓冲、不弹“正在重连…”：中继变慢时
                    // 这类重试很频繁，弹重连会让用户觉得一直在断线；
                    // 只有上层自动重调（重拉新链接）才显示“正在重连…”
                    triggerBuffering(true)
                    // 排队前先取消旧看门狗：退避等待里它还在跑，剩下的
                    // 时间比退避短就先报一个假 LOAD_TIMEOUT（超时 5 秒时
                    // 第 5 次 8 秒退避必撞）；重试开火后 triggerPrepared()
                    // 会重新挂，这里取消不会漏掉超时判断
                    cancelLoadTimeout()
                    delayedRetryJob?.cancel()
                    delayedRetryJob = coroutineScope.launch {
                        delay(retryDelayMs(streak.size))
                        // 全新媒体源重备（见 reprepareFresh）：旧列表已过期，
                        // 同源重备拉到的还是过期分片；新源重新拉列表拿新票据。
                        // prepare(uri) 里已重启加载超时 watchdog，不再另调。
                        // 退后台期间到点不重备：记下回前台再开火（见基类 runRetryUnlessPaused）
                        runRetryUnlessPaused { reprepareFresh() }
                    }
                } else {
                    behindLiveWindowRetryTimestamps = emptyList()
                    triggerReconnecting(false)
                    triggerError(
                        PlaybackException(ex.errorCodeName, ex.errorCode)
                    )
                }
            }
            // 瞬时网络错（2004/2001/2002）：上游抖动、票据过期瞬间或
            // 连接超时，同一条线路再拉一次列表能拿到新票据；直接判死
            // 刑会让只有一条线路的台永久卡死。重试 5 次还不行再上报
            // 原始错误走正常换线流程。重试带递增等待：上游故障是时间
            // 型的，立刻重拉撞上的还是同一个故障，几次会在几毫秒内烧
            // 完；第 1 次等 1 秒、第 2 次等 2 秒、第 3 次等 3 秒、第 4 次
            // 等 5 秒、第 5 次等 8 秒再重拉，给上游恢复时间
            else if (isTransientIoError(ex.errorCode)) {
                // 窗口计数同位置落后那路：READY 不清零，播几秒就报错的
                // 半死线路在 60 秒窗口内攒满 5 次就上报换线，不再无限
                // 几秒一冻（见 nextWindowedRetry）
                val (streak, giveUp) = nextWindowedRetry(
                    ioErrorRetryTimestamps,
                    SystemClock.elapsedRealtime(),
                    ERROR_RETRY_WINDOW_MS,
                    MAX_IO_ERROR_RETRIES,
                )
                ioErrorRetryTimestamps = streak
                if (!giveUp && shouldRetryTransientIoError(ex.errorCode, streak.size - 1)) {
                    // 同位置落后那路：内部重试只显示缓冲、不弹“正在重连…”
                    triggerBuffering(true)
                    // 排队前先取消旧看门狗：同直播位置落后那路，退避等待
                    // 里旧看门狗先到了会报假 LOAD_TIMEOUT；重试开火后
                    // triggerPrepared() 会重新挂
                    cancelLoadTimeout()
                    delayedRetryJob?.cancel()
                    delayedRetryJob = coroutineScope.launch {
                        delay(retryDelayMs(streak.size))
                        // 全新媒体源重备（见 reprepareFresh）：403/404 是票据
                        // 过期，旧源重备拉到的还是过期分片；新源重新拉列表
                        // 拿新票据。prepare(uri) 里已重启加载超时 watchdog。
                        // 退后台期间到点不重备：记下回前台再开火（见基类 runRetryUnlessPaused）
                        runRetryUnlessPaused { reprepareFresh() }
                    }
                } else {
                    ioErrorRetryTimestamps = emptyList()
                    triggerReconnecting(false)
                    triggerError(
                        PlaybackException(ex.errorCodeName, ex.errorCode)
                    )
                }
            }
            // 当解析容器不支持时，尝试使用其他解析容器
            else if (ex.errorCode == Media3PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) {
                val uri = videoPlayer.currentMediaItem?.localConfiguration?.uri
                val nextType = nextUntriedContentType(contentTypeAttempts)
                if (uri != null && nextType != null) {
                    prepare(uri, nextType)
                } else {
                    // 地址拿不到（报错时媒体源已被换掉），或三种容器都试过：
                    // 别悄悄吞掉，上报错误走正常换线，否则界面一直黑屏、
                    // 也不切下一条线路
                    triggerError(PlaybackException.UNSUPPORTED_TYPE)
                }
            } else {
                triggerError(
                    PlaybackException(ex.errorCodeName, ex.errorCode)
                )
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_BUFFERING) {
                triggerError(null)
                triggerBuffering(true)
            } else if (playbackState == Player.STATE_READY) {
                // 播起来了：挂起的延迟重试任务取消（已播稳就不需要它了），
                // 重连提示清掉。位置落后/瞬时网络错的窗口计数不清零——
                // 播几秒就报错的半死线路每次重试都会 READY，清零等于
                // 无限重试、永不换线；计数只按 60 秒窗口衰减，播稳超过
                // 窗口后自然重新数（见 nextWindowedRetry）
                // 记是不是直播流：直播流播完的判断用
                // （时长未知即直播流；点播有总时长，不报）
                readyAsLive = videoPlayer.duration == C.TIME_UNSET
                delayedRetryJob?.cancel()
                delayedRetryJob = null
                triggerReconnecting(false)
                triggerReady()

                startPositionPolling()
            }

            // 直播流播完：源站断了流（如凤凰 FLV 每条连接几秒就关），
            // 不是正常播完——直播流没有“播完”这一说，播多久断了都
            // 是源死了。先在同一条线路上重拉（每次都是 SCF 现取新票据
            // 的新连接，带 1/1/2/2/3 秒短退避，界面显示“正在重连…”），
            // 扛住偶发断流；60 秒窗口内累计 100 次还稳不住，才按断流
            // 报、走换线/报错流程。重拉前先取消旧流挂着的断流计时，
            // 否则它在退避等待里一到就重备同一条线，和延迟重试撞车。
            // v2.2.29 之前只认就绪 10 秒内播完，播稳超 10 秒的落回原有
            // 断流计时（15 秒等一次、3 次就报），v2.2.28 平板实测 72 秒
            // 照样报 CUTOFF——上限 100 次也没用，瓶颈在那条慢路；现在
            // 不分播了多久，直播流播完一律走这条快路。点播有总时长
            // （readyAsLive 为 false），正常播完根本不进这支
            if (playbackState == Player.STATE_ENDED && readyAsLive) {
                val nowMs = SystemClock.elapsedRealtime()
                val (streak, giveUp) = nextPrematureEndRetry(
                    prematureEndTimestamps,
                    nowMs,
                    PREMATURE_END_RETRY_WINDOW_MS,
                    MAX_PREMATURE_END_RETRIES,
                )
                prematureEndTimestamps = streak
                cancelCutoffTimeout()
                if (!giveUp) {
                    // 内部重拉只显示缓冲、不弹“正在重连…”：凤凰 FLV
                    // 每条连接几秒就断，重拉是常态；弹重连会让用户觉得
                    // 一直在断线。缓冲由播放器状态（BUFFERING/READY）
                    // 接管，重拉开火后会自动续上
                    triggerBuffering(true)
                    // 排队前取消旧看门狗：同延迟重试那两路——重试开火后
                    // triggerPrepared() 挂的新看门狗可能还在跑，退避等待
                    // 里它先到了会报假 LOAD_TIMEOUT；开火后会重新挂
                    cancelLoadTimeout()
                    delayedRetryJob?.cancel()
                    delayedRetryJob = coroutineScope.launch {
                        delay(prematureEndRetryDelayMs(streak.size))
                        // 全新媒体源重备（见 reprepareFresh）：每次都是 SCF
                        // 现取新票据的新连接；新源重新拉列表，旧源重备可
                        // 能复用已过期的票据。prepare(uri) 里已重启 watchdog。
                        // 退后台期间到点不重备：记下回前台再开火（见基类 runRetryUnlessPaused）
                        runRetryUnlessPaused { reprepareFresh() }
                    }
                } else {
                    prematureEndTimestamps = emptyList()
                    triggerReconnecting(false)
                    triggerError(PlaybackException.CUTOFF)
                }
            }

            if (playbackState != Player.STATE_BUFFERING) {
                triggerBuffering(false)
            }

            // 播完/回到空闲：位置轮询再跑下去只是每秒空转（位置已
            // 不会再变），停掉它；下次 prepare 或再次 READY 时再起
            if (shouldStopPositionPolling(playbackState)) {
                updatePositionJob?.cancel()
                updatePositionJob = null
            }
        }
    }

    private val metadataListener = @UnstableApi object : AnalyticsListener {
        override fun onLoadCompleted(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
        ) {
            // 一次加载完成就是进展：SCF 慢启动时列表/分片陆续到货，
            // 看门狗该续命而不是报超时；续命的总上限和误报清理都在
            // 基类里决策，这里只传“有进展”这个事实
            notifyLoadProgress()
        }

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            metadata = format.toVideoMetadata(metadata)
            triggerMetadata(metadata)
        }

        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            metadata = metadata.copy(videoDecoder = decoderName)
            triggerMetadata(metadata)
        }

        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            metadata = format.toAudioMetadata(metadata)
            triggerMetadata(metadata)
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            metadata = metadata.copy(audioDecoder = decoderName)
            triggerMetadata(metadata)
        }
    }

    private val eventLogger = EventLogger()

    override fun initialize() {
        super.initialize()
        videoPlayer.addListener(playerListener)
        videoPlayer.addAnalyticsListener(metadataListener)
        // P3：EventLogger 只在 debug 构建挂载：它把每次播放器事件都详细
        // 打到 logcat，release 包不需要这份噪音和 I/O；debug 信息不受影响
        if (BuildConfig.DEBUG) {
            videoPlayer.addAnalyticsListener(eventLogger)
        }
        videoPlayer.setVideoFrameMetadataListener { _, _, _, _ ->
            renderedFrameCount.incrementAndGet()
        }
        // 不用清监听器：setVideoFrameMetadataListener 只接受非空，
        // 且 release() 里 videoPlayer.release() 后它再也不会回调
    }

    override fun release() {
        delayedRetryJob?.cancel()
        delayedRetryJob = null
        behindLiveWindowRetryTimestamps = emptyList()
        ioErrorRetryTimestamps = emptyList()
        prematureEndTimestamps = emptyList()
        triggerReconnecting(false)
        updatePositionJob?.cancel()
        updatePositionJob = null
        videoPlayer.removeListener(playerListener)
        videoPlayer.removeAnalyticsListener(metadataListener)
        videoPlayer.removeAnalyticsListener(eventLogger)
        videoPlayer.release()
        super.release()
    }

    @UnstableApi
    override fun prepare(url: String) {
        contentTypeAttempts.clear()
        lastResolvedContentType = null
        behindLiveWindowRetryTimestamps = emptyList()
        ioErrorRetryTimestamps = emptyList()
        prematureEndTimestamps = emptyList()
        delayedRetryJob?.cancel()
        delayedRetryJob = null
        triggerReconnecting(false)
        prepare(Uri.parse(url))
    }

    /** 起 1 秒位置轮询（READY 时、以及暂停后恢复播放时共用） */
    private fun startPositionPolling() {
        updatePositionJob?.cancel()
        updatePositionJob = coroutineScope.launch {
            triggerCurrentPosition(-1)
            while (true) {
                triggerCurrentPosition(videoPlayer.currentPosition)
                // tag 里没给帧率时（0）用实测值补：1 秒内渲染的帧
                // 数；窗口比 1 秒略长，值是近似值，调试信息够用；
                // 卡顿时帧数为 0 就留着旧值，别把帧率清成 0
                val frames = renderedFrameCount.getAndSet(0)
                val supplemented = supplementFrameRate(metadata.videoFrameRate, frames)
                if (supplemented != metadata.videoFrameRate) {
                    metadata = metadata.copy(videoFrameRate = supplemented)
                    triggerMetadata(metadata)
                }
                delay(1000)
            }
        }
    }

    override fun play() {
        // 先走基类恢复断流计时（见基类 onPlayResumed），再恢复播放：
        // 流在后台死了时位置不动，不重挂计时画面会一直冻住
        onPlayResumed()
        videoPlayer.play()
        // 暂停时停掉的位置轮询重起（已 READY 才起，见
        // shouldResumePositionPolling）；不起的话回前台后断流
        // 盯位置、帧率补值全停摆
        if (shouldResumePositionPolling(videoPlayer.playbackState)) {
            startPositionPolling()
        }
    }

    override fun pause() {
        // 先走基类默认实现取消断流计时（见基类 pause），再停播放器
        super.pause()
        videoPlayer.pause()
        // 位置轮询一并停：暂停后位置不动、断流计时已取消，轮询
        // 每秒报同一个位置纯属后台空转；恢复播放时 play() 重起
        updatePositionJob?.cancel()
        updatePositionJob = null
    }

    override fun setVideoSurfaceView(surfaceView: SurfaceView) {
        videoPlayer.setVideoSurfaceView(surfaceView)
    }
}