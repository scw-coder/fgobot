package fgobot.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import fgobot.input.InputInjector
import fgobot.vision.BattleConfig
import kotlin.math.hypot

object InjectGeometry {

    /** 一次点击所需的 1px 笔画，像素坐标。起点是真正的落点，终点只为让路径合法。 */
    data class TapStroke(val startX: Float, val startY: Float, val endX: Float, val endY: Float)

    /** @return 像素坐标。最大值是 `w-1`/`h-1`：落在屏幕外的手势会被系统静默丢弃。 */
    fun toPixels(nx: Float, ny: Float, w: Int, h: Int): Pair<Float, Float> {
        require(nx in 0f..1f && ny in 0f..1f) { "归一化坐标越界：($nx, $ny)" }
        return (nx * (w - 1)) to (ny * (h - 1))
    }

    /**
     * 落点 + 让路径合法所必需的第二个点。
     *
     * 为什么非要有第二个点：`StrokeDescription` 要求路径非空，而只有一个 `moveTo` 的
     * `Path` 在 `Path.isEmpty()` 眼里仍然是空的（它只认线段和曲线），会抛
     * `IllegalArgumentException`。补一段 1px 的线让路径合法——1px 远小于系统的触摸
     * 抖动阈值(touch slop)，游戏那边收到的仍然是一次点击而不是拖拽。
     *
     * 为什么第二个点要判方向、而不是一律 `+1`：它和落点受同一条约束——出屏的手势会被
     * 系统静默丢弃。落点上界已被 [toPixels] 钉在 `w-1`，第二个点再 `+1` 就正好推到屏外
     * 那一列，`w-1` 白设；而一律改成 `-1` 又会让 `nx=0` 时落到 `-1`，同样出屏。故贴着
     * 右/下边时朝屏内画，其余朝外画。
     *
     * 为什么这段算术留在这里而不是写在 [InjectService.tap] 里：写在那边就离线测不到，
     * 而它出错的表征是"派发返回 true、画面却不动"，跟"游戏在过滤注入事件"长得一模一样。
     */
    fun tapStroke(nx: Float, ny: Float, w: Int, h: Int): TapStroke {
        val (x, y) = toPixels(nx, ny, w, h)
        return TapStroke(x, y, stepInside(x, w), stepInside(y, h))
    }

    /** 一次滑动的两端，像素坐标。 */
    data class SwipeStroke(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

    /** 滑动两端的最小位移（欧氏距离，px）。 */
    const val MIN_SWIPE_PX = 20f

    fun swipeStroke(nx1: Float, ny1: Float, nx2: Float, ny2: Float, w: Int, h: Int): SwipeStroke {
        val (x1, y1) = toPixels(nx1, ny1, w, h)
        val (x2, y2) = toPixels(nx2, ny2, w, h)
        val d = hypot(x2 - x1, y2 - y1)
        require(d >= MIN_SWIPE_PX) {
            "滑动位移 ${d}px 不足 ${MIN_SWIPE_PX}px，等于一次点击：($nx1, $ny1) → ($nx2, $ny2)"
        }
        return SwipeStroke(x1, y1, x2, y2)
    }

    /**
     * 从 [v] 沿该轴挪 1px，挪到仍在 `0..size-1` 之内的那一侧。
     * `internal` 是给 [InjectService.swipe] 的停顿段用：它和 [tapStroke] 的第二个点受同一条约束。
     */
    internal fun stepInside(v: Float, size: Int): Float {
        val max = (size - 1).toFloat()
        return if (v + 1f <= max) v + 1f else v - 1f
    }
}

class InjectService : AccessibilityService(), InputInjector {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "无障碍服务已连接，构建标识=${BuildConfig.BUILD_ID}")
        val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        Log.i(TAG, "手势坐标基准=${bounds.width()}x${bounds.height()}")
        GestureLog.shared.add("无障碍服务已连接，手势坐标基准=${bounds.width()}x${bounds.height()}")
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        GestureLog.shared.add("无障碍服务已销毁")
        super.onDestroy()
    }

    override fun tap(nx: Float, ny: Float): Boolean {
        // maximumWindowMetrics 而非 currentWindowMetrics：手势坐标是物理屏幕坐标，
        // 要含状态栏/导航栏所占区域。currentWindowMetrics 在 Service 这种没有真实
        // 窗口的上下文里语义含糊，而 maximumWindowMetrics 明确就是"这块显示屏最大
        // 能有多大"，与 MediaProjectionCapturer 采集到的画布同源——归一化坐标才能
        // 在「识别」和「点击」两边对上。
        val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        // 为什么 onServiceConnected 已经打过基准、这里还要再打一次：那一行只在服务
        // 连上的那一刻打，可能是用户勾选无障碍的几小时前、而且很可能在另一个朝向下；
        // 而这里每次调用都现读 maximumWindowMetrics。拿那条陈旧的去和「采集画布」
        // 对账，横屏下极可能读成「1080x2376 vs 2376x1080」而误判为分母转置。
        // 打的就是下面用来换算的这同一个 bounds，不另取一次——否则又多一个真相源。
        // 措辞与那行刻意不同，好在 logcat 里分得清哪条是点击当刻现读的。
        Log.i(TAG, "本次点击坐标基准=${bounds.width()}x${bounds.height()}")

        val stroke = try {
            InjectGeometry.tapStroke(nx, ny, bounds.width(), bounds.height())
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "坐标越界，不派发：${e.message}")
            GestureLog.shared.add("点击坐标越界，没派发（基准 ${bounds.width()}x${bounds.height()}）：${e.message}")
            return false
        }

        // 这里刻意不做任何算术：两个端点连同"1px 往哪边画"都已由 InjectGeometry.tapStroke
        // 夹在屏内算好（理由见那边的 KDoc）。StrokeDescription 对路径 bounds 的校验抛的是
        // 异常而不是返回 false，而这几行在上面那个 catch 之外——把算术留在这里等于把一次
        // 崩溃的机会留在测不到的地方。
        val path = Path().apply {
            moveTo(stroke.startX, stroke.startY)
            lineTo(stroke.endX, stroke.endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, PRESS_MS))
            .build()

        // 日志只报落点（笔画终点是为让路径合法而生的，报出来只会干扰对位）。
        val at = "(${stroke.startX.toInt()}, ${stroke.startY.toInt()})"
        // 停机报告里的注入记录（GestureLog）：脱机时 logcat 不留，这里每一步都另记一笔。
        val trace = "点击 $at（基准 ${bounds.width()}x${bounds.height()}）"
        GestureLog.shared.add("$trace 派发")
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(description: GestureDescription?) {
                Log.i(TAG, "手势已完成 -> $at")
                GestureLog.shared.add("$trace 已完成")
            }

            override fun onCancelled(description: GestureDescription?) {
                Log.w(TAG, "手势被取消 -> $at")
                GestureLog.shared.add("$trace 被取消")
            }
        }, null)

        if (!dispatched) {
            Log.e(TAG, "dispatchGesture 返回 false -> $at")
            GestureLog.shared.add("$trace 没派发出去（dispatchGesture 返回 false）")
        }
        return dispatched
    }

    override fun swipe(nx1: Float, ny1: Float, nx2: Float, ny2: Float, moveMs: Long, holdMs: Long): Boolean {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "swipe 会阻塞等手势结果，而结果经主线程投递——在主线程上调只会等到超时"
        }
        require(moveMs > 0 && holdMs > 0) { "拖动与停顿时长都必须为正：moveMs=$moveMs holdMs=$holdMs" }

        // 与 tap 同一个分母来源，理由见 tap 里的注释。
        val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        Log.i(TAG, "本次滑动坐标基准=${bounds.width()}x${bounds.height()}")

        val stroke = try {
            InjectGeometry.swipeStroke(nx1, ny1, nx2, ny2, bounds.width(), bounds.height())
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "滑动参数不合法，不派发：${e.message}")
            GestureLog.shared.add("滑动参数不合法，没派发：${e.message}")
            return false
        }
        val holdEndY = InjectGeometry.stepInside(stroke.y2, bounds.height())
        val at = "(${stroke.x1.toInt()}, ${stroke.y1.toInt()}) → (${stroke.x2.toInt()}, ${stroke.y2.toInt()})"

        val movePath = Path().apply {
            moveTo(stroke.x1, stroke.y1)
            lineTo(stroke.x2, stroke.y2)
        }
        val move = GestureDescription.StrokeDescription(movePath, 0L, moveMs, true)
        val holdPath = Path().apply {
            moveTo(stroke.x2, stroke.y2)
            lineTo(stroke.x2, holdEndY)
        }
        val hold = move.continueStroke(holdPath, 0L, holdMs, false)

        val done = SwipeSequence.run(
            timeoutMs = moveMs + holdMs + SWIPE_TIMEOUT_SLACK_MS,
            move = { onDone -> dispatchStroke(move, onDone) },
            hold = { onDone -> dispatchStroke(hold, onDone) },
            log = { Log.w(TAG, "$it -> $at"); GestureLog.shared.add("滑动 $at：$it") },
        )
        if (done) Log.i(TAG, "滑动已完成 -> $at")
        GestureLog.shared.add("滑动 $at ${if (done) "已完成" else "没完成"}")
        return done
    }

    /** 派发一笔，结果交给 [onDone]（`true` = onCompleted）。回调在主线程上触发（见 [swipe]「手势结果一律经主线程投递」）。 */
    private fun dispatchStroke(stroke: GestureDescription.StrokeDescription, onDone: (Boolean) -> Unit): Boolean {
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(description: GestureDescription?) = onDone(true)

            override fun onCancelled(description: GestureDescription?) = onDone(false)
        }, null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    companion object {
        const val TAG = "fgobot.Inject"

        /** spec §6.3：FGO 每次点击间有数百毫秒动画，几十毫秒的按压绰绰有余。 */
        val PRESS_MS get() = BattleConfig.current.timing.pressMs

        /** `swipe` 等完成的余量：总等待上限 = 拖动 + 停顿 + 这么多。task-7 brief 定的值。 */
        const val SWIPE_TIMEOUT_SLACK_MS = 2000L

        /**
         * 当前连接着的服务实例。
         *
         * 无障碍服务由系统实例化，拿不到构造注入的机会，只能靠这个静态引用把它
         * 交给 `OverlayService`。`onDestroy` 里做了身份比对再清空，避免"新实例
         * 已连上、旧实例才走完销毁"时把新的也一起清掉。
         */
        @Volatile
        var instance: InjectService? = null
            private set
    }
}

/**
 * 无障碍服务当前是否已启用。
 *
 * 读 `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` 而不是看
 * [InjectService.instance] 是否为 null：后者只在服务真正连上后才有值，
 * 而引导界面需要在**用户还没去开**的时候就给出正确提示。
 */
fun isInjectServiceEnabled(context: Context): Boolean {
    val enabled = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    )
    val target = "${context.packageName}/${InjectService::class.java.name}"
    return containsEnabledService(enabled, target)
}

/**
 * [isInjectServiceEnabled] 里冒号分隔列表的解析逻辑，抽成不依赖 Context 的纯函数
 * 单独测：大小写、分隔、前缀匹配这几处最容易写错，而它们和 [InjectGeometry] 一样
 * 是可以完全离线覆盖的部分，不该因为挨着 `Settings.Secure` 就跟着一起测不了。
 *
 * 用精确相等（而非 `contains`/`startsWith`）逐项比对：`ENABLED_ACCESSIBILITY_SERVICES`
 * 是系统写的列表，理论上不会有前缀碰撞，但用精确匹配不给"服务名恰好是另一个已启用
 * 服务名的前缀"这种巧合留隐患。
 */
internal fun containsEnabledService(enabledServices: String?, target: String): Boolean {
    if (enabledServices == null) return false
    return enabledServices.split(':').any { it.equals(target, ignoreCase = true) }
}
