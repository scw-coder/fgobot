package fgobot.app

import fgobot.vision.BattleConfig
import fgobot.script.Cursor
import fgobot.script.Phase
import fgobot.script.QueueStep
import fgobot.script.expectationOf
import fgobot.vision.Scene
import fgobot.vision.SkillBarSnapshot

/** 只给本次从者技能紧随的加速步补充证据。其余操作仍用战场中央的稳定性判据。 */
internal class SkillReturnCheck private constructor(
    private val skill: QueueStep.TapSkill,
    private val speedUpIndex: Int,
    private val before: SkillBarSnapshot,
) {
    private var sawAnimation = false
    private var streak = 0

    fun observe(cursor: Cursor, scene: Scene, elapsedMs: Long, diff: Double, probes: FrameProbes): Int {
        if (cursor.index != speedUpIndex || cursor.phase == Phase.READY) return 0
        val step = cursor.current as? QueueStep.TapSpeedUp ?: return 0
        if (step.origin != skill.origin || elapsedMs >= expectationOf(step).timeoutMs) return 0
        if (scene == Scene.ANIMATING) sawAnimation = true

        val matches = sawAnimation && scene == Scene.SKILL_PHASE && elapsedMs >= BattleConfig.current.timing.skillCooldownCheckMs &&
            diff.isFinite() && probes.skillBar(skill.servant)?.confirmsUse(before, skill.slot) == true
        streak = if (matches) streak + 1 else 0
        return streak
    }

    companion object {
        fun prepare(tap: Cursor, skill: QueueStep.TapSkill, probes: FrameProbes): SkillReturnCheck? {
            val index = tap.index + if (skill.hasTarget) 2 else 1
            val next = tap.steps.getOrNull(index) as? QueueStep.TapSpeedUp ?: return null
            if (next.origin != skill.origin) return null
            val before = probes.skillBar(skill.servant) ?: return null
            return SkillReturnCheck(skill, index, before)
        }
    }
}
