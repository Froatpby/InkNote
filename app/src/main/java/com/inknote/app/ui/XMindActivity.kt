package com.inknote.app.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.inknote.app.App
import com.inknote.app.R
import com.inknote.app.data.Exporter
import com.inknote.app.data.Repo
import com.inknote.app.data.XMindNode
import com.inknote.app.data.XMindParser
import com.inknote.app.data.XMindSheet
import com.inknote.app.model.newId
import com.inknote.app.model.EntryType
import org.json.JSONObject
import java.io.File

class XMindActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ENTRY_ID = "entry_id"
        private const val MAX_UNDO = 50
    }

    private enum class ViewMode(val label: String) {
        BALANCED("脑图"), LOGIC("逻辑图"), OUTLINE("大纲")
    }

    private data class Snapshot(
        val sheets: ArrayList<XMindSheet>,
        val activeSheet: Int,
        val selectedNodeId: String?,
    )

    private var entryId: String? = null
    private var originalZipBytes: ByteArray? = null
    private var docTitle: String = "思维导图"
    private var sheets: ArrayList<XMindSheet> = ArrayList()
    private var activeSheet = 0
    private var viewMode = ViewMode.BALANCED
    private var selectedNode: XMindNode? = null

    private val undoStack = ArrayDeque<Snapshot>()
    private val redoStack = ArrayDeque<Snapshot>()
    private var dirty = false
    private var pendingSaveSeq: Long? = null
    private var externalModified = false

    private lateinit var titleTv: TextView
    private lateinit var undoBtn: ImageButton
    private lateinit var redoBtn: ImageButton
    private lateinit var modeBtn: TextView
    private lateinit var sheetBar: HorizontalScrollView
    private lateinit var sheetRow: LinearLayout
    private lateinit var sheetDivider: View
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchCountTv: TextView
    private lateinit var mapView: XMindView
    private lateinit var outlineScroll: ScrollView
    private lateinit var outlineCol: LinearLayout
    private lateinit var editBarRow: LinearLayout

    private val autoSaveRunnable = Runnable { saveAsync() }

    private val saveXMindDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("application/x-xmind")) { uri ->
        if (uri == null || sheets.isEmpty()) return@registerForActivityResult
        val snap = snapshotSheets()
        val orig = originalZipBytes
        val actId = sheets.getOrNull(activeSheet)?.id
        toast("正在导出 .xmind 文件…")
        App.bg {
            try {
                val bytes = XMindParser.serialize(snap, orig, actId)
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ?: throw IllegalStateException("无法写入目标文件")
                App.ui { if (!isFinishing && !isDestroyed) toast("已保存 .xmind 文件") }
            } catch (e: Exception) {
                e.printStackTrace()
                App.ui { if (!isFinishing && !isDestroyed) toast("保存失败：${e.message}") }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_ENTRY_ID)
        val uri: Uri? = if (id == null) intent.data else null
        if (id == null && uri == null) { finish(); return }
        entryId = id
        docTitle = if (id != null) {
            Repo.getActive(id)?.takeIf { it.type == EntryType.XMIND }?.name ?: run {
                toast("书架中没有这份思维导图")
                finish()
                return
            }
        } else {
            Repo.displayName(this, uri!!)?.removeSuffix(".xmind")?.removeSuffix(".XMIND")?.ifBlank { null } ?: "思维导图"
        }
        buildUi()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                requestExit()
            }
        })

        App.bg {
            try {
                val bytes: ByteArray = if (id != null) {
                    Repo.xmindFile(id).readBytes()
                } else {
                    contentResolver.openInputStream(uri!!)?.use { it.readBytes() }
                        ?: throw IllegalStateException("无法读取 .xmind 文件")
                }
                val parsed = XMindParser.readMap(bytes.inputStream())
                App.ui {
                    if (isFinishing || isDestroyed) return@ui
                    originalZipBytes = bytes
                    sheets = parsed.sheets
                    undoStack.clear()
                    redoStack.clear()
                    updateUndoRedoButtons()
                    val target=Knowledge.meta(intent.getStringExtra("focus")).optString("node")
                    val idx=if(target.isEmpty()) -1 else sheets.indexOfFirst { it.root.findById(target)!=null }
                    showSheet(if(idx>=0) idx else parsed.activeIndex)
                    if(idx>=0) selectAndSync(sheets[idx].root.findById(target),true)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                App.ui {
                    if (isFinishing || isDestroyed) return@ui
                    Toast.makeText(this, "无法解析思维导图：${e.message}", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        App.main.removeCallbacks(autoSaveRunnable)
        saveSyncIfNeeded()
    }

    override fun onDestroy() {
        App.main.removeCallbacks(autoSaveRunnable)
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (searchInput.hasFocus()) return super.onKeyDown(keyCode, event)
        if (event.isCtrlPressed) {
            when (keyCode) {
                KeyEvent.KEYCODE_Z -> { if (event.isShiftPressed) performRedo() else performUndo(); return true }
                KeyEvent.KEYCODE_Y -> { performRedo(); return true }
                KeyEvent.KEYCODE_S -> { saveNowWithFeedback(); return true }
            }
        }
        val sel = selectedNode
        if (sel != null) {
            when (keyCode) {
                KeyEvent.KEYCODE_TAB -> { promptAddChild(sel); return true }
                KeyEvent.KEYCODE_ENTER -> {
                    val sheet = currentSheet()
                    if (sheet != null && sel !== sheet.root) promptAddSibling(sel) else promptEditTitle(sel)
                    return true
                }
                KeyEvent.KEYCODE_F2 -> { promptEditTitle(sel); return true }
                KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_DEL -> {
                    val sheet = currentSheet()
                    if (sheet != null && sel !== sheet.root) confirmDeleteNode(sel)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    // ========================================================================= UI Build

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.color(this@XMindActivity, R.color.bar))
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(UiKit.color(this@XMindActivity, R.color.bar))
            setPadding(UiKit.dp(this@XMindActivity, 8f), UiKit.dp(this@XMindActivity, 6f), UiKit.dp(this@XMindActivity, 10f), UiKit.dp(this@XMindActivity, 6f))
        }
        topBar.addView(UiKit.iconBtn(this, R.drawable.ic_back, "返回") { requestExit() })
        titleTv = TextView(this).apply {
            text = docTitle
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(UiKit.color(this@XMindActivity, R.color.icon))
            paint.isFakeBoldText = true
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            minWidth = UiKit.dp(this@XMindActivity, 52f)
            setPadding(UiKit.dp(this@XMindActivity, 8f), UiKit.dp(this@XMindActivity, 4f), UiKit.dp(this@XMindActivity, 8f), UiKit.dp(this@XMindActivity, 4f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { promptRename() }
        }
        topBar.addView(titleTv)

        val topToolsScroll = object : HorizontalScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val availW = MeasureSpec.getSize(widthMeasureSpec)
                val wSpec = if (availW > 0 && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.EXACTLY) {
                    val maxW = (availW - UiKit.dp(context, 148f)).coerceAtLeast(UiKit.dp(context, 100f))
                    MeasureSpec.makeMeasureSpec(minOf(availW, maxW), MeasureSpec.AT_MOST)
                } else widthMeasureSpec
                super.onMeasure(wSpec, heightMeasureSpec)
            }
        }.apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val topToolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        undoBtn = UiKit.iconBtn(this, R.drawable.ic_undo, "撤销", sizeDp = 34f, padDp = 6f) { performUndo() }
        redoBtn = UiKit.iconBtn(this, R.drawable.ic_redo, "重做", sizeDp = 34f, padDp = 6f) { performRedo() }
        topToolsRow.addView(undoBtn)
        topToolsRow.addView(redoBtn)
        updateUndoRedoButtons()

        fun pill(label: String, onClick: (View) -> Unit): TextView = UiKit.pillText(this, label, onClick).apply {
            elevation = 0f
            setPadding(UiKit.dp(this@XMindActivity, 10f), UiKit.dp(this@XMindActivity, 5f), UiKit.dp(this@XMindActivity, 10f), UiKit.dp(this@XMindActivity, 5f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = UiKit.dp(this@XMindActivity, 5f)
            }
        }

        modeBtn = pill("脑图 ▾") { showModeMenu(it) }
        topToolsRow.addView(modeBtn)
        topToolsRow.addView(pill("\u5206\u5c4f") { openSplitWithNotebook() })
        topToolsRow.addView(pill("展开") { setAllFoldedWithUndo(false) })
        topToolsRow.addView(pill("收起") { setAllFoldedWithUndo(true) })
        topToolsRow.addView(pill("适配") { mapView.fitToScreen() })
        topToolsRow.addView(UiKit.iconBtn(this, R.drawable.ic_search, "查找节点", sizeDp = 34f, padDp = 6f) { toggleSearch() }.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.marginStart = UiKit.dp(this@XMindActivity, 4f)
        })
        topToolsScroll.addView(topToolsRow)
        topBar.addView(topToolsScroll)
        topBar.addView(command("文件", click = ::showActionMenu))
        root.addView(topBar)

        root.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@XMindActivity, 1f))
            setBackgroundColor(UiKit.color(this@XMindActivity, R.color.bar_line))
        })

        // Top Node Editing Ribbon (placed right under top bar for comfortable tablet ergonomics)
        val editBarScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(UiKit.color(this@XMindActivity, R.color.bar))
        }
        editBarRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiKit.dp(this@XMindActivity, 12f), UiKit.dp(this@XMindActivity, 6f), UiKit.dp(this@XMindActivity, 12f), UiKit.dp(this@XMindActivity, 6f))
        }
        editBarScroll.addView(editBarRow)
        root.addView(editBarScroll)

        root.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@XMindActivity, 1f))
            setBackgroundColor(UiKit.color(this@XMindActivity, R.color.bar_line))
        })

        // Multi-Sheet Tab Strip (shown automatically when workbook has >= 2 sheets)
        sheetBar = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(UiKit.color(this@XMindActivity, R.color.sidebar))
            visibility = View.GONE
        }
        sheetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiKit.dp(this@XMindActivity, 12f), UiKit.dp(this@XMindActivity, 5f), UiKit.dp(this@XMindActivity, 12f), UiKit.dp(this@XMindActivity, 5f))
        }
        sheetBar.addView(sheetRow)
        root.addView(sheetBar)

        sheetDivider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@XMindActivity, 1f))
            setBackgroundColor(UiKit.color(this@XMindActivity, R.color.bar_line))
            visibility = View.GONE
        }
        root.addView(sheetDivider)

        // Search Bar
        searchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(UiKit.color(this@XMindActivity, R.color.bar))
            setPadding(UiKit.dp(this@XMindActivity, 14f), UiKit.dp(this@XMindActivity, 6f), UiKit.dp(this@XMindActivity, 10f), UiKit.dp(this@XMindActivity, 6f))
            visibility = View.GONE
        }
        searchInput = EditText(this).apply {
            hint = "搜索思维导图节点、标签或备注..."
            isSingleLine = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(UiKit.color(this@XMindActivity, R.color.icon))
            setHintTextColor(UiKit.color(this@XMindActivity, R.color.icon_dim))
            background = UiKit.roundBg(UiKit.color(this@XMindActivity, R.color.desk), UiKit.dpF(this@XMindActivity, 8f))
            setPadding(UiKit.dp(this@XMindActivity, 12f), UiKit.dp(this@XMindActivity, 6f), UiKit.dp(this@XMindActivity, 12f), UiKit.dp(this@XMindActivity, 6f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val (cur, tot) = mapView.search(s?.toString() ?: "")
                    searchCountTv.text = "$cur/$tot"
                }
            })
        }
        searchCountTv = TextView(this).apply {
            text = "0/0"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(UiKit.color(this@XMindActivity, R.color.icon_dim))
            setPadding(UiKit.dp(this@XMindActivity, 10f), 0, UiKit.dp(this@XMindActivity, 8f), 0)
        }
        searchBar.addView(searchInput)
        searchBar.addView(searchCountTv)
        searchBar.addView(UiKit.pillText(this, "上一个") { val (c, t) = mapView.nextSearch(-1); searchCountTv.text = "$c/$t" })
        searchBar.addView(UiKit.pillText(this, "下一个") { val (c, t) = mapView.nextSearch(1); searchCountTv.text = "$c/$t" }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = UiKit.dp(this@XMindActivity, 6f) }
        })
        searchBar.addView(UiKit.iconBtn(this, R.drawable.ic_close, "关闭", sizeDp = 32f, padDp = 6f) {
            searchBar.visibility = View.GONE; searchInput.setText(""); mapView.search("")
        })
        root.addView(searchBar)

        // Content Stack (Mind Map Canvas / Outline View)
        val content = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(UiKit.color(this@XMindActivity, R.color.desk))
        }
        mapView = XMindView(this).apply {
            editable = true
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            onNodeSelected = { node ->
                this@XMindActivity.selectedNode = node
                rebuildEditBar()
            }
            onNodeDoubleTap = { node ->
                this@XMindActivity.selectedNode = node
                rebuildEditBar()
                promptEditTitle(node)
            }
            onNodeLongPress = { node, _, _ ->
                this@XMindActivity.selectedNode = node
                rebuildEditBar()
                showNodeActionSheet(node)
            }
            onNodeNoteTap = { node ->
                this@XMindActivity.selectedNode = node
                rebuildEditBar()
                promptEditNote(node)
            }
            onNodeFoldChanged = { node ->
                toggleFoldNode(node)
            }
        }
        outlineScroll = ScrollView(this).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        outlineCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@XMindActivity, 22f), UiKit.dp(this@XMindActivity, 16f), UiKit.dp(this@XMindActivity, 22f), UiKit.dp(this@XMindActivity, 36f))
        }
        outlineScroll.addView(outlineCol)
        content.addView(mapView)
        content.addView(outlineScroll)
        root.addView(content)

        UiKit.applySystemBarInsets(root)
        setContentView(root)
        rebuildEditBar()
    }

    // ========================================================================= Top Edit Ribbon

    private fun singleLine(s: String): String = s.replace('\r', ' ').replace('\n', ' ').trim()

    private fun rebuildEditBar() {
        editBarRow.removeAllViews()
        val sheet = currentSheet() ?: return
        val sel = selectedNode?.takeIf { sheet.root.contains(it) && mapView.isNodeVisible(it) }
        if (sel !== selectedNode) {
            selectedNode = sel
            mapView.selectNode(sel, focus = false)
        }
        val target = sel ?: sheet.root
        fun add(label: String, icon: Int = 0, task: () -> Unit) {
            editBarRow.addView(command(label, icon) { task() })
        }
        editBarRow.addView(command(singleLine(target.title)) {
            selectAndSync(target, focus = true)
        }.apply {
            textSize = 12f
            setTextColor(UiKit.color(context, R.color.brand))
            maxWidth = UiKit.dp(context, 130f)
            ellipsize = TextUtils.TruncateAt.END
            tooltipText = "定位到当前节点"
        })
        editBarRow.addView(UiKit.dividerV(this, 18f))
        add(if (sel == null) "编辑中心主题" else "编辑文字", R.drawable.ic_pen) {
            if (sel == null) selectAndSync(target)
            promptEditTitle(target)
        }
        add(if (sel == null) "添加分支" else "子节点", R.drawable.ic_insert) {
            if (sel == null) selectAndSync(target)
            promptAddChild(target)
        }
        if (sel == null) return
        if (sel !== sheet.root) add("同级节点", R.drawable.ic_insert) { promptAddSibling(sel) }
        editBarRow.addView(UiKit.dividerV(this, 18f))
        add(if (sel.note.isEmpty()) "备注" else "查看备注") { promptEditNote(sel) }
        add(if (sel.labels.isEmpty()) "标签" else "标签 (${sel.labels.size})") { promptEditLabels(sel) }
        editBarRow.addView(command("资料") { anchor -> anchor.panel { nodeLinks(sel) } })
        if (sel !== sheet.root) {
            editBarRow.addView(command("整理分支") { anchor -> anchor.panel { branchActions(sel, sheet) } })
        }
    }

    // ========================================================================= Sheets Management

    private fun currentSheet(): XMindSheet? = sheets.getOrNull(activeSheet)

    private fun rebuildSheetTabs() {
        val multi = sheets.size > 1
        sheetBar.visibility = if (multi) View.VISIBLE else View.GONE
        sheetDivider.visibility = if (multi) View.VISIBLE else View.GONE
        sheetRow.removeAllViews()
        if (!multi) return
        sheets.forEachIndexed { idx, s ->
            val sel = idx == activeSheet
            val tv = TextView(this).apply {
                text = if (sel) "${s.title} ▾" else s.title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(if (sel) UiKit.color(this@XMindActivity, R.color.brand) else UiKit.color(this@XMindActivity, R.color.icon))
                paint.isFakeBoldText = sel
                setPadding(UiKit.dp(this@XMindActivity, 11f), UiKit.dp(this@XMindActivity, 5f), UiKit.dp(this@XMindActivity, 11f), UiKit.dp(this@XMindActivity, 5f))
                background = UiKit.rippleRound(
                    this@XMindActivity,
                    if (sel) UiKit.color(this@XMindActivity, R.color.tool_sel) else Color.TRANSPARENT,
                    12f,
                    if (sel) UiKit.color(this@XMindActivity, R.color.brand) else 0,
                    if (sel) 1f else 0f,
                )
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = UiKit.dp(this@XMindActivity, 6f)
                }
                setOnClickListener {
                    if (idx == activeSheet) showSheetMenu(idx, this) else showSheet(idx)
                }
                setOnLongClickListener {
                    showSheetMenu(idx, this)
                    true
                }
            }
            sheetRow.addView(tv)
        }
        val addSheetBtn = TextView(this).apply {
            text = "+ 画布"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(UiKit.color(this@XMindActivity, R.color.brand))
            paint.isFakeBoldText = true
            setPadding(UiKit.dp(this@XMindActivity, 10f), UiKit.dp(this@XMindActivity, 5f), UiKit.dp(this@XMindActivity, 10f), UiKit.dp(this@XMindActivity, 5f))
            background = UiKit.rippleRound(this@XMindActivity, Color.TRANSPARENT, 12f, UiKit.color(this@XMindActivity, R.color.bar_line), 1f)
            setOnClickListener { promptAddSheet() }
        }
        sheetRow.addView(addSheetBtn)
    }

    private fun showSheetMenu(idx: Int, anchor: View) {
        if (idx !in sheets.indices) return
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "重命名画布")
        m.menu.add(0, 2, 1, "复制画布")
        m.menu.add(0, 3, 2, "新建画布")
        if (sheets.size > 1) m.menu.add(0, 4, 3, "删除此画布")
        m.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> promptRenameSheet(idx)
                2 -> duplicateSheet(idx)
                3 -> promptAddSheet()
                4 -> confirmDeleteSheet(idx)
            }
            true
        }
        m.show()
    }

    private fun promptAddSheet() {
        if (sheets.isEmpty()) return
        val defaultName = "画布 ${sheets.size + 1}"
        val et = EditText(this).apply {
            hint = "画布名称"
            setText(defaultName)
            selectAll()
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val wrap = FrameLayout(this).apply {
            setPadding(UiKit.dp(this@XMindActivity, 20f), UiKit.dp(this@XMindActivity, 12f), UiKit.dp(this@XMindActivity, 20f), 0)
            addView(et)
        }
        var dlgRef: AlertDialog? = null
        fun doCreate() {
            val name = et.text.toString().trim().ifEmpty { defaultName }
            pushUndo()
            val newSheet = XMindSheet(
                id = newId(),
                title = name,
                root = XMindNode(
                    id = newId(),
                    title = name,
                    children = arrayListOf(
                        XMindNode(newId(), "分支主题 1"),
                        XMindNode(newId(), "分支主题 2"),
                    ),
                    extraJson = JSONObject().put("structureClass", "org.xmind.ui.map.unbalanced").toString(),
                ),
            )
            sheets.add(newSheet)
            selectedNode = newSheet.root
            showSheet(sheets.lastIndex)
            markDirtyAndScheduleSave()
            dlgRef?.dismiss()
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("新建画布")
            .setView(wrap)
            .setPositiveButton("创建") { _, _ -> doCreate() }
            .setNegativeButton("取消", null)
            .create()
        dlgRef = dlg
        et.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { doCreate(); true } else false
        }
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
        et.requestFocus()
    }

    private fun promptRenameSheet(idx: Int) {
        val s = sheets.getOrNull(idx) ?: return
        val et = EditText(this).apply {
            setText(s.title)
            selectAll()
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val wrap = FrameLayout(this).apply {
            setPadding(UiKit.dp(this@XMindActivity, 20f), UiKit.dp(this@XMindActivity, 12f), UiKit.dp(this@XMindActivity, 20f), 0)
            addView(et)
        }
        var dlgRef: AlertDialog? = null
        fun doRename() {
            val name = et.text.toString().trim()
            if (name.isNotEmpty() && name != s.title) {
                pushUndo()
                s.title = name
                rebuildSheetTabs()
                markDirtyAndScheduleSave()
            }
            dlgRef?.dismiss()
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("重命名画布")
            .setView(wrap)
            .setPositiveButton("确定") { _, _ -> doRename() }
            .setNegativeButton("取消", null)
            .create()
        dlgRef = dlg
        et.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { doRename(); true } else false
        }
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
        et.requestFocus()
    }

    private fun duplicateSheet(idx: Int) {
        val src = sheets.getOrNull(idx) ?: return
        pushUndo()
        val copy = src.deepCopy(newIds = true)
        copy.title = "${src.title} 副本"
        sheets.add(idx + 1, copy)
        selectedNode = copy.root
        showSheet(idx + 1)
        markDirtyAndScheduleSave()
        toast("已复制画布")
    }

    private fun confirmDeleteSheet(idx: Int) {
        if (sheets.size <= 1) return
        val s = sheets.getOrNull(idx) ?: return
        AlertDialog.Builder(this)
            .setTitle("删除画布")
            .setMessage("确定删除「${s.title}」吗？（可通过撤销恢复）")
            .setPositiveButton("删除") { _, _ ->
                pushUndo()
                sheets.removeAt(idx)
                val nextIdx = idx.coerceAtMost(sheets.lastIndex).coerceAtLeast(0)
                selectedNode = null
                showSheet(nextIdx)
                markDirtyAndScheduleSave()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSheet(idx: Int, fit: Boolean = true) {
        if (idx !in sheets.indices) return
        activeSheet = idx
        if (searchInput.text.isNotEmpty()) searchInput.setText("")
        searchCountTv.text = "0/0"
        val s = sheets[idx]
        if (selectedNode != null && !s.root.contains(selectedNode!!)) {
            selectedNode = null
        }
        rebuildSheetTabs()
        mapView.setSheet(s, fit = fit)
        mapView.selectNode(selectedNode, focus = false)
        if (viewMode == ViewMode.OUTLINE) buildOutline()
        rebuildEditBar()
    }

    // ========================================================================= Node Editing Operations

    private fun selectAndSync(node: XMindNode?, focus: Boolean = false) {
        selectedNode = node
        mapView.selectNode(node, focus = focus)
        if (viewMode == ViewMode.OUTLINE) buildOutline()
        rebuildEditBar()
    }

    private fun commitEdit(focusNode: XMindNode? = selectedNode, fit: Boolean = false) {
        val s = currentSheet() ?: return
        if (selectedNode != null && !s.root.contains(selectedNode!!)) selectedNode = null
        mapView.selectNode(selectedNode, focus = false)
        mapView.refreshLayout(fit = fit, focusNode = focusNode)
        if (selectedNode != null && !mapView.isNodeVisible(selectedNode!!)) {
            selectedNode = null
            mapView.selectNode(null, focus = false)
        }
        if (searchBar.visibility == View.VISIBLE) {
            val (c, t) = mapView.searchStatus()
            searchCountTv.text = "$c/$t"
        }
        if (viewMode == ViewMode.OUTLINE) buildOutline()
        rebuildEditBar()
        markDirtyAndScheduleSave()
    }

    private fun ActionPanel.nodeLinks(node: XMindNode) {
        section("资料")
        Knowledge.meta(node.extraJson).optJSONObject("inkLink")?.let { ref ->
            item("打开关联笔记", R.drawable.ic_book) { Knowledge.open(this@XMindActivity, ref) }
        }
        item("关联到笔记或文档", R.drawable.ic_link) {
            Knowledge.choose(this@XMindActivity) { target ->
                pushUndo()
                node.extraJson = Knowledge.meta(node.extraJson).put("inkLink", target).toString()
                commitEdit(node)
            }
        }
        entryId?.let { id ->
            item("查看相关摘录与复习内容", R.drawable.ic_study) {
                Knowledge.backlinks(this@XMindActivity, id, nodeId = node.id)
            }
        }
    }

    private fun ActionPanel.branchActions(node: XMindNode, sheet: XMindSheet) {
        if (node === sheet.root) return
        val siblings = sheet.root.findParentOf(node)?.children ?: return
        val index = siblings.indexOfFirst { it === node }
        section("整理分支")
        if (index > 0) item("上移一位", R.drawable.ic_upload) { reorderNode(node, -1) }
        if (index in 0 until siblings.lastIndex) item("下移一位", R.drawable.ic_download) { reorderNode(node, 1) }
        item("移动到其他节点下", R.drawable.ic_map) { promptMoveNode(node) }
        if (node.children.isNotEmpty()) item(if (node.folded) "展开子节点" else "折叠子节点", R.drawable.ic_list) {
            toggleFoldNode(node)
        }
        item("复制整个分支", R.drawable.ic_copy) { duplicateNode(node) }
        item("删除此节点", R.drawable.ic_delete, danger = true) { confirmDeleteNode(node) }
    }

    private fun showNodeActionSheet(node: XMindNode) {
        val sheet = currentSheet() ?: return
        editBarRow.panel {
            section("当前节点")
            item("编辑节点文字", R.drawable.ic_pen) { promptEditTitle(node) }
            item("添加子节点", R.drawable.ic_insert) { promptAddChild(node) }
            if (node !== sheet.root) item("添加同级节点", R.drawable.ic_add) { promptAddSibling(node) }
            item(if (node.note.isEmpty()) "添加备注" else "编辑备注", R.drawable.ic_leaf) { promptEditNote(node) }
            item(if (node.labels.isEmpty()) "添加标签" else "管理标签", R.drawable.ic_mark) { promptEditLabels(node) }
            nodeLinks(node)
            branchActions(node, sheet)
        }
    }

    private fun promptEditTitle(node: XMindNode) {
        val et = EditText(this).apply {
            hint = "节点文字"
            setText(node.title)
            selectAll()
            isSingleLine = false
            maxLines = 4
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
        }
        val wrap = FrameLayout(this).apply {
            setPadding(UiKit.dp(this@XMindActivity, 20f), UiKit.dp(this@XMindActivity, 12f), UiKit.dp(this@XMindActivity, 20f), 0)
            addView(et)
        }
        var dlg: AlertDialog? = null
        fun applyText() {
            val txt = et.text.toString().trim()
            if (txt.isEmpty()) {
                toast("节点文字不能为空")
                return
            }
            if (txt != node.title) {
                pushUndo()
                node.title = txt
                commitEdit(focusNode = node)
            }
            dlg?.dismiss()
        }
        val created = AlertDialog.Builder(this)
            .setTitle("编辑节点文字")
            .setView(wrap)
            .setPositiveButton("确定", null)
            .setNegativeButton("取消", null)
            .create()
        dlg = created
        et.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { applyText(); true } else false
        }
        created.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        created.show()
        created.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { applyText() }
        et.requestFocus()
    }

    private fun promptAddChild(parent: XMindNode) {
        val et = EditText(this).apply {
            hint = "输入新子节点文字…"
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
        }
        val wrap = FrameLayout(this).apply {
            setPadding(UiKit.dp(this@XMindActivity, 20f), UiKit.dp(this@XMindActivity, 12f), UiKit.dp(this@XMindActivity, 20f), 0)
            addView(et)
        }
        var dlg: AlertDialog? = null
        fun commitAdd(keepOpen: Boolean) {
            val txt = et.text.toString().trim().ifEmpty { "新主题" }
            pushUndo()
            parent.folded = false
            val child = XMindNode(newId(), txt)
            parent.children.add(child)
            selectedNode = if (keepOpen) parent else child
            commitEdit(focusNode = child)
            if (keepOpen) {
                et.setText("")
                et.requestFocus()
                toast("已添加「$txt」")
            } else {
                dlg?.dismiss()
            }
        }
        val created = AlertDialog.Builder(this)
            .setTitle("添加子节点（父节点：${singleLine(parent.title).take(14)}）")
            .setView(wrap)
            .setPositiveButton("确定", null)
            .setNeutralButton("继续添加", null)
            .setNegativeButton("取消", null)
            .create()
        dlg = created
        et.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { commitAdd(false); true } else false
        }
        created.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        created.show()
        created.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { commitAdd(false) }
        created.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { commitAdd(true) }
        et.requestFocus()
    }

    private fun promptAddSibling(anchor: XMindNode) {
        val sheet = currentSheet() ?: return
        val parent = sheet.root.findParentOf(anchor) ?: return
        val et = EditText(this).apply {
            hint = "输入新同级节点文字…"
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
        }
        val wrap = FrameLayout(this).apply {
            setPadding(UiKit.dp(this@XMindActivity, 20f), UiKit.dp(this@XMindActivity, 12f), UiKit.dp(this@XMindActivity, 20f), 0)
            addView(et)
        }
        var currentAnchor = anchor
        var dlg: AlertDialog? = null
        fun commitAdd(keepOpen: Boolean) {
            val txt = et.text.toString().trim().ifEmpty { "新主题" }
            val idx = parent.children.indexOfFirst { it === currentAnchor }
            if (idx < 0) { dlg?.dismiss(); return }
            pushUndo()
            val sib = XMindNode(newId(), txt)
            parent.children.add(idx + 1, sib)
            currentAnchor = sib
            selectedNode = sib
            commitEdit(focusNode = sib)
            if (keepOpen) {
                et.setText("")
                et.requestFocus()
                toast("已添加「$txt」")
            } else {
                dlg?.dismiss()
            }
        }
        val created = AlertDialog.Builder(this)
            .setTitle("添加同级节点")
            .setView(wrap)
            .setPositiveButton("确定", null)
            .setNeutralButton("继续添加", null)
            .setNegativeButton("取消", null)
            .create()
        dlg = created
        et.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { commitAdd(false); true } else false
        }
        created.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        created.show()
        created.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { commitAdd(false) }
        created.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { commitAdd(true) }
        et.requestFocus()
    }

    private fun promptEditNote(node: XMindNode) {
        val et = EditText(this).apply {
            hint = "输入节点详细备注…"
            setText(node.note)
            setSelection(text.length)
            minLines = 4
            maxLines = 10
            gravity = Gravity.TOP or Gravity.START
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        }
        val wrap = FrameLayout(this).apply {
            setPadding(UiKit.dp(this@XMindActivity, 20f), UiKit.dp(this@XMindActivity, 12f), UiKit.dp(this@XMindActivity, 20f), 0)
            addView(et)
        }
        val b = AlertDialog.Builder(this)
            .setTitle("备注 · ${singleLine(node.title).take(18)}")
            .setView(wrap)
            .setPositiveButton("保存") { _, _ ->
                val next = et.text.toString().trim()
                if (next != node.note) {
                    pushUndo()
                    node.note = next
                    commitEdit(focusNode = node)
                }
            }
            .setNegativeButton("取消", null)
        if (node.note.isNotEmpty()) {
            b.setNeutralButton("清空备注") { _, _ ->
                pushUndo()
                node.note = ""
                commitEdit(focusNode = node)
            }
        }
        val dlg = b.create()
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
        et.requestFocus()
    }

    private fun promptEditLabels(node: XMindNode) {
        val working = ArrayList(node.labels)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@XMindActivity, 20f), UiKit.dp(this@XMindActivity, 12f), UiKit.dp(this@XMindActivity, 20f), UiKit.dp(this@XMindActivity, 4f))
        }

        val chipsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val chipsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        chipsScroll.addView(chipsRow)
        val emptyHint = TextView(this).apply {
            text = "当前暂无标签，可在下方输入或点选常用标签"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(UiKit.color(this@XMindActivity, R.color.icon_dim))
        }

        fun rebuildChips() {
            chipsRow.removeAllViews()
            emptyHint.visibility = if (working.isEmpty()) View.VISIBLE else View.GONE
            chipsScroll.visibility = if (working.isEmpty()) View.GONE else View.VISIBLE
            working.forEachIndexed { idx, lbl ->
                val chip = TextView(this).apply {
                    text = "$lbl  ×"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(0xFF7C3AED.toInt())
                    paint.isFakeBoldText = true
                    setPadding(UiKit.dp(this@XMindActivity, 10f), UiKit.dp(this@XMindActivity, 5f), UiKit.dp(this@XMindActivity, 10f), UiKit.dp(this@XMindActivity, 5f))
                    background = UiKit.rippleRound(this@XMindActivity, 0x1F8B5CF6, 12f, 0xFF8B5CF6.toInt(), 1f)
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = UiKit.dp(this@XMindActivity, 6f)
                    }
                    setOnClickListener { working.removeAt(idx); rebuildChips() }
                }
                chipsRow.addView(chip)
            }
        }
        rebuildChips()
        box.addView(emptyHint)
        box.addView(chipsScroll)

        // Input row
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiKit.dp(this@XMindActivity, 12f), 0, 0)
        }
        val et = EditText(this).apply {
            hint = "输入标签（逗号分隔可添加多个）"
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        fun addFromInput() {
            val raw = et.text.toString().trim()
            if (raw.isEmpty()) return
            raw.split(',', '，', ';', '；').map { it.trim() }.filter { it.isNotEmpty() }.forEach { tag ->
                if (tag !in working) working.add(tag)
            }
            et.setText("")
            rebuildChips()
        }
        et.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { addFromInput(); true } else false
        }
        inputRow.addView(et)
        inputRow.addView(UiKit.pillText(this, "添加") { addFromInput() }.apply {
            elevation = 0f
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = UiKit.dp(this@XMindActivity, 8f)
            }
        })
        box.addView(inputRow)

        // Quick preset tags (horizontally scrollable for narrow dialogs)
        val presets = listOf("重点", "待办", "疑问", "已完成", "复习")
        val presetScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, UiKit.dp(this@XMindActivity, 10f), 0, 0)
        }
        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        for (p in presets) {
            presetRow.addView(TextView(this).apply {
                text = "+ $p"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(UiKit.color(this@XMindActivity, R.color.icon_dim))
                setPadding(UiKit.dp(this@XMindActivity, 9f), UiKit.dp(this@XMindActivity, 4f), UiKit.dp(this@XMindActivity, 9f), UiKit.dp(this@XMindActivity, 4f))
                background = UiKit.rippleRound(this@XMindActivity, UiKit.color(this@XMindActivity, R.color.sidebar), 10f, UiKit.color(this@XMindActivity, R.color.bar_line), 1f)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = UiKit.dp(this@XMindActivity, 6f)
                }
                setOnClickListener { if (p !in working) { working.add(p); rebuildChips() } }
            })
        }
        presetScroll.addView(presetRow)
        box.addView(presetScroll)

        AlertDialog.Builder(this)
            .setTitle("管理标签 · ${singleLine(node.title).take(16)}")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                addFromInput()
                if (working != node.labels) {
                    pushUndo()
                    node.labels.clear()
                    node.labels.addAll(working)
                    commitEdit(focusNode = node)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun reorderNode(node: XMindNode, delta: Int) {
        val sheet = currentSheet() ?: return
        val parent = sheet.root.findParentOf(node) ?: return
        val idx = parent.children.indexOfFirst { it === node }
        val target = idx + delta
        if (idx < 0 || target !in parent.children.indices) return
        pushUndo()
        parent.children.removeAt(idx)
        parent.children.add(target, node)
        commitEdit(focusNode = node)
    }

    private fun promptMoveNode(node: XMindNode) {
        val sheet = currentSheet() ?: return
        if (node === sheet.root) return
        val curParent = sheet.root.findParentOf(node)
        val candidates = ArrayList<Pair<String, XMindNode>>()
        fun walk(cur: XMindNode, depth: Int) {
            if (cur === node) return // cannot move into itself or its own subtree
            val indent = "    ".repeat(depth.coerceAtMost(6))
            val curMark = if (cur === curParent) "（当前父节点）" else ""
            candidates.add("$indent${if (depth == 0) "◎ " else "├ "}${singleLine(cur.title)}$curMark" to cur)
            for (ch in cur.children) walk(ch, depth + 1)
        }
        walk(sheet.root, 0)
        if (candidates.isEmpty()) return

        AlertDialog.Builder(this)
            .setTitle("将「${singleLine(node.title).take(14)}」移动到…")
            .setItems(candidates.map { it.first }.toTypedArray()) { _, which ->
                val newParent = candidates[which].second
                if (newParent === curParent) return@setItems
                val p = sheet.root.findParentOf(node) ?: return@setItems
                pushUndo()
                p.children.removeAll { it === node }
                newParent.folded = false
                newParent.children.add(node)
                selectedNode = node
                commitEdit(focusNode = node)
                toast("已移动到「${newParent.title}」下")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun toggleFoldNode(node: XMindNode) {
        val sheet = currentSheet() ?: return
        if (node === sheet.root || node.children.isEmpty()) return
        pushUndo()
        node.folded = !node.folded
        commitEdit(focusNode = node)
    }

    private fun setAllFoldedWithUndo(folded: Boolean) {
        if (currentSheet() == null) return
        pushUndo()
        mapView.setAllFolded(folded)
        if (selectedNode != null && !mapView.isNodeVisible(selectedNode!!)) {
            selectedNode = null
            mapView.selectNode(null, focus = false)
        }
        if (searchBar.visibility == View.VISIBLE) {
            val (c, t) = mapView.searchStatus()
            searchCountTv.text = "$c/$t"
        }
        if (viewMode == ViewMode.OUTLINE) buildOutline()
        rebuildEditBar()
        markDirtyAndScheduleSave()
    }

    private fun duplicateNode(node: XMindNode) {
        val sheet = currentSheet() ?: return
        val parent = sheet.root.findParentOf(node) ?: return
        val idx = parent.children.indexOfFirst { it === node }
        if (idx < 0) return
        pushUndo()
        val copy = node.deepCopy(newIds = true)
        parent.children.add(idx + 1, copy)
        selectedNode = copy
        commitEdit(focusNode = copy)
        toast("已复制分支")
    }

    private fun confirmDeleteNode(node: XMindNode) {
        val sheet = currentSheet() ?: return
        if (node === sheet.root) {
            toast("不能删除中心主题")
            return
        }
        fun doDelete() {
            val parent = sheet.root.findParentOf(node) ?: return
            pushUndo()
            parent.children.removeAll { it === node }
            selectedNode = parent
            commitEdit(focusNode = parent)
            toast("已删除节点（可撤销）")
        }
        if (node.children.isNotEmpty()) {
            val desc = node.descendantCount()
            AlertDialog.Builder(this)
                .setTitle("删除节点")
                .setMessage("确定删除「${node.title}」及其下 $desc 个子节点吗？（删除后可点击撤销恢复）")
                .setPositiveButton("删除") { _, _ -> doDelete() }
                .setNegativeButton("取消", null)
                .show()
        } else {
            doDelete()
        }
    }

    // ========================================================================= Undo / Redo

    private fun snapshotSheets(): ArrayList<XMindSheet> {
        val copy = ArrayList<XMindSheet>(sheets.size)
        for (s in sheets) copy.add(s.deepCopy(newIds = false))
        return copy
    }

    private fun captureSnapshot(): Snapshot = Snapshot(
        sheets = snapshotSheets(),
        activeSheet = activeSheet,
        selectedNodeId = selectedNode?.id,
    )

    private fun pushUndo() {
        undoStack.addLast(captureSnapshot())
        while (undoStack.size > MAX_UNDO) undoStack.removeFirst()
        redoStack.clear()
        updateUndoRedoButtons()
    }

    private fun performUndo() {
        if (undoStack.isEmpty()) return
        redoStack.addLast(captureSnapshot())
        restoreSnapshot(undoStack.removeLast())
    }

    private fun performRedo() {
        if (redoStack.isEmpty()) return
        undoStack.addLast(captureSnapshot())
        restoreSnapshot(redoStack.removeLast())
    }

    private fun restoreSnapshot(snap: Snapshot) {
        sheets = snap.sheets
        activeSheet = snap.activeSheet.coerceIn(0, (sheets.size - 1).coerceAtLeast(0))
        val cur = currentSheet()
        selectedNode = if (cur != null && snap.selectedNodeId != null) cur.root.findById(snap.selectedNodeId) else null
        updateUndoRedoButtons()
        showSheet(activeSheet, fit = false)
        markDirtyAndScheduleSave()
    }

    private fun updateUndoRedoButtons() {
        val canU = undoStack.isNotEmpty()
        val canR = redoStack.isNotEmpty()
        undoBtn.isEnabled = canU; undoBtn.alpha = if (canU) 1f else 0.30f
        redoBtn.isEnabled = canR; redoBtn.alpha = if (canR) 1f else 0.30f
    }

    // ========================================================================= Persistence

    private fun markDirtyAndScheduleSave() {
        dirty = true
        if (entryId == null) {
            externalModified = true
            return
        }
        App.main.removeCallbacks(autoSaveRunnable)
        App.main.postDelayed(autoSaveRunnable, 800L)
    }

    private fun saveAsync() {
        val id = entryId ?: return
        if (!dirty || sheets.isEmpty()) return
        dirty = false
        val snap = snapshotSheets()
        val orig = originalZipBytes
        val actId = sheets.getOrNull(activeSheet)?.id
        val seq = Repo.nextXMindSaveSeq(id)
        pendingSaveSeq = seq
        App.saveBg {
            val saved = try {
                val bytes = XMindParser.serialize(snap, orig, actId)
                Repo.saveXMindOrdered(id, bytes, seq)
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
            App.ui {
                if (pendingSaveSeq == seq) {
                    pendingSaveSeq = null
                    if (!saved) {
                        dirty = true
                        if (!isFinishing && !isDestroyed) toast("自动保存失败，请重试")
                    }
                }
            }
        }
    }

    private fun saveSyncIfNeeded(): Boolean {
        val id = entryId ?: return true
        if ((!dirty && pendingSaveSeq == null) || sheets.isEmpty()) return true
        pendingSaveSeq = null
        val snap = snapshotSheets()
        val orig = originalZipBytes
        val actId = sheets.getOrNull(activeSheet)?.id
        val seq = Repo.nextXMindSaveSeq(id)
        return try {
            val bytes = XMindParser.serialize(snap, orig, actId)
            check(Repo.saveXMindOrdered(id, bytes, seq)) { "文档已移除或已有更新" }
            dirty = false
            true
        } catch (e: Exception) {
            dirty = true
            e.printStackTrace()
            toast("保存失败：${e.message}")
            false
        }
    }

    private fun saveNowWithFeedback() {
        if (sheets.isEmpty()) return
        if (entryId != null) {
            App.main.removeCallbacks(autoSaveRunnable)
            dirty = true
            if (saveSyncIfNeeded()) toast("已保存思维导图")
        } else {
            saveExternalToLibrary()
        }
    }

    private fun requestExit() {
        if (entryId == null && externalModified && sheets.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("保存修改？")
                .setMessage("这是外部打开的 .xmind 文件，你的修改尚未保存到书架。")
                .setPositiveButton("保存到书架并退出") { _, _ ->
                    if (saveExternalToLibrary()) finish()
                }
                .setNegativeButton("放弃修改") { _, _ -> finish() }
                .setNeutralButton("取消", null)
                .show()
            return
        }
        if (saveSyncIfNeeded()) finish()
    }

    // ========================================================================= View Modes & Outline Editing

    private fun showModeMenu(anchor: View) {
        if (sheets.isEmpty()) return
        val m = PopupMenu(this, anchor)
        ViewMode.entries.forEachIndexed { idx, vm ->
            val mark = if (vm == viewMode) "✓ " else "   "
            m.menu.add(0, idx, idx, mark + vm.label)
        }
        m.setOnMenuItemClickListener { item ->
            viewMode = ViewMode.entries[item.itemId]
            modeBtn.text = "${viewMode.label} ▾"
            when (viewMode) {
                ViewMode.BALANCED -> { outlineScroll.visibility = View.GONE; mapView.visibility = View.VISIBLE; mapView.balancedLayout = true }
                ViewMode.LOGIC -> { outlineScroll.visibility = View.GONE; mapView.visibility = View.VISIBLE; mapView.balancedLayout = false }
                ViewMode.OUTLINE -> { mapView.visibility = View.GONE; outlineScroll.visibility = View.VISIBLE; buildOutline() }
            }
            true
        }
        m.show()
    }

    private fun buildOutline() {
        outlineCol.removeAllViews()
        val s = currentSheet() ?: return
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBg(UiKit.color(this@XMindActivity, R.color.bar), UiKit.dpF(this@XMindActivity, 12f), UiKit.color(this@XMindActivity, R.color.bar_line), UiKit.dp(this@XMindActivity, 1f))
            setPadding(UiKit.dp(this@XMindActivity, 16f), UiKit.dp(this@XMindActivity, 14f), UiKit.dp(this@XMindActivity, 16f), UiKit.dp(this@XMindActivity, 20f))
        }
        val brand = UiKit.color(this, R.color.brand)
        val toolSel = UiKit.color(this, R.color.tool_sel)

        fun addRow(node: XMindNode, depth: Int, color: Int) {
            val isSel = node === selectedNode
            val rowWrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(
                    UiKit.dp(this@XMindActivity, 8f + depth * 18f),
                    UiKit.dp(this@XMindActivity, if (depth == 0) 6f else 5f),
                    UiKit.dp(this@XMindActivity, 6f),
                    UiKit.dp(this@XMindActivity, 5f),
                )
                background = UiKit.rippleRound(
                    this@XMindActivity,
                    if (isSel) toolSel else Color.TRANSPARENT,
                    8f,
                    if (isSel) brand else 0,
                    if (isSel) 1f else 0f,
                )
                setOnClickListener {
                    if (selectedNode === node) promptEditTitle(node)
                    else selectAndSync(node)
                }
                setOnLongClickListener {
                    selectAndSync(node)
                    showNodeActionSheet(node)
                    true
                }
            }

            val topLine = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            if (depth >= 1 && node.children.isNotEmpty()) {
                topLine.addView(TextView(this).apply {
                    text = if (node.folded) "▸" else "▾"
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(color)
                    layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@XMindActivity, 22f), UiKit.dp(this@XMindActivity, 24f))
                    setOnClickListener { toggleFoldNode(node) }
                })
            } else if (depth >= 1) {
                topLine.addView(TextView(this).apply {
                    text = when (depth) { 1 -> "▪"; 2 -> "•"; else -> "◦" }
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(color)
                    layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@XMindActivity, 22f), UiKit.dp(this@XMindActivity, 24f))
                })
            }

            val foldTag = if (node.folded && node.children.isNotEmpty()) "  (+${node.descendantCount()})" else ""
            val lblTag = if (node.labels.isNotEmpty()) "  [${node.labels.joinToString(", ")}]" else ""
            topLine.addView(TextView(this).apply {
                text = node.title + lblTag + foldTag
                setTextSize(TypedValue.COMPLEX_UNIT_SP, when (depth) { 0 -> 19f; 1 -> 15.5f; 2 -> 14.5f; else -> 13.5f })
                setTextColor(if (depth == 1) color else UiKit.color(this@XMindActivity, R.color.icon))
                paint.isFakeBoldText = depth <= 1
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })

            // Quick inline + child button
            topLine.addView(TextView(this).apply {
                text = "+"
                contentDescription = "添加子节点"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(brand)
                paint.isFakeBoldText = true
                background = UiKit.rippleRound(this@XMindActivity, Color.TRANSPARENT, 12f)
                layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@XMindActivity, 28f), UiKit.dp(this@XMindActivity, 28f))
                setOnClickListener {
                    selectAndSync(node)
                    promptAddChild(node)
                }
            })

            // Quick inline more actions button
            topLine.addView(UiKit.iconBtn(this, R.drawable.ic_more, "更多操作", sizeDp = 28f, padDp = 5f) {
                selectAndSync(node)
                showNodeActionSheet(node)
            })

            rowWrap.addView(topLine)

            if (node.note.isNotEmpty()) {
                rowWrap.addView(TextView(this).apply {
                    text = "注：${node.note}"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(UiKit.color(this@XMindActivity, R.color.icon_dim))
                    setPadding(UiKit.dp(this@XMindActivity, if (depth == 0) 2f else 22f), UiKit.dp(this@XMindActivity, 2f), 0, 0)
                    setOnClickListener {
                        selectAndSync(node)
                        promptEditNote(node)
                    }
                })
            }

            card.addView(rowWrap)
            if (!node.folded) {
                node.children.forEachIndexed { idx, ch ->
                    val c = if (depth == 0) XMindView.BRANCH_COLORS[idx % XMindView.BRANCH_COLORS.size] else color
                    addRow(ch, depth + 1, c)
                }
            }
        }
        addRow(s.root, 0, 0xFF3B66F5.toInt())
        outlineCol.addView(card)
    }

    private fun toggleSearch() {
        if (sheets.isEmpty()) return
        if (searchBar.visibility == View.VISIBLE) {
            searchBar.visibility = View.GONE; searchInput.setText(""); mapView.search("")
        } else {
            if (viewMode == ViewMode.OUTLINE) {
                viewMode = ViewMode.BALANCED; modeBtn.text = "脑图 ▾"
                outlineScroll.visibility = View.GONE; mapView.visibility = View.VISIBLE
                mapView.balancedLayout = true
            }
            searchBar.visibility = View.VISIBLE; searchInput.requestFocus()
        }
    }

    // ========================================================================= Export & Share

    private fun showActionMenu(anchor: View) {
        if (sheets.isEmpty()) return
        anchor.panel {
            section("当前导图")
            item(if (entryId != null) "保存当前修改" else "保存到书架", R.drawable.ic_save) { saveNowWithFeedback() }
            item("新建画布", R.drawable.ic_add_sheet) { promptAddSheet() }
            item("重命名当前画布", R.drawable.ic_pen) { promptRenameSheet(activeSheet) }
            section("转换")
            item("转为可手写批注的笔记本", R.drawable.ic_book) { convertToAnnotatableNotebook() }
            item("生成 Markdown 大纲", R.drawable.ic_leaf) { Knowledge.toMarkdown(this@XMindActivity, entryId, docTitle, sheets) }
            section("导出与分享")
            item("导出矢量 PDF", R.drawable.ic_pdf) { exportPdf() }
            item("导出当前画布 PNG", R.drawable.ic_image) { exportPng() }
            item("另存 XMind 到本地", R.drawable.ic_download) { saveXMindDoc.launch(Exporter.safeFileName(docTitle, "xmind")) }
            item("分享 XMind 源文件", R.drawable.ic_share) { shareXMindFile() }
        }
    }

    private fun openSplitWithNotebook() {
        if (entryId == null && !saveExternalToLibrary()) return
        val mapId = entryId ?: return
        val notebooks = Repo.all().filter { it.type == com.inknote.app.model.EntryType.NOTEBOOK }
            .sortedByDescending { it.modified }
        if (notebooks.isEmpty()) {
            toast("\u4e66\u67b6\u4e2d\u8fd8\u6ca1\u6709\u53ef\u7528\u4e8e\u5206\u5c4f\u7684\u7b14\u8bb0\u672c")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("\u9009\u62e9\u5de6\u4fa7\u7b14\u8bb0\u672c")
            .setItems(notebooks.map { it.name }.toTypedArray()) { _, index ->
                val selected = notebooks[index]
                saveNowWithFeedback()
                startActivity(Intent(this, EditorActivity::class.java)
                    .putExtra(EditorActivity.EXTRA_NOTEBOOK_ID, selected.id)
                    .putExtra(EditorActivity.EXTRA_SPLIT_XMIND_ID, mapId))
            }
            .setNegativeButton("\u53d6\u6d88", null)
            .show()
    }

    private fun shareXMindFile() {
        if (sheets.isEmpty()) return
        val snap = snapshotSheets()
        val orig = originalZipBytes
        val actId = sheets.getOrNull(activeSheet)?.id
        toast("正在打包 .xmind 文件…")
        App.bg {
            try {
                val bytes = XMindParser.serialize(snap, orig, actId)
                val f = File(Exporter.exportDir(this), Exporter.safeFileName(docTitle, "xmind"))
                Repo.atomicWrite(f, bytes)
                App.ui {
                    if (!isFinishing && !isDestroyed) {
                        Exporter.shareFile(this, f, "application/x-xmind", "分享 XMind 思维导图")
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                App.ui { if (!isFinishing && !isDestroyed) toast("打包分享失败：${e.message}") }
            }
        }
    }

    private fun convertToAnnotatableNotebook() {
        if (sheets.isEmpty()) return
        Toast.makeText(this, "正在转为可手写批注笔记本…", Toast.LENGTH_SHORT).show()
        val balanced = viewMode != ViewMode.LOGIC
        val parentId = entryId?.let { Repo.get(it)?.parentId }
        val nbTitle = "$docTitle（导图批注）"
        val snap = snapshotSheets()
        App.bg {
            val id = newId()
            val dir = Repo.notebookDir(id).apply { mkdirs() }
            try {
                val pdf = File(dir, "source.pdf")
                XMindView.exportSheetsToPdf(snap, balanced, pdf)
                File(dir, "origin.txt").writeText("XMIND")
                Repo.invalidateNotebookMeta(id)
                val entry = Repo.createFromPdfFile(id, pdf, nbTitle, parentId, 0xFF7C3AED.toInt())
                val nb = Repo.loadNotebook(entry.id)
                if (nb != null && nb.pages.isNotEmpty()) Exporter.saveCover(entry.id, nb.pages[0], dir, pdf)
                App.ui {
                    if (!isFinishing && !isDestroyed) {
                        startActivity(Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID, entry.id))
                    }
                }
            } catch (e: Exception) {
                dir.deleteRecursively()
                Repo.invalidateNotebookMeta(id)
                e.printStackTrace()
                App.ui { if (!isFinishing && !isDestroyed) Toast.makeText(this, "转换失败：${e.message}", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun exportPdf() {
        if (sheets.isEmpty()) return
        Toast.makeText(this, "正在导出矢量 PDF…", Toast.LENGTH_SHORT).show()
        val balanced = viewMode != ViewMode.LOGIC
        val snap = snapshotSheets()
        App.bg {
            try {
                val f = File(Exporter.exportDir(this), Exporter.safeFileName(docTitle, "pdf"))
                XMindView.exportSheetsToPdf(snap, balanced, f)
                App.ui { if (!isFinishing && !isDestroyed) Exporter.shareFile(this, f, "application/pdf", "分享思维导图 PDF") }
            } catch (e: Exception) { App.ui { if (!isFinishing && !isDestroyed) Toast.makeText(this, "导出失败", Toast.LENGTH_SHORT).show() } }
        }
    }

    private fun exportPng() {
        val s = currentSheet()?.deepCopy(newIds = false) ?: return
        Toast.makeText(this, "正在导出高清 PNG…", Toast.LENGTH_SHORT).show()
        val balanced = viewMode != ViewMode.LOGIC
        App.bg {
            try {
                val f = File(Exporter.exportDir(this), Exporter.safeFileName("${docTitle}_${s.title}", "png"))
                XMindView.exportSheetToPng(s, balanced, f)
                App.ui { if (!isFinishing && !isDestroyed) Exporter.shareFile(this, f, "image/png", "分享思维导图图片") }
            } catch (e: Exception) { App.ui { if (!isFinishing && !isDestroyed) Toast.makeText(this, "导出失败", Toast.LENGTH_SHORT).show() } }
        }
    }

    private fun saveExternalToLibrary(): Boolean {
        if (sheets.isEmpty()) return false
        return try {
            val bytes = XMindParser.serialize(sheets, originalZipBytes, sheets.getOrNull(activeSheet)?.id)
            val entry = Repo.createXMindFromBytes(docTitle, null, bytes)
            entryId = entry.id
            dirty = false
            externalModified = false
            Toast.makeText(this, "已保存到书架，后续修改将自动保存", Toast.LENGTH_SHORT).show()
            true
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(this, "保存失败：${e.message}", Toast.LENGTH_SHORT).show()
            false
        }
    }

    private fun promptRename() {
        val edit = EditText(this).apply {
            setText(docTitle)
            selectAll()
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val wrap = FrameLayout(this).apply { setPadding(UiKit.dp(this@XMindActivity, 20f), UiKit.dp(this@XMindActivity, 12f), UiKit.dp(this@XMindActivity, 20f), 0); addView(edit) }
        var dlgRef: AlertDialog? = null
        fun doRename() {
            val n = edit.text.toString().trim()
            if (n.isNotEmpty()) {
                docTitle = n
                titleTv.text = n
                entryId?.let { Repo.rename(it, n) }
            }
            dlgRef?.dismiss()
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("重命名思维导图")
            .setView(wrap)
            .setPositiveButton("确定") { _, _ -> doRename() }
            .setNegativeButton("取消", null)
            .create()
        dlgRef = dlg
        edit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { doRename(); true } else false
        }
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
        edit.requestFocus()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
