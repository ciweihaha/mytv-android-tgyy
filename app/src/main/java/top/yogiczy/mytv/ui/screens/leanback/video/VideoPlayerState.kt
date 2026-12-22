package top.yogiczy.mytv.ui.screens.leanback.video

import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CompletableDeferred
import top.yogiczy.mytv.ui.screens.leanback.video.player.LeanbackMedia3VideoPlayer
import top.yogiczy.mytv.ui.screens.leanback.video.player.LeanbackVideoPlayer

/**
 * 播放器状态
 */
@Stable
class LeanbackVideoPlayerState(
    private val instance: LeanbackVideoPlayer,
    // var 而不是 val：provider 可能捕获组合局部的 configuration（屏幕尺寸，
    // “自动拉伸”按它算比例），remember 只在首次组合建 state，之后重组
    // 若不更新，旋转后仍按首次的屏幕尺寸拉伸；remember 函数每次重组
    // 都把最新的 provider 赋进来（见下），这里只是存、调用时才求值
    var defaultAspectRatioProvider: () -> Float? = { null },
) {
    /** 视频宽高比 */
    var aspectRatio by mutableFloatStateOf(16f / 9f)

    /** 错误 */
    var error by mutableStateOf<String?>(null)

    /** 最近一次播放错误的错误码（Media3 错误码或应用内 1000x），无错误时为 null。
     * 上层换线/自动重调要按错误码决策（只有重试型错误耗尽才自动重调），
     * 光看 error 字符串要解析，不如直接记码 */
    var lastErrorCode by mutableStateOf<Int?>(null)

    /** 正在重连（延迟重试/自动重调等待中）：界面显示“正在重连…” */
    var isReconnecting by mutableStateOf(false)

    /** 元数据 */
    var metadata by mutableStateOf(LeanbackVideoPlayer.Metadata())

    /** 最近一次收到的视频分辨率（设置里改比例后重算用） */
    private var lastVideoWidth = 0
    private var lastVideoHeight = 0

    // 是否已初始化（监听器已注册）：首台的 prepare 发生在组合阶段
    // （MainContentState 构造时），比 DisposableEffect 里的
    // initialize() 早——不支持的容器类型在 prepare 里同步报错，
    // 监听器还没注册，错误被吞，界面黑屏无报错、不换线。prepare
    // 前先懒初始化，initialize 本身做成幂等，DisposableEffect
    // 再调一次是空操作
    private var initialized = false

    fun prepare(url: String) {
        if (!initialized) initialize()
        error = null
        lastErrorCode = null
        instance.prepare(url)
    }

    /** 停止播放并清掉当前流（切到无地址频道时用，见播放器 stop） */
    fun stop() {
        error = null
        lastErrorCode = null
        isReconnecting = false
        instance.stop()
    }

    /**
     * 是不是暂停中（退后台，ON_STOP 调 pause、ON_RESUME 调 play）：
     * 上层失败处理/自动重调靠它判断要不要先挂起——退后台期间到点
     * 的自动重调原先照样在后台重解析、重备拉流，看门狗随之在后台
     * 跑、到点报超时触发后台换线，播放器层两轮挂起（看门狗、延迟
     * 重试）都管不到这条上层路；退后台期间 ExoPlayer 缓冲加载报错
     * 同理会立刻换线。暂停中先记下、回前台再处理（见 awaitResumed）
     */
    var isPaused = false
        private set

    // 等回前台的挂起者：play() 时全部放行
    private val resumeWaiters = mutableListOf<CompletableDeferred<Unit>>()

    /**
     * 等回前台：没暂停立刻返回；暂停中挂起，play()（ON_RESUME）
     * 时放行。调用方放行后要自己再认一次台/代号——挂起期间状态
     * 可能已被别的路改掉
     */
    suspend fun awaitResumed() {
        if (!isPaused) return
        val waiter = CompletableDeferred<Unit>()
        resumeWaiters.add(waiter)
        waiter.await()
    }

    fun play() {
        isPaused = false
        instance.play()
        // 先恢复播放再放行挂起者：它们醒来就要重备/换线，播放器
        // 得先回到前台状态（看门狗重挂、延迟重试开火都在 play 里）
        val waiters = resumeWaiters.toList()
        resumeWaiters.clear()
        waiters.forEach { it.complete(Unit) }
    }

    fun pause() {
        isPaused = true
        instance.pause()
    }

    fun setVideoSurfaceView(surfaceView: SurfaceView) {
        instance.setVideoSurfaceView(surfaceView)
    }

    /**
     * 预取播放列表（P2）：转给底层播放器，只拉列表不拉分片
     */
    fun prefetchPlaylist(url: String) {
        instance.prefetchPlaylist(url)
    }

    private val onReadyListeners = mutableListOf<() -> Unit>()
    private val onErrorListeners = mutableListOf<() -> Unit>()
    private val onCutoffListeners = mutableListOf<() -> Unit>()

    fun onReady(listener: () -> Unit) {
        onReadyListeners.add(listener)
    }

    fun onError(listener: () -> Unit) {
        onErrorListeners.add(listener)
    }

    fun onCutoff(listener: () -> Unit) {
        onCutoffListeners.add(listener)
    }

    fun initialize() {
        if (initialized) return
        initialized = true
        instance.initialize()
        instance.onResolution { width, height ->
            lastVideoWidth = width
            lastVideoHeight = height
            applyDefaultAspectRatio(width, height)
        }
        instance.onError { ex ->
            error = if (ex != null) "${ex.errorCodeName}(${ex.errorCode})"
            else null
            lastErrorCode = ex?.errorCode

            if (error != null) onErrorListeners.forEach { it.invoke() }

        }
        instance.onReady {
            // 播起来了：慢启动时看门狗误报的 LOAD_TIMEOUT 不能继续挂着——
            // 就绪前没有新的缓冲事件就不会走清错误那路，不在这里清，
            // 播着的画面上会一直盖着“播放失败”，看着像卡死了
            error = null
            lastErrorCode = null
            onReadyListeners.forEach { it.invoke() }
        }
        instance.onBuffering { if (it) error = null }
        instance.onReconnecting { isReconnecting = it }
        instance.onPrepared { }
        instance.onMetadata { metadata = it }
        instance.onCutoff { onCutoffListeners.forEach { it.invoke() } }
    }

    /**
     * 按当前画面比例设置重新计算并立即应用。设置里改比例后调用——
     * defaultAspectRatioProvider 只在分辨率变化（onResolution）时才被求值，
     * 不加这一处要等切台才生效；若尚未收到过分辨率事件则什么都不做
     */
    fun applyDefaultAspectRatio() {
        applyDefaultAspectRatio(lastVideoWidth, lastVideoHeight)
    }

    private fun applyDefaultAspectRatio(width: Int, height: Int) {
        val defaultAspectRatio = defaultAspectRatioProvider()

        if (defaultAspectRatio == null) {
            if (width > 0 && height > 0) aspectRatio = width.toFloat() / height
        } else {
            aspectRatio = defaultAspectRatio
        }
    }

    fun release() {
        // 释放时放行等回前台的挂起者，别让它们永远挂着
        isPaused = false
        val waiters = resumeWaiters.toList()
        resumeWaiters.clear()
        waiters.forEach { it.complete(Unit) }
        initialized = false
        onReadyListeners.clear()
        onErrorListeners.clear()
        onCutoffListeners.clear()
        instance.release()
    }
}

@Composable
fun rememberLeanbackVideoPlayerState(
    defaultAspectRatioProvider: () -> Float? = { null },
): LeanbackVideoPlayerState {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val state = remember {
        LeanbackVideoPlayerState(
            LeanbackMedia3VideoPlayer(context, coroutineScope),
            defaultAspectRatioProvider = defaultAspectRatioProvider,
        )
    }
    // 每次重组都把最新的 provider 赋进来：remember 只建一次 state，
    // 调用方（MainContent）的 provider 捕获了当时的 configuration，
    // 旋转后重组若不更新，“自动拉伸”会一直按旧屏幕尺寸算比例；
    // 只是换一个 lambda 引用，不触发重组、不影响播放器实例
    state.defaultAspectRatioProvider = defaultAspectRatioProvider

    DisposableEffect(Unit) {
        state.initialize()

        onDispose {
            state.release()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                state.play()
            } else if (event == Lifecycle.Event.ON_STOP) {
                state.pause()
            }
        }

        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    return state
}
