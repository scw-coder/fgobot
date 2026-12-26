package fgobot.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.graphics.Color
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.isEmpty
import fgobot.script.Axis
import fgobot.script.AxisAction
import fgobot.script.AxisParser
import fgobot.script.PickRule
import fgobot.script.PickType
import fgobot.script.ServantRef
import fgobot.script.freeSlotProblems
import fgobot.script.isFree
import java.io.File
import java.io.IOException

/**
 * 轴编辑。
 *
 * ### 渲染方式：改一次、整页重建
 *
 * 全部编辑操作都是 `AxisDraft` 的纯函数，返回**新的** [Axis]。每次操作之后
 * 把整页重建（[render]）。回合与动作是个位数，重建的代价可以忽略，
 * 换来的是「界面永远等于 [axis] 的当前值」——没有增量更新那一类同步 bug。
 *
 * ### 界面结构是被 `AxisParser` 定死的
 *
 * 每回合恒为「技能区若干条 + 攻击(固定) + 恰好 3 个选卡槽」，所以界面里
 * **没有**「加攻击」「删攻击」「加选卡」这些按钮——它们对应的状态是非法的，
 * 压根不该能被表达出来。
 *
 * 先看牌（子项目 E）同理：每回合至多一个、开着就在最前，所以它是回合标题下的一个勾选框，
 * 不是技能区里能上下挪的一行。
 */
class AxisEditActivity : Activity() {

    private lateinit var store: AxisStore
    private lateinit var id: String
    private lateinit var axis: Axis
    private lateinit var container: LinearLayout
    private var draftFile: File? = null
    private val essencePicker by lazy { EssencePicker(this) }

    /**
     * 轴名输入框的引用。保存前要用它再取一次当前文本——见 [onSave] 的注释。
     */
    private var nameEdit: EditText? = null

    private val servants by lazy {
        parseServantIndex(openGameResource("servants.tsv").bufferedReader().use { it.readText() })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 目录名 "axes" 只该在 axisStoreIn 里出现一次：这里若自己拼 File(filesDir, "axes")，
        // 写错一个字符的症状是「这个界面看到空轴库」，排查很费时。
        store = axisStoreIn(filesDir)
        id = checkNotNull(intent.getStringExtra(EXTRA_ID)) { "没有传轴 id" }
        // 旧轴没有职介：名字只对应一种「职介[+星级]」的这里补上（决定 11），存盘时一并写回；
        // 已填的职介 / 星级 / 助战原样保留
        axis = savedInstanceState?.let(::restoreDraft) ?: autofillServants(store.load(id), servants)

        container = stack().apply { setPadding(px(12), px(4), px(12), px(18)) }
        val saveButton = Button(this).apply {
            styleAction(Ink.blue, Color.WHITE, 15)
            text = getString(R.string.axis_save)
            setPadding(px(19), 0, px(19), 0)
            setOnClickListener { onSave() }
        }
        setContentView(stack().apply {
            fitsSystemWindows = true
            append(pageHeading("编辑轴", saveButton).apply { setPadding(px(16), px(10), px(16), px(8)) })
            addView(ScrollView(context).apply { addView(container) }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        render()
    }

    /** 理由同 `AxisListActivity.onPause`：改了当前轴的名字，面板上那一行也要跟着变。 */
    override fun onPause() {
        super.onPause()
        OverlayService.notifyAxisLibraryChanged()
    }

    private fun render() {
        container.removeAllViews()

        val team = section()
        container.append(team)
        team.append(caption("轴名", 13, Ink.secondary, true))
        nameEdit = EditText(this).apply {
            background = surface(Ink.page, 10, Ink.border)
            setTextColor(Ink.navy)
            textSize = 16f
            setPadding(px(12), px(10), px(12), px(10))
            setText(axis.name)
            setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) axis = rename(axis, text.toString().trim().ifEmpty { axis.name })
            }
        }
        team.append(checkNotNull(nameEdit), 6)
        team.append(caption(getString(R.string.axis_team_header), 17, bold = true), 17)
        team.append(caption("按开战时的阵容填写首发三人。前后排共可指定一位助战。", 12, Ink.secondary), 2)
        axis.servants.sortedBy { it.pos }.forEach { s ->
            team.append(servantRow(s), 5)
        }
        team.append(benchControls(), 8)
        axis.supportRef?.let { s ->
            team.append(supportMinimumRow(s), 4)
            team.append(essencePicker.controls(s.essences, ::importEssences) { selection ->
                rememberName()
                axis = setSupportEssences(axis, s.pos, selection)
                render()
            }, 6)
        }
        axis.turns.indices.forEach { t -> container.append(turnView(t), 12) }
        container.append(Button(this).apply {
            styleAction(Color.WHITE)
            text = getString(R.string.axis_add_turn)
            setOnClickListener { axis = addTurn(axis, axis.turns.size); render() }
        }, 12)
    }

    private fun rememberName() {
        nameEdit?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != axis.name }?.let { axis = rename(axis, it) }
    }

    // 系统文件选择器在前台时，编辑器可能因旋转或内存压力被重建。
    override fun onSaveInstanceState(outState: Bundle) {
        rememberName()
        val draft = AxisParser.serialize(axis)
        // 一张模板约 6 KB，勾选多栏时整个草稿可能超出系统传递 Bundle 的容量。
        if (draft.length <= 100_000) {
            outState.putString(DRAFT, draft)
        } else {
            try {
                val file = draftFile ?: File.createTempFile("axis-draft-", ".json", cacheDir).also { draftFile = it }
                file.writeText(draft)
                outState.putString(DRAFT_FILE, file.name)
            } catch (_: IOException) {
                Toast.makeText(this, "草稿暂存失败，请及时保存", Toast.LENGTH_SHORT).show()
            }
        }
        super.onSaveInstanceState(outState)
    }

    private fun restoreDraft(state: Bundle): Axis? {
        state.getString(DRAFT)?.let { return AxisParser.parse(it) }
        val name = state.getString(DRAFT_FILE) ?: return null
        val file = File(cacheDir, name)
        draftFile = file
        return runCatching { AxisParser.parse(file.readText()) }.getOrElse {
            Toast.makeText(this, "草稿已失效，已恢复上次保存的轴", Toast.LENGTH_SHORT).show()
            null
        }
    }

    override fun onDestroy() {
        if (isFinishing) draftFile?.delete()
        super.onDestroy()
    }

    private fun importEssences() {
        rememberName()
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
        startActivityForResult(pick, PICK_ESSENCES)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_ESSENCES || resultCode != RESULT_OK) return
        val support = axis.supportRef ?: return
        essencePicker.importImage(data?.data ?: return) { picked ->
            axis = setSupportEssences(axis, support.pos, support.essences.withAddedEssences(picked))
            render()
        }
    }

    private fun section() = stack().apply {
        background = surface(Color.WHITE, 18, Ink.border)
        setPadding(px(12), px(14), px(12), px(12))
    }

    private fun row() = stack(true).apply { isBaselineAligned = false }

    private fun Button.fieldStyle(tint: Int = Ink.blue) {
        styleAction(if (tint == Ink.red) Ink.blush else Ink.sky, tint, 13, 44, 9)
        background = InsetDrawable(background, px(2), px(3), px(2), px(3))
        setPadding(px(4), 0, px(4), 0)
    }

    /**
     * 队伍的一行：位 / 名字（职介[·N★]）/ [职介] / 选从者 / 助战。
     *
     * 「职介」按钮只在这个名字名录里不止一种「职介[+星级]」时出现，只列实际有的组合（[servantOptions]）。
     * 改人、改职介一律走 [setServant]，名字、职介、星级一起写，不会留下上一位的职介。
     */
    private fun servantRow(s: ServantRef): LinearLayout = row().apply {
        orientation = LinearLayout.HORIZONTAL
        addView(caption("${s.pos}", 13, Ink.blue, true).apply {
            gravity = Gravity.CENTER
            background = surface(Ink.sky, 8)
        }, px(24), px(26))
        flex(stack().apply {
            setPadding(px(7), 0, px(4), 0)
            append(caption(if (s.isFree) getString(R.string.axis_free_slot) else s.label, 13))
            if (!s.isFree) append(caption(classLabel(s), 11, Ink.secondary))
        })
        val options = servantOptions(s.label, servants)
        if (options.size > 1) {
            addView(compactButton(getString(R.string.axis_pick_class)) { pickClass(s, options) })
        }
        addView(Button(this@AxisEditActivity).apply {
            fieldStyle()
            text = getString(R.string.axis_pick_servant)
            setOnClickListener { pickServant(s.pos) }
        })
        addView(CheckBox(this@AxisEditActivity).apply {
            textSize = 13f
            minimumHeight = px(42)
            text = getString(R.string.axis_support)
            // 先赋初值再挂监听，理由同先看牌的勾选框
            isChecked = s.support
            setOnCheckedChangeListener { _, checked ->
                rememberName()
                axis = setSupport(axis, s.pos, checked)
                render()
            }
        })
    }

    private fun benchControls(): LinearLayout = stack().apply {
        val bench = axis.benchSupport
        if (bench == null) {
            val current = axis.supportRef?.takeUnless { it.isFree }
            val label = if (current == null) "指定后排助战" else "将 ${current.pos} 号位助战移至后排"
            append(compactButton(label) {
                rememberName()
                pickBenchPosition { pos ->
                    if (current == null) {
                        chooseServant("候补 ${pos - 3} 选助战") { setBenchSupport(axis, pos, it, servants) }
                    } else {
                        // 选好真实首发后再一起提交，取消任一弹窗都不会丢掉原来的助战要求。
                        chooseServant("选择 ${current.pos} 号位的首发从者") {
                            setServant(moveSupportToBench(axis, pos), current.pos, it, servants)
                        }
                    }
                }
            })
            return@apply
        }

        background = surface(Ink.page, 12, Ink.border)
        setPadding(px(9), px(6), px(9), px(9))
        val slot = bench.pos - 3
        append(row().apply {
            flex(caption("后排助战", 15, bold = true))
            addView(compactButton("候补 $slot · 编队 ${bench.pos}") {
                rememberName()
                pickBenchPosition { pos ->
                    axis = moveSupportToBench(axis, pos)
                    render()
                }
            })
            addView(compactButton("清除") {
                rememberName()
                axis = clearBenchSupport(axis)
                render()
            })
        })
        append(row().apply {
            flex(caption("${bench.label}（${classLabel(bench)}）", 14, Ink.blue, true))
            val options = servantOptions(bench.label, servants)
            if (options.size > 1) addView(compactButton(getString(R.string.axis_pick_class)) { pickClass(bench, options) })
            addView(compactButton(getString(R.string.axis_pick_servant)) {
                rememberName()
                chooseServant("候补 $slot 选助战") { setServant(axis, bench.pos, it, servants) }
            })
        })
        val swap = axis.turns.asSequence().flatMap { it.actions }.filterIsInstance<AxisAction.OrderChange>()
            .firstOrNull { it.bench == slot }
        val hint = if (swap == null) {
            "当前没有换入该位置的动作，需要上场时请设置「换人」。"
        } else {
            "换入后，技能和选卡仍填 ${swap.field} 号位。"
        }
        append(caption("请在游戏中把助战放在候补 $slot。$hint", 12, Ink.secondary), 3)
    }

    private fun pickBenchPosition(onPick: (Int) -> Unit) {
        val labels = (4..6).map { "候补 ${it - 3}（编队第 $it 位）" }
        AlertDialog.Builder(this)
            .setTitle("助战在游戏中的位置")
            .setItems(labels.toTypedArray()) { _, i -> onPick(i + 4) }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * 勾了助战的那位下面多一行：「冠位」勾选框（要求借冠位从者，[setSupportGrand]），「等级」「宝具」两个按钮各弹单选（决定 12），
     * 按钮上显示当前值。取消勾选或把助战改给别人时，[setSupport] 清掉原来那位的这几项，这一行随之消失。
     */
    private fun supportMinimumRow(s: ServantRef): LinearLayout = row().apply {
        orientation = LinearLayout.HORIZONTAL
        addView(caption(getString(R.string.axis_support_minimum), 12, Ink.secondary))
        addView(CheckBox(this@AxisEditActivity).apply {
            textSize = 13f
            minimumHeight = px(42)
            text = getString(R.string.axis_support_grand)
            // 先赋初值再挂监听，理由同先看牌的勾选框
            isChecked = s.grand
            setOnCheckedChangeListener { _, checked -> axis = setSupportGrand(axis, s.pos, checked); render() }
        })
        addView(compactButton(getString(R.string.axis_min_level) + " " + minimumText(s.minLevel)) {
            pickMinimum(getString(R.string.axis_min_level), SUPPORT_MIN_LEVEL_CHOICES, s.minLevel) { v ->
                setSupportMinimum(axis, s.pos, v, s.minNp)
            }
        })
        addView(compactButton(getString(R.string.axis_min_np) + " " + minimumText(s.minNp)) {
            pickMinimum(getString(R.string.axis_min_np), SUPPORT_MIN_NP_CHOICES, s.minNp) { v ->
                setSupportMinimum(axis, s.pos, s.minLevel, v)
            }
        })
    }

    /** 「不限」「≥100」：按钮上的当前值与单选的选项同一写法。 */
    private fun minimumText(value: Int?): String = value?.let { "≥$it" } ?: getString(R.string.axis_min_unset)

    /**
     * 弹单选选下限，当前值预先勾上（手写 JSON 里不在选项里的值，比如 95，一项都不勾）；选了别的就用 [apply] 改轴。
     * 同 [pickClass] 的写法。
     */
    private fun pickMinimum(title: String, choices: List<Int?>, current: Int?, apply: (Int?) -> Axis) {
        val checked = choices.indexOf(current)
        val labels = choices.map(::minimumText)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.axis_min_title, title))
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                if (which != checked) {
                    axis = apply(choices[which])
                    render()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun classLabel(s: ServantRef): String {
        val cls = s.cls ?: return getString(R.string.axis_class_unset)
        return cls.cn + (s.rarity?.let { " · $it★" } ?: "")
    }

    /**
     * 弹单选切换职介[+星级]；当前那一项预先勾上。「当前」按 [setServant] 会写出的职介 / 星级精确比较：
     * 手写 JSON 里该填星级却没填的，一项都不勾——否则那一项选了等于没选，星级永远补不上。
     */
    private fun pickClass(s: ServantRef, options: List<ServantEntry>) {
        val current = options.indexOfFirst {
            it.cls == s.cls && (if (rarityNeeded(it, servants)) it.rarity else null) == s.rarity
        }
        AlertDialog.Builder(this)
            .setTitle("位 ${s.pos} 选职介")
            .setSingleChoiceItems(options.map { choiceLabel(it, servants) }.toTypedArray(), current) { dialog, which ->
                dialog.dismiss()
                if (which != current) {
                    axis = setServant(axis, s.pos, options[which], servants)
                    render()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun turnView(t: Int): LinearLayout = section().apply {
        val skills = skillActionsOf(axis, t)
        append(row().apply {
            flex(caption("回合 ${t + 1}", 18, Ink.navy, true).apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(symbol(Glyph.COMPASS, 0xffd49720.toInt()), null, null, null)
                compoundDrawablePadding = px(7)
            })
            if (skills.size > 1) addView(caption("长按整行拖动排序", 12, Ink.secondary))
        })
        addView(CheckBox(this@AxisEditActivity).apply {
            textSize = 13f
            minimumHeight = px(42)
            text = getString(R.string.axis_peek_cards)
            // 先赋初值再挂监听：反过来的话赋初值就会回调一次，平白重建一遍整页
            isChecked = hasPeekCards(axis, t)
            setOnCheckedChangeListener { _, checked -> axis = setPeekCards(axis, t, checked); render() }
        })

        // 每回合独立排序，行号与 skillActionsOf 一致，不含先看牌和攻击选卡。
        val list = SkillActionList(context) { from, to -> moveSkill(t, from, to) }
        skills.forEachIndexed { i, a -> list.addView(skillRow(t, i, a, skills.size)) }
        append(list)

        append(row().apply {
            fun addAction(label: Int, action: AxisAction) {
                flex(Button(context).apply {
                    styleAction(Color.WHITE, Ink.blue, 13, 40, 10)
                    text = getString(label)
                    setPadding(px(2), 0, px(2), 0)
                    setOnClickListener {
                        rememberName()
                        axis = addSkillAction(axis, t, action)
                        render()
                    }
                }, gap = if (isEmpty()) 0 else 6)
            }
            addAction(R.string.axis_add_skill, AxisAction.Skill(servant = 1, slot = 1))
            addAction(R.string.axis_add_master, AxisAction.MasterSkill(slot = 1))
            addAction(R.string.axis_add_order_change, AxisAction.OrderChange(field = 1, bench = 1))
        }, 8)

        append(caption("攻击选卡", 15, bold = true), 14)

        cardSlotsOf(axis, t).forEachIndexed { i, a -> addView(cardRow(t, i, a)) }

        if (axis.turns.size > 1) append(Button(this@AxisEditActivity).apply {
            styleAction(Ink.blush, Ink.red, 13, 40)
            text = getString(R.string.axis_del_turn)
            setOnClickListener { axis = removeTurn(axis, t); render() }
        }, 10)
    }

    private fun compactButton(label: String, onClick: () -> Unit) =
        Button(this).apply {
            text = label
            fieldStyle(if (label == "×") Ink.red else Ink.blue)
            minimumWidth = px(if (label == "×") 40 else 43)
            setOnClickListener { onClick() }
        }

    private fun moveSkill(turn: Int, from: Int, to: Int) {
        rememberName()
        axis = moveSkillAction(axis, turn, from, to)
        render()
    }

    /** 固定三列，技能和换人的参数与名称一起显示。 */
    private fun skillRow(t: Int, i: Int, a: AxisAction, count: Int): LinearLayout = row().apply {
        if (count > 1) {
            addView(icon(Glyph.GRIP, Ink.secondary).apply {
                contentDescription = "第 ${i + 1} 步，长按拖动排序"
                // 读屏用户仍可从无障碍操作菜单逐步移动。
                fun moveAction(label: String, destination: Int) {
                    ViewCompat.addAccessibilityAction(this, label) { _, _ ->
                        moveSkill(t, i, destination)
                        true
                    }
                }
                if (i > 0) moveAction("上移", i - 1)
                if (i < count - 1) moveAction("下移", i + 1)
            }, px(28), px(44))
        }

        fun update(action: AxisAction) {
            rememberName()
            axis = replaceSkill(t, i, action)
            render()
        }
        fun field(label: String, value: Int, change: (Int) -> AxisAction) {
            addView(chooser((1..3).map { "$label $it" }, value - 1) { update(change(it + 1)) })
        }
        fun target(value: Int?, change: (Int?) -> AxisAction) {
            addView(chooser(TARGETS, value ?: 0) { index ->
                update(change(if (index == 0) null else index))
            })
        }
        fun fixed(label: String) {
            flex(caption(label, 14, Ink.navy, true).apply { gravity = Gravity.CENTER })
        }

        when (a) {
            is AxisAction.Skill -> {
                field("从者", a.servant) { a.copy(servant = it) }
                field("技能", a.slot) { a.copy(slot = it) }
                target(a.target) { a.copy(target = it) }
            }
            is AxisAction.MasterSkill -> {
                fixed("御主")
                field("技能", a.slot) { a.copy(slot = it) }
                target(a.target) { a.copy(target = it) }
            }
            is AxisAction.OrderChange -> {
                fixed("换人")
                field("场上", a.field) { a.copy(field = it) }
                field("候补", a.bench) { a.copy(bench = it) }
            }
            else -> error("未知的技能区操作 $a")
        }
        addView(compactButton("×") {
            rememberName()
            axis = removeSkillAction(axis, t, i)
            render()
        }.apply { contentDescription = "删除第 ${i + 1} 步" })
    }

    /**
     * 一个选卡槽：宝具(从者) 或 卡型 或 卡位。槽数恒为 3，只能改内容。
     *
     * 按卡型的那一槽（子项目 E，E spec E3）：主规则一行「卡型 + 从者」，下面逐条列出「否则」
     * （卡型 + 从者 + ×），末尾「+ 否则」。按卡位与宝具的行不变。
     *
     * 改按卡型的槽一律走 AxisDraft 的 `withType` / `withServant` / `withOrElse` / `withCardKind`，
     * **不在这里新建 `Pick`**：新建会把这个控件没管到的字段丢掉——Task 4 遗留的 bug 就是改卡型
     * 时新建了 `Pick(type = …)`，主 C 的从者与「否则」跟着没了。
     */
    private fun cardRow(t: Int, i: Int, a: AxisAction): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val setSlot = { action: AxisAction -> axis = setCardSlot(axis, t, i, action); render() }

        addView(row().apply {
            orientation = LinearLayout.HORIZONTAL
            addView(caption("卡 ${i + 1}", 12, Ink.secondary), px(30), WRAP)
            addView(chooser(CardKind.entries.map(::cardKindLabel), cardKindOf(a).ordinal) { v ->
                setSlot(withCardKind(a, CardKind.entries[v]))
            })
            when (a) {
                is AxisAction.PickNoble ->
                    addView(chooser(listOf("从者 1", "从者 2", "从者 3"), a.servant - 1) { v ->
                        setSlot(AxisAction.PickNoble(servant = v + 1))
                    })
                // 按卡位的 pick 不会带从者与「否则」（AxisParser 不收），新建不丢东西
                is AxisAction.Pick -> if (a.slot != null) {
                    addView(chooser((1..5).map { "卡位$it" }, a.slot!! - 1) { v ->
                        setSlot(AxisAction.Pick(slot = v + 1))
                    })
                } else {
                    addView(typeChooser(a.type ?: PickType.ANY) { setSlot(withType(a, it)) })
                    addView(servantChooser(a.servant) { setSlot(withServant(a, it)) })
                }
                else -> Unit
            }
        })

        if (a !is AxisAction.Pick || a.slot != null) return@apply
        val setRules = { rules: List<PickRule> -> setSlot(withOrElse(a, rules)) }
        a.orElse.forEachIndexed { j, r ->
            fun replaced(rule: PickRule) = a.orElse.mapIndexed { k, old -> if (k == j) rule else old }
            addView(row().apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(px(30), 0, 0, 0)
                addView(caption(getString(R.string.axis_or_else), 12, Ink.secondary), px(30), WRAP)
                addView(typeChooser(r.type) { setRules(replaced(r.copy(type = it))) })
                addView(servantChooser(r.servant) { setRules(replaced(r.copy(servant = it))) })
                addView(compactButton("×") {
                    setRules(a.orElse.filterIndexed { k, _ -> k != j })
                })
            })
        }
        addView(Button(this@AxisEditActivity).apply {
            styleAction(Color.TRANSPARENT, Ink.blue, 13, 38)
            text = getString(R.string.axis_add_or_else)
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = px(30) }
            setOnClickListener { setRules(a.orElse + PickRule(PickType.ANY)) }
        })
    }

    /** 卡型选择器：BUSTER / ARTS / QUICK / ANY。主规则与「否则」共用。 */
    private fun typeChooser(type: PickType, onPick: (PickType) -> Unit): Button =
        chooser(PickType.entries.map { it.name }, type.ordinal) { v -> onPick(PickType.entries[v]) }

    /** 从者选择器：任意从者 / 1 / 2 / 3，对应 `null` / 场上位置 1..3。主规则与「否则」共用。 */
    private fun servantChooser(servant: Int?, onPick: (Int?) -> Unit): Button =
        chooser(listOf(getString(R.string.axis_any_servant), "从者 1", "从者 2", "从者 3"), servant ?: 0) { v ->
            onPick(if (v == 0) null else v)
        }

    private fun replaceSkill(t: Int, i: Int, action: AxisAction): Axis =
        addSkillActionAt(removeSkillAction(axis, t, i), t, i, action)

    /** 在技能区的指定位置插一条：先追加到末尾再移到位。复用已测过的两个操作，不新写下标逻辑。 */
    private fun addSkillActionAt(a: Axis, t: Int, at: Int, action: AxisAction): Axis {
        val appended = addSkillAction(a, t, action)
        val last = skillActionsOf(appended, t).size - 1
        return if (last == at) appended else moveSkillAction(appended, t, last, at)
    }

    private fun pickServant(pos: Int) {
        rememberName()
        chooseServant("位 $pos 选从者", onFree = { clearServant(axis, pos) }) {
            setServant(axis, pos, it, servants)
        }
    }

    private fun chooseServant(title: String, onFree: (() -> Axis)? = null, onPick: (ServantEntry) -> Axis) {
        val input = EditText(this).apply { hint = "搜名字或别名，如：杀狐 / 盾娘 / 所长" }
        val list = android.widget.ListView(this)
        var shown: List<ServantEntry> = emptyList()
        fun refresh() {
            shown = searchServants(input.text.toString(), servants).take(50)
            // 「名字（职介[·N★]）」：同名不同职介的不再显示成一模一样的两行（决定 11）
            list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, shown.map { choiceLabel(it, servants) })
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) = refresh()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        })
        refresh()
        val builder = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(input)
                addView(list)
            })
            .setNegativeButton("取消", null)
        if (onFree != null) {
            builder.setNeutralButton(getString(R.string.axis_free_slot)) { _, _ ->
                axis = onFree()
                render()
            }
        }
        val dialog = builder.create()
        list.setOnItemClickListener { _, _, position, _ ->
            axis = onPick(shown[position])
            dialog.dismiss()
            render()
        }
        dialog.show()
    }

    private fun onSave() {
        nameEdit?.let { edit ->
            axis = rename(axis, edit.text.toString().trim().ifEmpty { axis.name })
        }
        // 给留空的位置写了动作：不挡保存（可能是先写动作、待会儿再选人），但说清楚开跑时会被拒绝
        val problems = freeSlotProblems(axis)
        if (problems.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("这条轴现在不能跑")
                .setMessage(problems.joinToString("\n") + "\n\n给这一位选从者，或删掉这些动作；不改的话开跑时会被拒绝。")
                .setPositiveButton("仍然保存") { _, _ -> save() }
                .setNegativeButton("返回修改", null)
                .show()
            return
        }
        save()
    }

    private fun save() {
        try {
            store.save(id, axis)
            Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
            finish()
        } catch (e: Exception) {
            AlertDialog.Builder(this)
                .setTitle("保存失败（这是编辑器的 bug）")
                .setMessage(e.message ?: e.toString())
                .setPositiveButton("知道了", null)
                .show()
        }
    }

    private fun chooser(items: List<String>, selected: Int, onPick: (Int) -> Unit): Button {
        val initial = selected.coerceIn(0, items.size - 1)
        return Button(this).apply {
            text = items[initial]
            isAllCaps = false
            fieldStyle()
            setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            setSingleLine()
            // 等分剩余宽度：为拖动图标和删除按钮留出空间。
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
            setOnClickListener {
                AlertDialog.Builder(this@AxisEditActivity)
                    .setSingleChoiceItems(items.toTypedArray(), initial) { dialog, which ->
                        dialog.dismiss()
                        // 选回原值就什么都不做——省掉一次整页重建。
                        if (which != initial) onPick(which)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
    }

    /** 选卡槽写法选择器上的字。`when` 穷尽 [CardKind]，加一种写法时编译器会逼着补上。 */
    private fun cardKindLabel(kind: CardKind): String = when (kind) {
        CardKind.NOBLE -> "宝具"
        CardKind.BY_TYPE -> "按卡型"
        CardKind.BY_SLOT -> "按卡位"
    }

    companion object {
        const val EXTRA_ID = "axis_id"
        private const val DRAFT = "axis_draft"
        private const val DRAFT_FILE = "axis_draft_file"
        private const val PICK_ESSENCES = 31
        private val TARGETS = listOf("无目标", "目标 1", "目标 2", "目标 3")
        private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
    }
}
