package fgobot.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : Activity() {
    private lateinit var hint: TextView
    private lateinit var accessibilityHint: TextView
    private lateinit var axisName: TextView
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = stack().apply { setPadding(px(20), px(16), px(20), px(18)) }
        status = caption("", 12).apply { setPadding(px(11), px(6), px(11), px(6)) }
        page.append(stack(true).apply {
            addView(icon(Glyph.COMPASS, Ink.gold, 25).apply {
                background = surface(Ink.blue, 12)
            }, px(38), px(38))
            flex(caption(getString(R.string.app_name), 21, bold = true), gap = 11)
            addView(status)
        })
        page.append(axisCard(), 21)
        page.append(caption("运行权限", 16, bold = true), 23)
        hint = caption("", 13)
        accessibilityHint = caption("", 13)
        page.append(stack().apply {
            background = surface(Color.WHITE, 18, Ink.border)
            append(setting(Glyph.WINDOWS, "悬浮窗", "显示观察状态和跑轴控制", hint, ::requestOverlayPermission))
            addView(android.view.View(context).apply { setBackgroundColor(Ink.border) },
                LinearLayout.LayoutParams(-1, px(1)).apply { marginStart = px(66); marginEnd = px(16) })
            append(setting(Glyph.PERSON, "无障碍服务", "按预设轴执行点击和滑动", accessibilityHint, ::requestAccessibilityPermission))
        }, 10)
        page.append(caption("战斗设置", 16, bold = true), 21)
        val speed = Switch(this).apply {
            contentDescription = getString(R.string.skill_speed_up)
            isChecked = AppSettings.skillSpeedUp(this@MainActivity)
            setOnCheckedChangeListener { _, on -> AppSettings.setSkillSpeedUp(this@MainActivity, on) }
        }
        page.append(stack().apply {
            background = surface(Color.WHITE, 18, Ink.border)
            append(setting(Glyph.SPEED, getString(R.string.skill_speed_up), "下次跑轴时生效", speed) { speed.toggle() })
        }, 10)
        page.append(stack(true).apply {
            flex(Button(context).apply {
                styleAction(Ink.blue, Color.WHITE, 16, 54, 16)
                text = getString(R.string.start_observe)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setOnClickListener { startObserving() }
            }, 2.1f)
            flex(Button(context).apply {
                styleAction(Color.WHITE, Ink.secondary, 15, 54, 16)
                text = getString(R.string.stop_observe)
                setOnClickListener {
                    OverlayService.stop(this@MainActivity)
                    postDelayed({ refreshStatus() }, 350)
                }
            }, gap = 12)
        }, 26)
        page.append(stack(true).apply {
            flex(caption("v${BuildConfig.VERSION_NAME}  ·  ${BuildConfig.BUILD_ID}  ·  ${BuildConfig.BUILD_TIME}", 11, Ink.secondary))
            addView(Button(context).apply {
                styleAction(Color.TRANSPARENT, Ink.blue, 14, 48, 10)
                text = getString(R.string.update_app)
                setOnClickListener { confirmUpdate() }
            })
        }, 10)
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(page)
        })
        requestNotificationPermissionIfNeeded()
    }

    private fun confirmUpdate() {
        AlertDialog.Builder(this)
            .setTitle(R.string.update_title)
            .setMessage(getString(R.string.update_message, BuildConfig.VERSION_NAME))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.update_confirm) { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(LATEST_RELEASE)))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this, R.string.update_no_browser, Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }

    private fun axisCard() = stack().apply {
        background = ripple(checkNotNull(ContextCompat.getDrawable(context, R.drawable.axis_sky)))
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, px(21).toFloat())
            }
        }
        clipToOutline = true
        setPadding(px(19), px(18), px(16), px(18))
        addView(caption("当前预设轴", 13, Color.WHITE).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(symbol(Glyph.LAYERS, Ink.gold, 17), null, null, null)
            compoundDrawablePadding = px(7)
        })
        axisName = caption("", 21, Color.WHITE, true).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, 0, px(65), 0)
        }
        append(axisName, 10)
        addView(caption(getString(R.string.axis_list_entry), 13, Ink.blue, true).apply {
            background = surface(Color.WHITE, 10)
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, symbol(Glyph.NEXT, Ink.blue, 14), null)
            compoundDrawablePadding = px(5)
            setPadding(px(12), px(8), px(9), px(8))
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(20) })
        setOnClickListener { startActivity(Intent(this@MainActivity, AxisListActivity::class.java)) }
    }

    private fun setting(glyph: Glyph, title: String, note: String, action: android.view.View, click: () -> Unit) =
        stack(true).apply {
            background = ripple(surface(Color.TRANSPARENT, 16))
            setPadding(px(14), px(15), px(14), px(15))
            addView(icon(glyph).apply { background = surface(Ink.sky, 12) }, px(39), px(39))
            flex(stack().apply {
                append(caption(title, 15, bold = true))
                append(caption(note, 12, Ink.secondary), 3)
            }, gap = 12)
            addView(action)
            setOnClickListener { click() }
        }

    override fun onResume() {
        super.onResume()
        val store = axisStoreIn(filesDir)
        axisName.text = store.currentId()?.let { id ->
            runCatching { store.load(id).name }.getOrDefault("当前轴无法读取")
        } ?: "尚未选择预设轴"
        showPermission(hint, hasOverlayPermission(), "已授权", R.string.grant_overlay)
        showPermission(accessibilityHint, isInjectServiceEnabled(this), getString(R.string.accessibility_on), R.string.grant_accessibility)
        refreshStatus()
    }

    private fun refreshStatus() {
        val active = OverlayService.instance != null
        status.text = if (active) "●  服务运行中" else "●  待机"
        status.setTextColor(if (active) Ink.blue else Ink.secondary)
        status.background = surface(if (active) Ink.sky else Color.WHITE, 16, Ink.border)
    }

    private fun showPermission(label: TextView, granted: Boolean, done: String, action: Int) {
        label.text = if (granted) done else getString(action)
        label.setTextColor(Ink.blue)
        label.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (granted) symbol(Glyph.CHECK, Ink.blue, 15) else null, null,
            if (granted) null else symbol(Glyph.NEXT, Ink.blue, 15), null,
        )
        label.compoundDrawablePadding = px(3)
    }

    private fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(this)

    /**
     * Android 13（API 33）起 POST_NOTIFICATIONS 是运行时权限，默认拒绝且系统不会自动弹窗。
     * 不申请的话，`OverlayService` 的前台服务通知会静默不出现——服务本身仍能正常起来，
     * 只是用户看不到那个常驻通知图标，容易被误判成 bug。
     */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) return
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
    }

    private fun requestOverlayPermission() {
        startActivity(
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName"),
            )
        )
    }

    private fun requestAccessibilityPermission() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    /**
     * targetSdk 34+ 起，mediaProjection 类型的前台服务要求：必须先由 Activity 通过
     * `createScreenCaptureIntent()` 拿到用户的投屏同意，才能启动该服务并调用
     * `startForeground()`——顺序反了会在 `startForeground()` 处直接抛
     * `SecurityException` 崩溃。因此这里只申请同意、不直接启动服务；
     * 真正启动服务放到 [onActivityResult] 拿到 `RESULT_OK` 之后。
     */
    private fun startObserving() {
        if (!hasOverlayPermission()) {
            Toast.makeText(this, R.string.need_overlay_permission, Toast.LENGTH_SHORT).show()
            return
        }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    @Deprecated("startActivityForResult 已废弃，但 Activity 基类下这是最直接的写法")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "截屏授权被拒绝", Toast.LENGTH_SHORT).show()
            return
        }
        // 走到这里，用户同意已经拿到——现在启动服务是安全的。
        OverlayService.startWithProjection(this, resultCode, data)
        moveTaskToBack(true)
    }

    private companion object {
        const val LATEST_RELEASE = "https://github.com/scw-coder/fgobot/releases/latest"
        const val REQUEST_NOTIFICATIONS = 1001
        const val REQ_CAPTURE = 1002
    }
}
