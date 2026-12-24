package fgobot.input

interface InputInjector {

    /**
     * 往归一化坐标打一枪。
     *
     * @return `false` 表示手势**没能派发出去**（无障碍服务未连接、系统拒绝等），
     *   而不是"游戏没反应"。两者必须分开：前者是本地故障、可以直接报错；后者
     *   要靠场景变化去判（spec §5.3 的期待表），本接口无从知晓。
     */
    fun tap(nx: Float, ny: Float): Boolean

    fun swipe(nx1: Float, ny1: Float, nx2: Float, ny2: Float, moveMs: Long, holdMs: Long): Boolean =
        error("这个注入器不支持滑动")
}

/**
 * 派发失败即抛异常的包装。
 *
 * 执行引擎按总 spec §7.0 是「任一步失败立即停机」，静默忽略一次没发出去的点击
 * 会让后续每一步都在错误的前提下推进——这正是总 spec §4.3 要防的盲点。
 */
fun InputInjector.tapChecked(nx: Float, ny: Float) {
    check(tap(nx, ny)) { "点击派发失败：($nx, $ny)。无障碍服务可能未连接" }
}

/** 滑动没完成即抛异常的包装，理由同 [tapChecked]。 */
fun InputInjector.swipeChecked(nx1: Float, ny1: Float, nx2: Float, ny2: Float, moveMs: Long, holdMs: Long) {
    check(swipe(nx1, ny1, nx2, ny2, moveMs, holdMs)) {
        "滑动未完成：($nx1, $ny1) → ($nx2, $ny2)。无障碍服务可能未连接，或手势被取消/超时"
    }
}
