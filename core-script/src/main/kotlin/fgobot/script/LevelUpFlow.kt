package fgobot.script

import fgobot.script.LevelUpDecision.Finish
import fgobot.script.LevelUpDecision.Halt
import fgobot.script.LevelUpDecision.Tap
import fgobot.script.LevelUpDecision.Wait
import fgobot.vision.LevelUpButton
import fgobot.vision.LevelUpScene

sealed interface LevelUpDecision {
    data object Wait : LevelUpDecision
    data class Tap(val button: LevelUpButton, val status: String) : LevelUpDecision
    data class Finish(val message: String) : LevelUpDecision
    data class Halt(val message: String) : LevelUpDecision
}

/** 每次启动新建一个。只有本轮从空素材栏发起的推荐，才允许进入强化确认。 */
class LevelUpFlow(startedAtMs: Long, private val autoAscend: Boolean = false) {
    private enum class Stage(val expected: String, val timeoutMs: Long = 8_000L) {
        START("空素材的从者强化页"),
        SELECT("推荐素材选择"),
        MATERIALS("推荐素材填入"),
        CONFIRM("从者强化确认"),
        SYNTHESIS("强化结果", 25_000L),
        RETURN("返回从者强化页", 12_000L),
        ASCEND("灵基再临素材", 12_000L),
        ASCEND_CONFIRM("灵基再临确认"),
        ASCEND_MOVIE("灵基再临结果", 90_000L),
        ASCEND_RETURN("前往从者强化按钮", 90_000L),
        RESUME("再临后的从者强化页", 12_000L),
    }

    private var stage = Stage.START
    private var enteredAt = startedAtMs
    private var previous = LevelUpScene.UNKNOWN
    private var completed = 0
    private var overflowClosed = false
    private var skipCount = 0
    private var dialogueTaps = 0
    private var lastSkipAt = 0L
    private var terminal: LevelUpDecision? = null

    /** [nowMs] 为单调时钟。停止条件优先于底页按钮，终止后再收到帧也不发点击。 */
    fun step(scene: LevelUpScene, nowMs: Long): LevelUpDecision {
        terminal?.let { return it }
        val stable = previous == scene
        previous = scene
        val elapsed = nowMs - enteredAt
        val decision = when {
            scene == LevelUpScene.DUPLICATE -> Finish("已暂停，存在已强化的相同从者，请手动确认强化对象")
            scene == LevelUpScene.ASCENSION_BLOCKED || scene == LevelUpScene.NO_MATERIALS ->
                Finish("${scene.label}，已强化 $completed 次")
            // CAPPED 也包括只能用圣杯转临的上限，任何模式下都不操作。
            scene == LevelUpScene.CAPPED -> finishAtCap(scene)
            !autoAscend && (scene == LevelUpScene.ASCENDABLE ||
                scene == LevelUpScene.LIMIT_RESULT || scene == LevelUpScene.OVERFLOW) -> finishAtCap(scene)
            scene == LevelUpScene.ASCENSION && (!autoAscend || stage == Stage.START) ->
                Finish("当前为灵基再临页，已停止升级")
            elapsed >= stage.timeoutMs -> Halt("等待${stage.expected}超时，已强化 $completed 次")

            stage == Stage.ASCEND_MOVIE || stage == Stage.ASCEND_RETURN -> ascensionResult(scene, stable, nowMs)
            stage == Stage.SYNTHESIS || stage == Stage.RETURN -> levelResult(scene, stable, nowMs)
            !stable -> Wait
            else -> submit(scene, nowMs)
        }
        if (decision is Finish || decision is Halt) terminal = decision
        return decision
    }

    private fun finishAtCap(scene: LevelUpScene): Finish {
        // 有时第一张可见结果就是溢出提示，此前还没有 RESULT。
        if (stage == Stage.SYNTHESIS) completed++
        val note = if (scene == LevelUpScene.OVERFLOW) "，请查看未消耗的素材" else ""
        return Finish("已达等级上限，已强化 $completed 次$note")
    }

    // 两种强化按钮、决定按钮位置相同。逐阶段核对专属画面，且只提交一次。
    private fun submit(scene: LevelUpScene, nowMs: Long): LevelUpDecision {
        fun tap(next: Stage, button: LevelUpButton, status: String): Tap {
            enter(next, nowMs)
            return Tap(button, status)
        }
        return when {
            stage == Stage.START && scene == LevelUpScene.FILLED ->
                Halt("请先清空已选素材，再开始从者升级")
            (stage == Stage.START || stage == Stage.RETURN) && autoAscend && scene == LevelUpScene.ASCENDABLE ->
                tap(Stage.ASCEND, LevelUpButton.OPEN_ASCENSION, "已达等级上限，检查灵基再临素材")
            (stage == Stage.START || stage == Stage.RETURN || stage == Stage.RESUME) && scene == LevelUpScene.EMPTY ->
                tap(Stage.SELECT, LevelUpButton.RECOMMEND, "第 ${completed + 1} 次强化，推荐选择")
            stage == Stage.SELECT && scene == LevelUpScene.RECOMMEND ->
                tap(Stage.MATERIALS, LevelUpButton.EXECUTE, "按当前条件选择经验卡")
            stage == Stage.MATERIALS && scene == LevelUpScene.EMPTY && nowMs - enteredAt >= 1_500L ->
                Finish("未选到推荐素材，已强化 $completed 次")
            stage == Stage.MATERIALS && scene == LevelUpScene.FILLED ->
                tap(Stage.CONFIRM, LevelUpButton.ENHANCE, "已选推荐素材，准备强化")
            stage == Stage.CONFIRM && scene == LevelUpScene.CONFIRM -> {
                overflowClosed = false
                tap(Stage.SYNTHESIS, LevelUpButton.CONFIRM, "正在进行第 ${completed + 1} 次强化")
            }
            stage == Stage.ASCEND && scene == LevelUpScene.ASCENSION ->
                tap(Stage.ASCEND_CONFIRM, LevelUpButton.ENHANCE, "素材充足，准备灵基再临")
            stage == Stage.ASCEND_CONFIRM && scene == LevelUpScene.ASCENSION_CONFIRM -> {
                dialogueTaps = 0
                tap(Stage.ASCEND_MOVIE, LevelUpButton.CONFIRM, "正在进行灵基再临")
            }
            else -> Wait
        }
    }

    private fun levelResult(scene: LevelUpScene, stable: Boolean, nowMs: Long): LevelUpDecision {
        if (stage == Stage.SYNTHESIS && scene == LevelUpScene.ANIMATION) return skip("跳过强化动画", nowMs)
        if (scene == LevelUpScene.OVERFLOW && (!stable || overflowClosed)) return Wait
        if (scene == LevelUpScene.OVERFLOW || scene == LevelUpScene.RESULT || scene == LevelUpScene.LIMIT_RESULT) {
            if (stage == Stage.SYNTHESIS) {
                completed++
                enter(Stage.RETURN, nowMs)
            }
            if (scene == LevelUpScene.OVERFLOW) {
                overflowClosed = true
                return Tap(LevelUpButton.CLOSE_OVERFLOW, "关闭经验溢出提示")
            }
            return skip("已强化 $completed 次，跳过结果", nowMs)
        }
        return if (stable && stage == Stage.RETURN) submit(scene, nowMs) else Wait
    }

    private fun ascensionResult(scene: LevelUpScene, stable: Boolean, nowMs: Long): LevelUpDecision {
        if (stage == Stage.ASCEND_MOVIE && scene == LevelUpScene.ANIMATION) return skip("跳过再临动画", nowMs)
        if (scene == LevelUpScene.ASCENSION_RESULT || scene == LevelUpScene.ASCENSION_DIALOGUE) {
            if (stage == Stage.ASCEND_MOVIE) enter(Stage.ASCEND_RETURN, nowMs)
            if (scene == LevelUpScene.ASCENSION_DIALOGUE) {
                if (dialogueTaps >= 2) return Wait
                return skip("加速再临对话", nowMs, limit = 6).also { if (it is Tap) dialogueTaps++ }
            }
            return skip("跳过灵基再临结果", nowMs, limit = 6)
        }
        if (stage == Stage.ASCEND_RETURN && stable && scene == LevelUpScene.BACK_TO_LEVEL) {
            enter(Stage.RESUME, nowMs)
            return Tap(LevelUpButton.BACK_TO_LEVEL, "灵基再临完成，返回从者强化")
        }
        return Wait
    }

    private fun enter(next: Stage, nowMs: Long) {
        stage = next
        enteredAt = nowMs
        skipCount = 0
    }

    private fun skip(status: String, nowMs: Long, limit: Int = 4): LevelUpDecision {
        if (skipCount >= limit || (skipCount > 0 && nowMs - lastSkipAt < 650L)) return Wait
        skipCount++
        lastSkipAt = nowMs
        return Tap(LevelUpButton.SKIP, status)
    }
}
