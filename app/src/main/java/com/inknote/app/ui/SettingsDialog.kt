package com.inknote.app.ui

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.*
import android.widget.*
import android.widget.LinearLayout.LayoutParams as Box
import androidx.appcompat.widget.AppCompatCheckBox
import com.inknote.app.Prefs
import com.inknote.app.R
import com.inknote.app.data.LanSync
import com.inknote.app.ink.Tool

internal enum class SettingsPage(val label:String,val short:String,val icon:Int) {
    LOOK("主题与配色","主题",R.drawable.ic_palette),
    RACK("笔栏布局","笔栏",R.drawable.ic_case),
    PEN("手写笔","书写",R.drawable.ic_pen),
    GESTURE("手势与辅助","手势",R.drawable.ic_hand),
    SPLIT("分屏与同步","分屏",R.drawable.ic_split)
}

internal enum class PreferenceChange { DOCK, RACK, ORDER, INK, INPUT, SPLIT, SYNC }

internal class SettingsDialog(
    private val host:AppearanceActivity,
    private var page:SettingsPage,
    private val ink:IntArray?,
    private val changed:(PreferenceChange)->Unit
) : Dialog(host) {
    private fun dp(n:Int)=UiKit.dp(context,n.toFloat())
    private fun color(id:Int)=Palette.current[id]
    private val brand get()=color(R.color.brand)
    private val tone get()=color(R.color.icon)
    private var compact=false
    private var columns=3
    private var selectedTool=-1
    private var selectedInk=-1
    private var fullWidth=0
    private var fullHeight=0
    private lateinit var scroll:ScrollView
    private lateinit var content:LinearLayout
    private val container=FrameLayout(context)
    private val resize=View.OnLayoutChangeListener { _,l,t,r,b,ol,ot,or,ob ->
        if(r-l!=or-ol || b-t!=ob-ot) sizeToHost()
    }
    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setContentView(container)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.setDimAmount(.28f)
        setCanceledOnTouchOutside(true)
    }
    override fun onStart() {
        super.onStart()
        host.window.decorView.addOnLayoutChangeListener(resize)
        sizeToHost()
    }
    override fun onStop() {
        host.window.decorView.removeOnLayoutChangeListener(resize)
        super.onStop()
    }
    private fun sizeToHost() {
        val cfg=host.resources.configuration
        val w=dp(cfg.screenWidthDp).coerceAtMost(host.window.decorView.width.takeIf { it>0 } ?: Int.MAX_VALUE)
        val h=dp(cfg.screenHeightDp).coerceAtMost(host.window.decorView.height.takeIf { it>0 } ?: Int.MAX_VALUE)
        if (w==fullWidth && h==fullHeight) return
        fullWidth=w;fullHeight=h
        compact=w<dp(720) || h<dp(430)
        val width=minOf(dp(894),w-dp(if(compact) 16 else 56))
        val height=minOf(dp(if(compact) 692 else 612),h-dp(if(compact) 32 else 72))
        columns=if(width<dp(506)) 2 else 3
        window?.setLayout(width.coerceAtLeast(dp(260)),height.coerceAtLeast(dp(210)))
        render()
    }
    private fun line(vertical:Boolean=false)=LinearLayout(context).apply {
        orientation=if(vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if(!vertical) gravity=Gravity.CENTER_VERTICAL
    }
    private fun textView(value:String,sp:Int,bold:Boolean=false,col:Int=tone)=TextView(context).apply {
        text=value
        textSize=sp.toFloat()
        setTextColor(col)
        paint.isFakeBoldText=bold
        includeFontPadding=false
        gravity=Gravity.CENTER_VERTICAL
    }
    private fun LinearLayout.append(v:View, width:Int=-1, height:Int=-2, weight:Float=0f, gap:Int=0) {
        addView(v,Box(width,height,weight).apply { topMargin=dp(gap) })
    }
    private fun bg(fill:Int,corner:Int=14,border:Int=Color.TRANSPARENT,width:Int=0)=
        UiKit.roundBg(fill,dp(corner).toFloat(),border,dp(width))

    private fun render(keepY:Boolean=false) {
        val pos=if(keepY && ::scroll.isInitialized) scroll.scrollY else 0
        container.removeAllViews()
        container.clipToOutline=true
        container.background=bg(color(R.color.bar),if(compact) 18 else 24)
        val shell=line(compact)
        container.addView(shell,FrameLayout.LayoutParams(-1,-1))
        val nav=line(!compact)
        val body=line(true)
        val heading=line()
        val gutter=if(compact) 16 else 28
        heading.setPadding(dp(gutter),0,dp(gutter-2),0)
        heading.append(textView(if(compact) "设置" else page.label,if(compact) 19 else 21,true),0,-2,1f)
        val done=host.command("完成") { dismiss() }.apply {
            setTextColor(color(R.color.bar))
            background=UiKit.rippleRound(context,brand,22f)
            minHeight=dp(36)
        }
        heading.append(done,dp(70),dp(36))
        nav.setBackgroundColor(color(R.color.sidebar))
        if(compact) {
            shell.append(heading,-1,dp(58))
            shell.append(nav,-1,dp(48))
        } else {
            nav.setPadding(dp(13),0,dp(13),dp(14))
            shell.append(nav,dp(188),-1)
            nav.append(textView("设置",21,true).apply {setPadding(dp(16),0,0,0)},-1,dp(76))
            body.append(heading,-1,dp(76))
        }
        for (entry in SettingsPage.entries) {
            val on=page==entry
            val button=host.command(if(compact) entry.short else entry.label,if(compact) 0 else entry.icon) {
                if(page!=entry) {
                    page=entry; selectedTool=-1; selectedInk=-1
                    render()
                }
            }.apply {
                contentDescription=entry.label
                isSelected=on
                textSize=if(compact) 13f else 14f
                paint.isFakeBoldText=on
                setTextColor(if(on) brand else tone)
                compoundDrawables.filterNotNull().forEach { it.setTint(currentTextColor) }
                compoundDrawablePadding=dp(11)
                setPadding(if(compact) 0 else dp(15),0,0,0)
                gravity=Gravity.CENTER_VERTICAL or if(compact) Gravity.CENTER_HORIZONTAL else Gravity.START
                background=UiKit.rippleRound(context,if(on) color(R.color.tool_sel) else Color.TRANSPARENT,12f)
            }
            if(compact) nav.append(button,0,dp(40),1f)
            else nav.append(button,-1,dp(46),gap=5)
        }
        if(compact) shell.append(body,-1,0,1f) else shell.append(body,0,-1,1f)
        scroll=ScrollView(context).apply {
            isFillViewport=true
            overScrollMode=View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        body.append(scroll,-1,0,1f)
        content=line(true).apply { setPadding(dp(gutter),dp(if(compact) 17 else 4),dp(gutter),dp(22)) }
        scroll.addView(content,FrameLayout.LayoutParams(-1,-2))
        when(page) {
            SettingsPage.LOOK -> appearance()
            SettingsPage.RACK -> rack()
            SettingsPage.PEN -> pen()
            SettingsPage.GESTURE -> gestures()
            SettingsPage.SPLIT -> split()
        }
        if(pos>0) scroll.post { scroll.scrollTo(0,pos) }
    }
    private fun caption(title:String,gap:Int=0) {
        content.append(textView(title,13,true,brand),gap=gap)
    }
    private fun hint(info:String,gap:Int=5) {
        content.append(textView(info,13,false,color(R.color.icon_dim)).apply { setLineSpacing(dp(2).toFloat(),1f) },gap=gap)
    }
    private fun tile(on:Boolean,click:()->Unit)=line(true).apply {
        isSelected=on
        background=UiKit.rippleRound(context, color(R.color.bar),14f,if(on) brand else color(R.color.bar_line),if(on) 2f else 1f)
        setOnClickListener { click() }
        setPadding(dp(7),dp(7),dp(7),dp(6))
    }
    private fun grid(count:Int,perRow:Int,gap:Int=12,build:(Int)->View) {
        for(start in 0 until count step perRow) {
            val row=line()
            content.append(row,gap=gap)
            for(i in start until start+perRow) {
                if(i>start) row.append(Space(context),dp(if(compact) 8 else 13),1)
                val v=if(i<count) build(i) else Space(context)
                row.append(v,0,when(v) { is ToolButtonView -> dp(50); is ColorDotView -> dp(42); else -> -2 },1f)
            }
        }
    }
    private fun appearance() {
        val scene = Themes.current ?: Themes.previous() ?: StudioTheme()
        val studio = FrameLayout(context).apply {
            background = UiKit.roundBg(brand, dp(14).toFloat())
            clipToOutline = true
            addView(ImageView(context).apply { wallpaper(scene, true) }, -1, -1)
            addView(View(context).apply {
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(0xde062d25.toInt(), 0x18062d25, 0x65062d25))
            }, -1, -1)
            val detail = line(true).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16),0,dp(8),0)
                append(textView("主题工作室",17,true,Color.WHITE))
                append(textView(scene.name,13,false,Color.WHITE).apply { isSingleLine = true },gap=4)
            }
            addView(detail,FrameLayout.LayoutParams(-1,-1).apply { marginEnd = dp(100) })
            addView(textView("打开  ›",14,true,brand).apply {
                gravity = Gravity.CENTER
                background = bg(Color.WHITE,18)
            },FrameLayout.LayoutParams(dp(74),dp(34),Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(14) })
            contentDescription = "主题工作室"
            setOnClickListener {
                ThemeStudio(host) {
                    host.updateAppearance()
                    render(true)
                }.open()
            }
        }
        content.append(studio,-1,dp(82))
        hint("基础配色 · 选用后恢复标准布局，保留已保存的主题。",14)
        grid(Palette.entries.size,columns,10) { i ->
            val p=Palette.entries[i]
            val on=p==Palette.current
            tile(on) {
                if(!on) {
                    Palette.choose(p)
                    host.updateAppearance()
                    render(true)
                }
            }.apply {
                contentDescription=p.label
                append(PaletteScene(context,p),-1,dp(if(compact) 66 else 94))
                val detail=line()
                detail.setPadding(dp(6),0,dp(4),0)
                detail.append(textView(p.label,14,on,if(on) brand else tone),0,-2,1f)
                if(on) detail.append(textView("✓",16,true,brand),-2,-2)
                append(detail,-1,dp(34),gap=3)
            }
        }
        val custom = Palette.custom(ThemeTints.saved())
        val active = custom == Palette.current
        val row = line().apply {
            background = UiKit.rippleRound(context, color(R.color.bar), 14f,
                if (active) brand else color(R.color.bar_line), if (active) 2f else 1f)
            setPadding(dp(8),dp(8),dp(12),dp(8))
            setOnClickListener {
                ThemeEditor(host).open {
                    host.updateAppearance()
                    render(true)
                }
            }
        }
        row.append(PaletteScene(context,custom),dp(if(compact) 54 else 86),dp(48))
        row.append(textView(custom.label,15,true,if(active) brand else tone).apply {
            setPadding(dp(12),0,0,0)
        },0,-2,1f)
        row.append(textView(if(active) "已启用 · 调整" else "调色  ›",13,true,brand),-2,-2)
        content.append(row,gap=12)
        hint("米白会将编辑区的普通白纸显示成暖白，PDF 和自选纸色保持原样。",13)
    }
    private fun toggle(title:String,tip:String,on:Boolean,change:(Boolean)->Unit) {
        val row=line().apply {
            setPadding(0,dp(11),0,dp(11))
            minimumHeight=dp(61)
            background=UiKit.rippleRound(context,Color.TRANSPARENT,9f)
        }
        val label=line(true)
        label.append(textView(title,15,true))
        if(tip.isNotEmpty()) label.append(textView(tip,12,false,color(R.color.icon_dim)),gap=4)
        row.append(label,0,-2,1f)
        val switch=Switch(context).apply {
            contentDescription=title
            isChecked=on
            showText=false
            val states=arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf())
            thumbTintList=ColorStateList(states,intArrayOf(brand,color(R.color.icon_dim)))
            trackTintList=ColorStateList(states,intArrayOf((brand and 0x00ffffff) or 0x65000000,color(R.color.bar_line)))
            setOnCheckedChangeListener { _,v -> change(v) }
        }
        row.append(switch,-2,dp(40))
        row.setOnClickListener { switch.toggle() }
        content.append(row)
    }
    private fun rule() {
        content.append(View(context).apply {setBackgroundColor(color(R.color.bar_line))},-1,1)
    }
    private fun choices(title:String,names:List<String>,value:Int,select:(Int)->Unit) {
        content.append(textView(title,15,true),gap=15)
        content.append(host.settingChoices(names,value,select),gap=10)
    }
    private fun pen() {
        content.append(host.command("压感与笔触", R.drawable.ic_tune) {
            PenFeelDialog(host).show()
        }.apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            background = UiKit.rippleRound(context, color(R.color.tool_sel), 12f)
        })
        caption("输入方式", 18)
        toggle("仅手写笔书写","开启后可用手指翻页和缩放。电容笔无法书写时，请关闭此项。",Prefs.stylusOnly) {
            Prefs.stylusOnly=it
            changed(PreferenceChange.INPUT)
            render(keepY=true)
        }
        if(!Prefs.stylusOnly) {
            rule()
            toggle("跨笔接续","电容笔频繁断触时可开启。相邻下划线可能被接在一起，平时建议关闭。",Prefs.joinSeparateTouches) {
                Prefs.joinSeparateTouches=it
            }
        }
        rule()
        choices("按住笔侧键",listOf("橡皮","套索","荧光笔","不切换"),Prefs.getInt("sideButton",0)) {
            Prefs.putInt("sideButton",it)
        }
        caption("擦除",27)
        toggle("擦完自动切回","每次抬笔就返回上一支笔，连续擦除建议关闭",Prefs.getInt("autoPen",0)==1) {
            Prefs.putInt("autoPen",if(it) 1 else 0)
        }
        rule()
        toggle("涂抹擦除","快速来回涂画，擦掉下方的笔迹",Prefs.scribbleErase) { Prefs.scribbleErase=it }
    }
    private fun gestures() {
        content.append(UiKit.writingFollowControl(host))
        caption("停笔与轻点",21)
        toggle("停笔规整图形","停笔预览规整效果，抬笔确认，继续书写可恢复原笔迹",Prefs.holdToShape) { Prefs.holdToShape=it }
        rule()
        toggle("荧光笔自动拉直","划线后停笔，将标记变成直线",Prefs.getInt("straightHL",1)==1) {
            Prefs.putInt("straightHL",if(it) 1 else 0)
        }
        rule()
        toggle("多指轻点","双指撤销，三指重做",Prefs.fingerTapUndo) { Prefs.fingerTapUndo=it }
    }
    private fun split() {
        val example=line().apply {
            setPadding(dp(12),dp(13),dp(12),dp(13))
            background=bg(color(R.color.sidebar))
        }
        example.append(DeskScene(context,-1),dp(if(compact) 96 else 162),dp(if(compact) 69 else 94))
        val detail=line(true).apply { setPadding(dp(14),0,0,0) }
        detail.append(textView("分屏书写",15,true))
        detail.append(textView("拖动中线调整比例，双击恢复等分。",13,false,color(R.color.icon_dim)),gap=6)
        example.append(detail,0,-2,1f)
        content.append(example)
        toggle("双屏独立笔具","两侧分别记住笔具和颜色",Prefs.splitIndependentTools) {
            Prefs.splitIndependentTools=it
            changed(PreferenceChange.SPLIT)
        }
        rule()
        toggle("记住分屏组合","再次打开主笔记时询问是否恢复",Prefs.rememberSplitState) {
            Prefs.rememberSplitState=it
            changed(PreferenceChange.SPLIT)
        }
        caption("电脑同步",18)
        toggle("编辑时自动同步",if(LanSync.paired) "停笔并保存后与同一局域网的电脑同步" else "在书架配对电脑后生效",Prefs.getInt("editorSync",1)==1) {
            Prefs.putInt("editorSync",if(it) 1 else 0)
            changed(PreferenceChange.SYNC)
        }
    }
    private fun managePens() {
        val heading = line()
        heading.append(textView("固定在笔栏", 15, true, brand), 0, -2, 1f)
        heading.append(host.command("恢复默认") {
            resetRackTools()
            selectedTool = -1
            selectedInk = -1
            changed(PreferenceChange.ORDER)
            render(true)
        }.apply { textSize = 13f; setTextColor(brand) }, -2, dp(40))
        content.append(heading, gap = 10)
        hint("至少保留一支笔。未固定的笔可以从调色盘临时选用。", 0)
        val tools = listOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.PENCIL, Tool.BALLPOINT, Tool.BRUSH, Tool.CHISEL, Tool.DASHED)
        val pinned = pinnedPens()
        val room = fullWidth - dp(if (compact) 48 else 300)
        val perRow = (room / dp(92)).coerceIn(2, 4)
        grid(tools.size, perRow, 7) { i ->
            val tool = tools[i]
            val label = checkNotNull(tool.kind).label
            AppCompatCheckBox(context).apply {
                text = label
                contentDescription = "固定$label"
                textSize = 13f
                minHeight = dp(40)
                isChecked = tool in pinned
                buttonTintList = ColorStateList.valueOf(if (isChecked) brand else color(R.color.icon_dim))
                setTextColor(if (isChecked) brand else tone)
                background = UiKit.rippleRound(context,
                    if (isChecked) color(R.color.tool_sel) else color(R.color.sidebar), 12f)
                setOnClickListener {
                    val next = if (isChecked) pinned + tool else pinned - tool
                    if (next.isEmpty()) {
                        isChecked = true
                        Toast.makeText(context, "至少保留一支笔", Toast.LENGTH_SHORT).show()
                    } else {
                        saveRackTools(orderedTools(), next)
                        selectedTool = -1
                        selectedInk = -1
                        changed(PreferenceChange.ORDER)
                        render(true)
                    }
                }
            }
        }
    }

    private fun rack() {
        toggle("显示笔栏","点顶栏右侧的折叠图标也能收起或展开",!Prefs.rackHidden) {
            Prefs.rackHidden=!it
            changed(PreferenceChange.RACK)
        }
        grid(5,if(compact) 3 else 5,4) { i ->
            val active=Themes.dock==i
            val label=listOf("顶部","底部","悬浮","左侧","右侧")[i]
            tile(active) {
                Themes.changeDock(i)
                changed(PreferenceChange.DOCK)
                render(true)
            }.apply {
                contentDescription=label
                append(DeskScene(context,i),-1,dp(if(compact) 46 else 68))
                append(textView(label,13,active,if(active) brand else tone).apply {gravity=Gravity.CENTER},-1,dp(25),gap=3)
            }
        }
        if (Themes.dock == 2) hint("拖动笔栏上的六个圆点，靠近左右边缘时竖排，靠近上下边缘时横排。")
        managePens()
        caption("笔具顺序",20)
        hint(if(selectedTool<0) "先点笔具，再点目标位置。空间不足时，其余工具在调色盘中。" else "点目标位置移入笔具，点原位置取消。")
        val tools=rackTools()
        grid(tools.size,if (fullWidth < dp(330)) 4 else 5,5) { i ->
            ToolButtonView(context,ToolGlyph.valueOf(tools[i].name)) {
                when {
                    selectedTool<0 -> selectedTool=i
                    else -> {
                        val order=tools.toMutableList()
                        order.add(i,order.removeAt(selectedTool))
                        saveRackTools(order + (orderedTools() - tools.toSet()), pinnedPens())
                        changed(PreferenceChange.ORDER)
                        selectedTool=-1
                    }
                }
                render(true)
            }.apply {
                if(tools[i]==Tool.HIGHLIGHTER) accentColor=0xffffde59.toInt()
                if(tools[i]==Tool.TAPE) accentColor=0xffeb9c39.toInt()
                minimumHeight=dp(50)
                isPicked=i==selectedTool
            }
        }
        val ink = (host as? EditorActivity)?.rackInk() ?: ink
        if(ink!=null) {
            caption("快捷色顺序",19)
            hint("依次点两个颜色，交换当前笔具的快捷色。")
            grid(ink.size,if(columns==2) 4 else 8,3) { i ->
                ColorDotView(context,36f).apply {
                    minimumHeight=dp(44)
                    dotColor=ink[i]
                    isPicked=selectedInk==i
                    contentDescription="快捷色 ${i+1}"
                    setOnClickListener {
                        if(selectedInk<0) selectedInk=i
                        else {
                            val from=selectedInk
                            ink[from]=ink[i].also { ink[i]=ink[from] }
                            selectedInk=-1
                            changed(PreferenceChange.INK)
                        }
                        render(true)
                    }
                }
            }
        }
    }
}
