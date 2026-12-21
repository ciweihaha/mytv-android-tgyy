package top.yogiczy.mytv.ui.screens.leanback.video.player

import android.view.SurfaceView
import androidx.media3.common.PlaybackException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yogiczy.mytv.ui.utils.SP
import top.yogiczy.mytv.utils.Loggable

/**
 * 加载超时看门狗该不该因“有数据在流动”而续命：从这次准备起的总耗
 * 时还没超过总上限（加载超时的 MAX_LOAD_TIMEOUT_TOTAL_MULTIPLIER 倍）
 * 就续，超过就不续——细流式卡住的源（几秒一个小包、永远播不起来）
 * 不能靠续命无限拖下去；总上限只管“还续不续”（超过就不续），不管
 * “报不报”：进展停了一个窗口到点照样报超时换线路。正常慢启动
 * （SCF 现取票据 + 列表 + 分片，第一帧 20–30 秒才到）都在上限内，
 * 能续到播起来。
 * 顶层函数方便单元测试直接调用。
 */
internal fun shouldRestartLoadTimeout(
    elapsedSincePrepareMs: Long,
    timeoutMs: Long,
): Boolean =
    elapsedSincePrepareMs < timeoutMs * LeanbackVideoPlayer.MAX_LOAD_TIMEOUT_TOTAL_MULTIPLIER

abstract class LeanbackVideoPlayer(
    private val coroutineScope: CoroutineScope,
) : Loggable() {
    private var loadTimeoutJob: Job? = null
    private var cutoffTimeoutJob: Job? = null
    private var currentPosition = -1L

    /**
     * 断流计时是不是被暂停挂起的：pause() 取消计时后记下，恢复
     * 播放时靠它把计时重挂上（见 onPlayResumed）；没暂停过时
     * play() 不凭空多挂一个计时
     */
    private var cutoffSuspendedByPause = false

    /**
     * 加载超时看门狗是不是被暂停挂起的：加载中退后台时 pause() 取消
     * 看门狗并记下，恢复播放时靠它把看门狗重挂上（见 onPlayResumed）；
     * 原先只挂起断流计时，看门狗在后台照样到点报 LOAD_TIMEOUT，
     * 触发后台换线/自动重调，回来还可能盖着播放失败
     */
    private var loadTimeoutSuspendedByPause = false

    /** 看门狗被暂停挂起的时刻：恢复时把总耗时起点后移暂停时长，
     *  续命总上限不因退后台多久而过期 */
    private var loadTimeoutPausedAtMs: Long = 0L

    /**
     * 是不是暂停中（退后台）：延迟重试（瞬时网络错/位置落后/直播
     * 播完重拉，退避 1–8 秒）排队时按 Home，退避到点重试照样在
     * 后台开火重备，看门狗随之在后台跑、到点报 LOAD_TIMEOUT 触发
     * 后台换线——看门狗挂起（见 loadTimeoutSuspendedByPause）管
     * 不到这条路，因为排队时看门狗已被取消。暂停中到点的重试先
     * 记在这里，回前台 onPlayResumed 时再开火
     */
    private var paused = false
    private var pendingRetry: (() -> Unit)? = null

    /**
     * 本轮加载超时计时的起点（triggerPrepared 时记）：加载有进展时
     * 看门狗续命要按它算总耗时，超过总上限就不续了（见
     * shouldRestartLoadTimeout）
     */
    private var loadTimeoutStartedAtMs: Long = 0L

    companion object {
        /**
         * 加载超时看门狗续命的总上限倍数：从一次 prepare 起，只有总耗时
         * 不到加载超时的 3 倍时进展才续命；最后一次续命还能再等一个超时
         * 窗口，总等待最长不到 4 倍，进展停了一个窗口到点照样报超时。
         * （默认 30 秒 ×3 = 90 秒内还允许续命。）3 倍不是拍脑袋：
         * SCF 现取票据的 302 回包实测最慢 10 秒出头，再加列表和分片、
         * 平板弱网弱 SoC，第一帧 20–30 秒才到是正常慢启动；90 秒窗
         * 口足够盖住它，又不至于让细流式卡住的源无限拖下去
         */
        const val MAX_LOAD_TIMEOUT_TOTAL_MULTIPLIER = 3
    }

    protected var metadata = Metadata()

    open fun initialize() {
        clearAllListeners()
    }

    open fun release() {
        // 播放器释放后各超时/轮询任务都不应再跑：否则它们会在组合作用域
        // 仍存活时继续触发已清空的监听器（空操作但浪费资源），以及在
        // triggerCurrentPosition 里反复重建 cutoff 超时任务
        loadTimeoutJob?.cancel()
        loadTimeoutJob = null
        cutoffTimeoutJob?.cancel()
        cutoffTimeoutJob = null
        cutoffSuspendedByPause = false
        loadTimeoutSuspendedByPause = false
        paused = false
        pendingRetry = null
        clearAllListeners()
    }

    abstract fun prepare(url: String)

    /**
     * 预取播放列表（P2）：默认空实现，子类可覆写。只拉列表不拉分片，
     * 失败时静默丢弃——换台时正常拉取，不影响播放。
     */
    open fun prefetchPlaylist(url: String) {}

    abstract fun play()

    /**
     * 停止播放并清掉当前流：切到无地址的占位频道、或地址是不支持的
     * 容器类型时用。原先这两种情况都不动播放器，上一台的音视频继续
     * 播、界面却显示新台名/报错屏，旧流的断流/错误/就绪回调还会记
     * 到新台头上。基类先把加载超时、断流计时都取消、位置清零，子类
     * 再停播放器本体、清媒体源
     */
    open fun stop() {
        loadTimeoutJob?.cancel()
        loadTimeoutJob = null
        cutoffTimeoutJob?.cancel()
        cutoffTimeoutJob = null
        cutoffSuspendedByPause = false
        loadTimeoutSuspendedByPause = false
        paused = false
        pendingRetry = null
        currentPosition = -1L
    }

    /**
     * 恢复播放：把被暂停挂起的断流计时重挂上。原先只指望“位置一动
     * 计时又会重新开始”——流在后台已经死了时位置永远不动，1 秒轮询
     * 每秒报的都是同一个位置、重复上报又不重设计时，断流就永远报
     * 不出来，画面一直冻住、只能手动切台。没暂停过（每次回前台都
     * 会调 play）或还没播起来过（位置还是 -1）时不挂，免得正常
     * 播放/加载中凭空多一个计时误报；位置真动起来后轮询会取消
     * 这个计时、按新位置重新挂，和原来一致。
     * 超时可传参、默认读设置里的加载超时，和 triggerPrepared 同一个
     * 写法，单测传个短超时就能验，不用碰 SP。子类 play() 里先调它
     */
    protected fun onPlayResumed(timeoutMs: Long = SP.videoPlayerLoadTimeout) {
        paused = false
        // 加载中退后台被挂起的看门狗先重挂：总耗时起点后移暂停时长，
        // 续命总上限按前台加载时间算；重挂一个完整超时窗口，回来后
        // 还没播起来、进展也停了，到点照样报超时换线
        if (loadTimeoutSuspendedByPause) {
            loadTimeoutSuspendedByPause = false
            loadTimeoutStartedAtMs += System.currentTimeMillis() - loadTimeoutPausedAtMs
            loadTimeoutJob?.cancel()
            loadTimeoutJob = coroutineScope.launch {
                delay(timeoutMs)
                triggerError(PlaybackException.LOAD_TIMEOUT)
            }
        }
        if (cutoffSuspendedByPause) {
            cutoffSuspendedByPause = false
            if (currentPosition != -1L) {
                cutoffTimeoutJob?.cancel()
                cutoffTimeoutJob = coroutineScope.launch {
                    delay(timeoutMs)
                    onCutoffListeners.forEach { it() }
                }
            }
        }
        // 退后台期间到点被记下的延迟重试现在开火：它重备会重新挂
        // 看门狗并取消上面刚挂的断流计时（triggerPrepared 里做），
        // 顺序不能反。先取走再执行，执行里再排的新重试不会被误清
        val retry = pendingRetry
        pendingRetry = null
        retry?.invoke()
    }

    /**
     * 延迟重试到点开火：没暂停就立刻重试；暂停中（退后台）先记下、
     * 回前台 onPlayResumed 时再重试，不在后台重备拉流、更不在后台
     * 挂看门狗报超时换线（见 pendingRetry）。同一时刻最多一个延迟
     * 重试在排队，后记的覆盖先记的不会丢事：暂停中播放器不加载，
     * 不会有新的报错再排一个进来
     */
    protected fun runRetryUnlessPaused(retry: () -> Unit) {
        if (paused) {
            pendingRetry = retry
        } else {
            retry()
        }
    }

    /**
     * 暂停：默认实现只取消断流计时。暂停后播放位置不再前进，不取消的话，
     * 位置冻住满一个加载超时（默认 30 秒）就会触发断流、重新准备同一条
     * 流；按 Home 退后台后每 30 秒重复准备一次，白白耗电耗网。回到前台
     * 恢复播放时 onPlayResumed 把计时重挂上，流在后台死了、位置不动
     * 也能报出断流，不会漏判
     */
    open fun pause() {
        paused = true
        cutoffTimeoutJob?.cancel()
        cutoffTimeoutJob = null
        cutoffSuspendedByPause = true
        // 加载中退后台：看门狗一并挂起，别在后台报超时触发换线；
        // 没在加载（已就绪/已报错）时不记，恢复时不凭空多挂一个
        if (loadTimeoutJob?.isActive == true) {
            loadTimeoutJob?.cancel()
            loadTimeoutJob = null
            loadTimeoutSuspendedByPause = true
            loadTimeoutPausedAtMs = System.currentTimeMillis()
        }
    }

    abstract fun setVideoSurfaceView(surfaceView: SurfaceView)

    private val onResolutionListeners = mutableListOf<(width: Int, height: Int) -> Unit>()
    private val onErrorListeners = mutableListOf<(error: PlaybackException?) -> Unit>()
    private val onReadyListeners = mutableListOf<() -> Unit>()
    private val onBufferingListeners = mutableListOf<(buffering: Boolean) -> Unit>()
    private val onPreparedListeners = mutableListOf<() -> Unit>()
    private val onMetadataListeners = mutableListOf<(metadata: Metadata) -> Unit>()
    private val onCutoffListeners = mutableListOf<() -> Unit>()
    private val onReconnectingListeners = mutableListOf<(reconnecting: Boolean) -> Unit>()

    private fun clearAllListeners() {
        onResolutionListeners.clear()
        onErrorListeners.clear()
        onReadyListeners.clear()
        onBufferingListeners.clear()
        onPreparedListeners.clear()
        onMetadataListeners.clear()
        onCutoffListeners.clear()
        onReconnectingListeners.clear()
    }

    protected fun triggerResolution(width: Int, height: Int) {
        onResolutionListeners.forEach { it(width, height) }
    }

    protected fun triggerError(error: PlaybackException?) {
        onErrorListeners.forEach { it(error) }
        // 空错误只是“正在缓冲、清掉错误显示”，不能顺手取消加载超时：
        // 每次播流都会先进入缓冲状态，进缓冲就取消等于加载超时永远等
        // 不到触发——细流式卡住的源会一直转圈、永远不换线路；真正播
        // 起来后 triggerReady() 会取消它，播起来之前超时就该报超时换线路。
        // 真出错时才取消：下一轮 prepare 会重新挂超时任务
        if (error != null && error != PlaybackException.LOAD_TIMEOUT) {
            loadTimeoutJob?.cancel()
            loadTimeoutJob = null
            loadTimeoutSuspendedByPause = false
        }
        // 真出错后断流计时也要取消：原先只取消加载超时，报错后位置
        // 不再前进、断流计时到点又同线重备，失败再报错、再等断流
        // 计时……无限静默重试，报错屏反复闪；延迟重试/自动重调等待
        // 期间断流计时还会抢先开火，把重试计数清零、跳过重解析。
        // LOAD_TIMEOUT 也一样：看门狗报超时后流还没停，断流计时
        // 不能再来补一刀。空错误只是清显示，不动计时
        if (error != null) {
            cutoffTimeoutJob?.cancel()
            cutoffTimeoutJob = null
            // 真报错已上报走换线/重调，退后台记下的延迟重试作废：
            // 回前台再开火会把旧线重备回来、盖掉换线结果
            pendingRetry = null
        }
    }

    protected fun triggerReady() {
        onReadyListeners.forEach { it() }
        loadTimeoutJob?.cancel()
        loadTimeoutSuspendedByPause = false
    }

    protected fun triggerBuffering(buffering: Boolean) {
        onBufferingListeners.forEach { it(buffering) }
    }

    /**
     * 正在重连（延迟重试/自动重调等待中）：等上游恢复的那几秒到十几秒
     * 里画面是冻住的，播失败弹窗又还没出来，用户看不出是在恢复还是
     * 卡死了；发这个信号让界面显示“正在重连…”。重连开火、播稳、
     * 报错、切台、释放时都要发 false 清掉，和 triggerBuffering 同款写法
     */
    protected fun triggerReconnecting(reconnecting: Boolean) {
        onReconnectingListeners.forEach { it(reconnecting) }
    }

    // 超时可传参、默认读设置里的加载超时：和下面的 triggerCurrentPosition
    // 同一个写法，单测传个短超时就能验超时逻辑，不用碰 SP
    protected fun triggerPrepared(timeoutMs: Long = SP.videoPlayerLoadTimeout) {
        onPreparedListeners.forEach { it() }
        loadTimeoutJob?.cancel()
        loadTimeoutStartedAtMs = System.currentTimeMillis()
        loadTimeoutJob = coroutineScope.launch {
            delay(timeoutMs)
            triggerError(PlaybackException.LOAD_TIMEOUT)
        }
        cutoffTimeoutJob?.cancel()
        cutoffTimeoutJob = null
        // 新一轮准备：旧流被暂停挂起的断流计时不再算数，恢复播放时
        // 不能给还没播起来的新流凭空挂一个计时（加载超时在管它）
        cutoffSuspendedByPause = false
        loadTimeoutSuspendedByPause = false
        // 新一轮准备已开火，退后台记下的延迟重试被它取代，不再留
        pendingRetry = null
    }

    /**
     * 加载有进展（一次加载完成）：数据在流动就不是失败，给看门狗续命。
     * 慢启动的源（SCF 现取票据 302 实测最慢 10 秒出头，再加列表和分
     * 片）按老写法 15 秒必报 LOAD_TIMEOUT——看门狗只认“准备后多久
     * 没就绪”，不管加载有没有进展；续命只是每次有进展就重起一个超
     * 时窗口，进展停了一个窗口到点照样报超时，总上限只管“还续不续”
     * （超过就不续），不管“报不报”。续命时顺手清掉之前误报的超
     * 时显示：数据都流过来了，“播放失败”再挂着就是错的。
     * 只有看门狗还挂着时才续：就绪后分片加载还会一直回调，那时续命
     * 等于把已取消的看门狗重新挂起来，播稳后断流就乱套了（断流归
     * cutoff 计时管）。总上限外的进展不续：细流式卡住的源不能靠
     * 零星加载无限续命（见 shouldRestartLoadTimeout）。
     * 超时可传参、默认读设置里的加载超时，和 triggerPrepared 同一个
     * 写法，单测传个短超时就能验续命逻辑，不用碰 SP
     */
    protected fun notifyLoadProgress(timeoutMs: Long = SP.videoPlayerLoadTimeout) {
        if (loadTimeoutJob?.isActive != true) return
        val elapsedMs = System.currentTimeMillis() - loadTimeoutStartedAtMs
        if (!shouldRestartLoadTimeout(elapsedMs, timeoutMs)) return
        loadTimeoutJob?.cancel()
        loadTimeoutJob = coroutineScope.launch {
            delay(timeoutMs)
            triggerError(PlaybackException.LOAD_TIMEOUT)
        }
        // 有进展就不是失败：清掉之前误报的超时显示（空错误只清显示，
        // 不触发换线那路，见 triggerError）
        triggerError(null)
    }

    /**
     * 取消加载超时看门狗：延迟重试排队时旧看门狗还在跑，退避没等完
     * 它先到了就报一个假 LOAD_TIMEOUT；排队时直接取消，重试开火后
     * triggerPrepared() 会重新挂，不会漏掉超时判断。释放/真报错那路
     * 已有各自的取消，这里只给延迟重试排队用
     */
    protected fun cancelLoadTimeout() {
        loadTimeoutJob?.cancel()
        loadTimeoutJob = null
        loadTimeoutSuspendedByPause = false
    }

    /**
     * 断流计时取消：直播流提前播完（STATE_ENDED）按断流上报后，位置轮询
     * 停之前挂的断流任务还在排队——30 秒后它一到就重备同一条死线，
     * 把刚报出的错误又盖掉、回到 2 秒一播的死循环。报断流前先取消它；
     * 播完后（ENDED）位置不再动，也不会再有新的断流任务。
     */
    protected fun cancelCutoffTimeout() {
        cutoffTimeoutJob?.cancel()
        cutoffTimeoutJob = null
    }

    protected fun triggerMetadata(metadata: Metadata) {
        onMetadataListeners.forEach { it(metadata) }
    }

    protected fun triggerCurrentPosition(
        newPosition: Long,
        timeoutMs: Long = SP.videoPlayerLoadTimeout,
    ) {
        if (currentPosition != newPosition) {
            // 位置动了、计时已按新位置重挂：暂停挂起标记清掉，
            // 之后再调 play() 不能再多挂一个
            cutoffSuspendedByPause = false
            cutoffTimeoutJob?.cancel()
            cutoffTimeoutJob = coroutineScope.launch {
                delay(timeoutMs)
                onCutoffListeners.forEach { it() }
            }
        }
        currentPosition = newPosition
    }

    fun onResolution(listener: (width: Int, height: Int) -> Unit) {
        onResolutionListeners.add(listener)
    }

    fun onError(listener: (error: PlaybackException?) -> Unit) {
        onErrorListeners.add(listener)
    }

    fun onReady(listener: () -> Unit) {
        onReadyListeners.add(listener)
    }

    fun onBuffering(listener: (buffering: Boolean) -> Unit) {
        onBufferingListeners.add(listener)
    }

    fun onPrepared(listener: () -> Unit) {
        onPreparedListeners.add(listener)
    }

    fun onMetadata(listener: (metadata: Metadata) -> Unit) {
        onMetadataListeners.add(listener)
    }

    fun onCutoff(listener: () -> Unit) {
        onCutoffListeners.add(listener)
    }

    fun onReconnecting(listener: (reconnecting: Boolean) -> Unit) {
        onReconnectingListeners.add(listener)
    }

    data class PlaybackException(
        val errorCodeName: String,
        val errorCode: Int,
    ) : Exception(errorCodeName) {
        companion object {
            val UNSUPPORTED_TYPE =
                PlaybackException("UNSUPPORTED_TYPE", 10002)
            val LOAD_TIMEOUT =
                PlaybackException("LOAD_TIMEOUT", 10003)

            /**
             * 断流：位置一直不前进。主界面同一条线路短时间内反复断流时
             * 用它报错误，不再无上限重备
             */
            val CUTOFF =
                PlaybackException("CUTOFF", 10004)
        }
    }

    /** 元数据 */
    data class Metadata(
        /** 视频编码 */
        val videoMimeType: String = "",
        /** 视频宽度 */
        val videoWidth: Int = 0,
        /** 视频高度 */
        val videoHeight: Int = 0,
        /** 视频颜色 */
        val videoColor: String = "",
        /** 视频帧率 */
        val videoFrameRate: Float = 0f,
        /** 视频比特率 */
        val videoBitrate: Int = 0,
        /** 视频解码器 */
        val videoDecoder: String = "",

        /** 音频编码 */
        val audioMimeType: String = "",
        /** 音频通道 */
        val audioChannels: Int = 0,
        /** 音频采样率 */
        val audioSampleRate: Int = 0,
        /** 音频解码器 */
        val audioDecoder: String = "",
    )
}