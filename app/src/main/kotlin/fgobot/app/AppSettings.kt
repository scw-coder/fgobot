package fgobot.app

import android.content.Context
import androidx.core.content.edit
import fgobot.vision.Apple

object AppSettings {

    private const val PREFS = "fgobot_settings"
    private const val KEY_SKILL_SPEED_UP = "skill_speed_up"
    private const val KEY_SESSION_RUNS = "session_runs"
    private const val KEY_SESSION_APPLE = "session_apple"
    private const val KEY_SESSION_REFILL_LIMIT = "session_refill_limit"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 「技能加速」开没开；从没设过（含首次安装）时为 true。 */
    fun skillSpeedUp(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_SKILL_SPEED_UP, true)

    /** 写入「技能加速」开关（`MainActivity` 的勾选框勾一下就调一次），异步落盘。 */
    fun setSkillSpeedUp(ctx: Context, on: Boolean) {
        prefs(ctx).edit { putBoolean(KEY_SKILL_SPEED_UP, on) }
    }

    /** 上次开跑填的局数（1..99，含首局）；默认 1。 */
    fun sessionRuns(ctx: Context): Int = prefs(ctx).getInt(KEY_SESSION_RUNS, 1)

    fun setSessionRuns(ctx: Context, runs: Int) {
        prefs(ctx).edit { putInt(KEY_SESSION_RUNS, runs) }
    }

    /** 上次选的果实；`null` = 不吃（默认）。存枚举名，认不出的旧值也当不吃。 */
    fun sessionApple(ctx: Context): Apple? =
        prefs(ctx).getString(KEY_SESSION_APPLE, null)?.let { name -> Apple.entries.firstOrNull { it.name == name } }

    fun setSessionApple(ctx: Context, apple: Apple?) {
        prefs(ctx).edit { putString(KEY_SESSION_APPLE, apple?.name) }
    }

    /** 上次填的补体力次数上限（0..99）；默认 0。 */
    fun sessionRefillLimit(ctx: Context): Int = prefs(ctx).getInt(KEY_SESSION_REFILL_LIMIT, 0)

    fun setSessionRefillLimit(ctx: Context, limit: Int) {
        prefs(ctx).edit { putInt(KEY_SESSION_REFILL_LIMIT, limit) }
    }
}
