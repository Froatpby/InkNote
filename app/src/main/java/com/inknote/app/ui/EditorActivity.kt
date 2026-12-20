package com.inknote.app.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.inknote.app.App
import com.inknote.app.Prefs
import com.inknote.app.R
import com.inknote.app.SplitMemory
import com.inknote.app.validSplitRatio
import com.inknote.app.data.Exporter
import com.inknote.app.data.Versions
import com.inknote.app.data.LanSync
import com.inknote.app.data.NotebookSerializer
import com.inknote.app.data.Repo
import com.inknote.app.data.XMindParser
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.ink.OverlayView
import com.inknote.app.ink.PdfPages
import com.inknote.app.ink.Tool
import com.inknote.app.model.*
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.ext.tasklist.TaskListPlugin
import io.noties.markwon.linkify.LinkifyPlugin
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

class EditorActivity : AppearanceActivity() {

    companion object {
        const val EXTRA_NOTEBOOK_ID = "notebook_id"
        const val EXTRA_SPLIT_XMIND_ID = "split_xmind_id"
        private const val WIDTH_SLOT_COUNT = 5
        val openTabIds = ArrayList<String>()

        internal fun trialWidths(host: AppearanceActivity): FloatArray {
            val tools = (host as? EditorActivity)?.curTools ?: PaneToolState()
            return FloatArray(tools.widthSlots.size) { i ->
                val slot = tools.activeWidthSlot[i]
                if (host is EditorActivity) tools.widthSlots[i][slot] else {
                    val saved = Prefs.getInt("w5Slot_$i", slot).coerceIn(0, WIDTH_SLOT_COUNT - 1)
                    Prefs.getFloat("w5_${i}_$saved", tools.widthSlots[i][saved])
                }
            }
        }
    }

    private enum class SplitKind { NONE, NOTEBOOK, SAME_DOC_REF, MARKDOWN, XMIND }

    /** Per-pane tool snapshot so Left (e.g. PDF) and Right (e.g. Notebook) remember independent tools! */
    private class PaneToolState(
        var tool: Tool = Tool.PEN,
        val colorSlots: Array<IntArray> = arrayOf(
            intArrayOf(0xFF1F2430.toInt(), 0xFF2563EB.toInt(), 0xFFDC2626.toInt(), 0xFF16A34A.toInt()),
            intArrayOf(0xFF3A3F4A.toInt(), 0xFF2563EB.toInt(), 0xFFDC2626.toInt(), 0xFFEA580C.toInt()),
            intArrayOf(0x78FFE14D.toInt(), 0x786EE7B7.toInt(), 0x787DD3FC.toInt(), 0x78FDA4AF.toInt()),
            intArrayOf(0xFF193753.toInt(),0xFF205AC5.toInt(),0xFFBA3742.toInt(),0xFF148577.toInt())
        ).mapIndexed { i,a -> a + (if (i==2) UiKit.HL_COLORS.sliceArray(4..7) else UiKit.INK_COLORS.sliceArray(7..10)) }.toTypedArray(),
        val activeColorSlot: IntArray = intArrayOf(0, 0, 0, 0),
        val widthSlots: Array<FloatArray> = arrayOf(
            floatArrayOf(0.8f, 1.5f, 2.4f, 4.0f, 6.5f),
            floatArrayOf(0.8f, 1.5f, 2.4f, 4.0f, 6.5f),
            floatArrayOf(8f, 13f, 19f, 27f, 36f),
            floatArrayOf(.55f,.9f,1.4f,2f,3f),
        ),
        val activeWidthSlot: IntArray = intArrayOf(2, 2, 2, 2),
        var eraserPartial: Boolean = true,
        var eraserSizeDp: Float = 20f,
        var textSize: Float = 18f,
        var textColor: Int = 0xFF1F2430.toInt(),
        var tapeColor: Int = 0xFFF59E0B.toInt(),
        var tapeThickness: Float = 18f,
        var laserColor: Int = 0xFFEF4444.toInt(),
        var beforeEraser: Tool = Tool.PEN,
        var lastInk: Tool = Tool.PEN,
    ) {
        fun copy(): PaneToolState = PaneToolState(
            tool,
            Array(4) { colorSlots[it].copyOf() },
            activeColorSlot.copyOf(),
            Array(4) { widthSlots[it].copyOf() },
            activeWidthSlot.copyOf(),
            eraserPartial, eraserSizeDp, textSize, textColor, tapeColor, tapeThickness, laserColor, beforeEraser, lastInk,
        )

        fun copyFrom(o: PaneToolState) {
            tool = o.tool
            beforeEraser = o.beforeEraser
            lastInk = o.lastInk
            for (k in 0..3) {
                o.colorSlots[k].copyInto(colorSlots[k])
                activeColorSlot[k] = o.activeColorSlot[k]
                o.widthSlots[k].copyInto(widthSlots[k])
                activeWidthSlot[k] = o.activeWidthSlot[k]
            }
            eraserPartial = o.eraserPartial; eraserSizeDp = o.eraserSizeDp
            textSize = o.textSize; textColor = o.textColor
            tapeColor = o.tapeColor; tapeThickness = o.tapeThickness; laserColor = o.laserColor
        }
    }

    private inner class DocPane(
        val id: String,
        val notebook: Notebook,
        val dir: File,
        val pdf: PdfPages?,
        val canvas: InkCanvasView,
        val overlay: OverlayView,
        val toolState: PaneToolState,
        val isReadOnlyRef: Boolean = false,
    ) {
        var dirty = false
        var loadedGeneration = Repo.bookGeneration(id)
        var progressOwner: String? = null

        fun saveSplitPage() {
            val owner = progressOwner ?: return
            if (id !in deletedDraftIds && owner !in deletedDraftIds && !canvas.isInfinite) {
                Prefs.writeSplitPage(owner, id, canvas.currentPageIndex())
            }
        }
        var pendingSaveSeq: Long? = null
        var savedPage = notebook.lastPage
        var coverPending = !isReadOnlyRef && !Repo.coverFile(id).exists()
        fun dispose() { canvas.undo.clear(); pdf?.close() }
    }

    private lateinit var leftPane: DocPane
    private var savedForExit = false
    private var rightPane: DocPane? = null
    private var rightDocId: String = ""
    private var rightXMindLoadedAt: Long = 0L
    private var splitKind = SplitKind.NONE
    private var splitVertical = false // false = Left/Right, true = Top/Bottom
    private lateinit var activePane: DocPane

    private val canvas: InkCanvasView get() = activePane.canvas
    private val notebook: Notebook get() = activePane.notebook
    private val nbDir: File get() = activePane.dir
    private val pdfPages: PdfPages? get() = activePane.pdf

    // Top chrome
    private lateinit var tabBarWrap: LinearLayout
    private lateinit var tabRow: LinearLayout
    private lateinit var topBar: NotebookHeader
    private lateinit var toolBarWrap: PenRack
    private lateinit var tabDivider: View
    private lateinit var topDivider: View
    private lateinit var toolDivider: View

    private val titleTv get() = topBar.title
    private lateinit var bookmarkBtn: ImageButton
    private lateinit var solutionButton: TextView
    private lateinit var addQuestionButton: ImageButton

    private lateinit var undoBtn: ImageButton
    private lateinit var redoBtn: ImageButton
    private val inputMode get() = topBar.inputMode
    private val toolBtns = LinkedHashMap<Tool, ToolButtonView>()
    private val colorDots = ArrayList<ColorDotView>()
    private val widthDots = ArrayList<WidthDotView>()

    // Workspace & split screen
    private lateinit var stageOverlayHost: FrameLayout
    private lateinit var splitContainer: LinearLayout
    private lateinit var leftHost: FrameLayout
    private lateinit var leftCanvasBox: FrameLayout
    private lateinit var leftFocusBar: View
    private lateinit var splitHandle: FrameLayout
    private lateinit var splitGrip: View
    private lateinit var rightHost: LinearLayout
    private lateinit var rightHeaderTitle: TextView
    private lateinit var rightPagerBox: LinearLayout
    private lateinit var rightPrevBtn: TextView
    private lateinit var rightPageJumpBtn: TextView
    private lateinit var rightNextBtn: TextView
    private lateinit var rightEditDivider: View
    private lateinit var rightEditBox: LinearLayout
    private lateinit var rightUndoBtn: ImageButton
    private lateinit var rightRedoBtn: ImageButton
    private lateinit var rightAddPageBtn: ImageButton
    private lateinit var rightBody: FrameLayout
    private lateinit var rightFocusBar: View
    private var splitRatio = 0.5f
    private var splitPositionsReversed = false

    // Floating overlays
    private lateinit var selBar: LinearLayout
    private var barSelection: InkCanvasView.Selection? = null
    private var barHostWidth = 0
    private lateinit var selEditBtn: TextView
    private lateinit var selWrongBtn: TextView
    private lateinit var selCardBtn: TextView
    private lateinit var selColorBtn: TextView
    private lateinit var selCutBtn: TextView
    private lateinit var selDuplicateBtn: TextView
    private lateinit var pastePill: TextView
    private lateinit var cropBanner: LinearLayout
    private lateinit var pagePrevBtn: TextView
    private lateinit var pagePill: TextView
    private lateinit var pageNextBtn: TextView
    private lateinit var zoomPill: TextView
    private lateinit var exitFsBtn: TextView
    private var pasteTarget: Triple<Int, Float, Float>? = null
    private var cropMode = false
    private var cropSource: DocPane? = null
    private val pendingExcerpts = mutableSetOf<ImageDestination>()
    private var scratchPad: ScratchPad? = null
    private lateinit var dropPreview: DropPreview

    // Default tool state (loaded from Prefs; each pane maintains its own copy!)
    private val defaultToolState = PaneToolState()
    private val laserPalette = intArrayOf(0xFFEF4444.toInt(), 0xFF3B82F6.toInt(), 0xFF10B981.toInt(), 0xFFA855F7.toInt(),
        0xFFFF9800.toInt(),0xFFE91E63.toInt(),0xFF00BCD4.toInt(),0xFF2563EB.toInt())
    private val curTools: PaneToolState
        get() = if (::activePane.isInitialized) activePane.toolState else defaultToolState

    private var fullscreen = false
    private var activePopup: PopupWindow? = null
    private var activeOverviewDialog: PageOverviewDialog? = null
    private var rightLoadGen = 0
    private var exportBookId:String?=null
    private var pendingRange:IntArray?=null
    private var pendingScan:String?=null
    private var pendingSavePdfAll = true
    private var pendingSavePngPage = 0
    private val sessionSplitDraftIds = LinkedHashSet<String>()
    private val deletedDraftIds = HashSet<String>()

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) importImageUri(uri)
    }

    private val createPdfDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) savePdfToUri(uri, pendingSavePdfAll)
        pendingRange=null
        exportBookId=null
    }

    private val createPngDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if (uri != null) savePngToUri(uri, pendingSavePngPage)
    }

    private var saveBy = 0L
    private val autoSaveRunnable = Runnable {
        saveBy = 0L
        savePaneAsync(leftPane)
        rightPane?.let { savePaneAsync(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launchId = intent.getStringExtra(EXTRA_NOTEBOOK_ID) ?: run { finish(); return }
        val savedLeftId = savedInstanceState?.getString("leftId")?.takeIf { Repo.getActive(it) != null }
        val initialId = savedLeftId ?: launchId
        savedInstanceState?.getStringArrayList("openTabIds")?.let { savedTabs ->
            openTabIds.clear()
            openTabIds.addAll(savedTabs.filter { Repo.getActive(it) != null })
        }
        savedInstanceState?.getStringArrayList("draftIds")?.let { savedDrafts ->
            sessionSplitDraftIds.clear()
            sessionSplitDraftIds.addAll(savedDrafts)
        }
        if (savedInstanceState != null) {
            exportBookId=savedInstanceState.getString("exportBookId")
            pendingRange=savedInstanceState.getIntArray("range")
            pendingScan=savedInstanceState.getString("scan")
            pendingSavePdfAll = savedInstanceState.getBoolean("pendingSavePdfAll", true)
            pendingSavePngPage = savedInstanceState.getInt("pendingSavePngPage", 0)
        }

        // Smart default split direction based on tablet orientation
        val dm = resources.displayMetrics
        splitVertical = dm.heightPixels > dm.widthPixels

        loadToolPrefs()
        buildUi()
        if (!loadLeftNotebook(initialId)) {
            if (initialId != launchId && loadLeftNotebook(launchId)) {
                if (launchId !in openTabIds) openTabIds.add(0, launchId)
            } else {
                toast("无法打开笔记本")
                finish(); return
            }
        }
        if (leftPane.id !in openTabIds) openTabIds.add(leftPane.id)
        val requestedMap = intent.getStringExtra(EXTRA_SPLIT_XMIND_ID)?.takeIf {
            savedInstanceState == null && Repo.getActive(it)?.type == EntryType.XMIND
        }
        if (requestedMap != null) openRightXMind(requestedMap) else tryRestoreSplitMemory(leftPane.id)
        rebuildTabBar()
        updateToolUi()
        if(savedInstanceState==null && intent.getBooleanExtra("studyCrop",false)) {
            setActivePane(leftPane)
            setCropMode(true)
        }
        if(savedInstanceState==null) intent.getStringExtra("focus")?.let { raw ->
            val ref=Knowledge.meta(raw)
            if(ref.optString("page").isNotEmpty()) leftPane.canvas.post { focusRef(leftPane,ref) }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    cancelGap != null -> cancelGap?.invoke()
                    scratchPad?.visibility == View.VISIBLE -> scratchPad?.collapse()
                    cropMode -> setCropMode(false)
                    fullscreen -> setFullscreen(false)
                    else -> requestExitEditor()
                }
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::leftPane.isInitialized) outState.putString("leftId", leftPane.id)
        outState.putStringArrayList("openTabIds", ArrayList(openTabIds))
        outState.putStringArrayList("draftIds", ArrayList(sessionSplitDraftIds))
        outState.putString("scan",pendingScan)
        outState.putIntArray("range",pendingRange)
        outState.putString("exportBookId",exportBookId)
        outState.putBoolean("pendingSavePdfAll", pendingSavePdfAll)
        outState.putInt("pendingSavePngPage", pendingSavePngPage)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        activePopup?.dismiss()
        activePopup = null
        activeOverviewDialog?.takeIf { it.isShowing }?.updateLayout()
        if (::pastePill.isInitialized) pastePill.visibility = View.GONE
        if (::selBar.isInitialized) selBar.visibility = View.GONE
        if (::activePane.isInitialized) {
            activePane.canvas.post {
                if (isFinishing || isDestroyed) return@post
                val sel = activePane.canvas.selection ?: return@post
                val r = activePane.canvas.selectionScreenRect(sel)
                val locPane = IntArray(2); val locStage = IntArray(2)
                activePane.canvas.getLocationInWindow(locPane)
                stageOverlayHost.getLocationInWindow(locStage)
                val mapped = RectF(r)
                mapped.offset((locPane[0] - locStage[0]).toFloat(), (locPane[1] - locStage[1]).toFloat())
                positionSelectionBar(mapped)
            }
        }
    }

    private val syncPill get() = topBar.status
    private var foreground = false
    private var exchanging = false
    private var syncErrors = 0
    private val autoSync get() = Prefs.getInt("editorSync", 1) == 1
    private fun currentPanes() = listOfNotNull(leftPane, rightPane)
    private val liveSession = LanSync.EditorSession(accept = { x ->
        currentPanes().all { pane ->
            pane.id !in x.changed || (x.books[pane.id]?.let { it.pdfFile == pane.notebook.pdfFile } == true &&
                x.records["${pane.id}/e"]?.optLong("deletedAt") == 0L)
        }
    }, refresh = { x ->
        for (pane in currentPanes()) {
            val next = x.books[pane.id] ?: continue
            pane.savedPage = next.lastPage
            pane.coverPending = true
            pane.canvas.replaceSavedContent(next)
            pane.loadedGeneration = Repo.bookGeneration(pane.id)
            if (pane === rightPane) rightHeaderTitle.text = next.title
        }
        refreshTopBarForActivePane(); rebuildTabBar()
    })
    private val liveTick = Runnable { exchangeEditor(false) }
    private fun scheduleLive(delay: Long) {
        App.main.removeCallbacks(liveTick)
        if (foreground && LanSync.paired && autoSync) App.main.postDelayed(liveTick, delay)
    }
    private fun idleToSync(): Boolean = foreground && !isFinishing && !isDestroyed && hasWindowFocus() &&
        ::leftPane.isInitialized && !savedForExit && !cropMode && pendingExcerpts.isEmpty() && cancelGap == null &&
        activePopup?.isShowing != true && activeOverviewDialog?.isShowing != true &&
        currentPanes().none { it.dirty || it.pendingSaveSeq != null || it.canvas.busyForRefresh }

    private fun exchangeEditor(manual: Boolean) {
        if (!foreground || exchanging || !LanSync.paired || (!manual && !autoSync)) return
        if (!idleToSync()) {
            if (manual) toast("请先完成当前操作，稍后再同步")
            scheduleLive(950); return
        }
        exchanging = true
        if (manual || liveSession.generation != Repo.libraryGeneration.get()) topBar.syncState = "同步中"
        LanSync.start(canApply = { (manual || autoSync) && idleToSync() }, editor = liveSession) { ok, text ->
            exchanging = false
            if (!foreground) return@start
            val changed = currentPanes().any { it.dirty || it.pendingSaveSeq != null } ||
                (ok && liveSession.generation != Repo.libraryGeneration.get())
            val wait = text.contains("编辑") || text.contains("重试") || text.contains("正在进行")
            syncErrors = if (ok || changed || wait) 0 else minOf(4, syncErrors + 1)
            topBar.syncState = when {
                !autoSync -> "手动同步"
                changed || wait -> "待同步"
                !ok -> "未同步"
                text.contains("冲突") -> "有副本"
                else -> "已同步"
            }
            if (manual || text.contains("冲突")) toast(text)
            scheduleLive(if (changed || wait) 1300L else 2400L shl syncErrors)
        }
    }
    private fun showEditorSync() {
        val enabled = Switch(this).apply {
            text = "编辑时自动同步"; isChecked = autoSync
            setOnCheckedChangeListener { _, value ->
                Prefs.putInt("editorSync", if (value) 1 else 0)
                topBar.syncState = if (value) "待同步" else "手动同步"; scheduleLive(600)
            }
        }
        val body = column().apply {
            addView(enabled); addView(TextView(context).apply {
                text = LanSync.status + "\n同一局域网内，停笔并保存后自动交换更新。断开连接时仍会保存在本机。"
            })
        }
        AlertDialog.Builder(this).setTitle("电脑同步").setView(body).setNegativeButton("关闭", null)
            .setPositiveButton("立即同步") { _, _ ->
                if (currentPanes().all { (!it.dirty && it.pendingSaveSeq == null) || savePaneSyncAndCover(it) }) {
                    App.main.postDelayed({ exchangeEditor(true) }, 350)
                }
            }.show()
    }
    override fun onResume() {
        super.onResume()
        if (::leftPane.isInitialized && !isFinishing) {
            updateInputMode()
            if ((toolBarWrap.visibility == View.VISIBLE) != (!fullscreen && !Prefs.rackHidden)) updateRackVisibility()
            foreground = true
            for (pane in currentPanes()) {
                if (!pane.dirty && pane.pendingSaveSeq == null && pane.loadedGeneration != Repo.bookGeneration(pane.id)) {
                    val latest = Repo.loadNotebook(pane.id)
                    if (latest != null && latest.pdfFile == pane.notebook.pdfFile) {
                        pane.savedPage = latest.lastPage
                        pane.coverPending = true
                        pane.canvas.replaceSavedContent(latest); pane.loadedGeneration = Repo.bookGeneration(pane.id)
                    }
                }
            }
            syncPill.visibility = if (LanSync.paired) View.VISIBLE else View.GONE
            topBar.syncState = if (autoSync) "待同步" else "手动同步"
            liveSession.revision = ""; scheduleLive(1600)
        }
        if (splitKind == SplitKind.XMIND && rightDocId.isNotEmpty()) {
            val entry = Repo.getActive(rightDocId)
            if (entry == null) {
                closeSplitPane(clearMemory = false)
                return
            }
            rightHeaderTitle.text = "${entry.name}（XMind）"
            val f = Repo.xmindFile(rightDocId)
            if (f.exists() && f.lastModified() != rightXMindLoadedAt) {
                openRightXMind(rightDocId, restoring = true)
            }
        }
    }

    override fun onPause() {
        foreground = false; App.main.removeCallbacks(liveTick)
        super.onPause()
        rightPane?.saveSplitPage()
        scratchPad?.save()
        saveBy = 0L
        App.main.removeCallbacks(autoSaveRunnable)
        persistCurrentSplitMemory()
        if (savedForExit) return
        if (::leftPane.isInitialized && leftPane.id !in deletedDraftIds) savePaneSyncAndCover(leftPane)
        rightPane?.takeIf { !it.isReadOnlyRef && it.id !in deletedDraftIds }?.let { savePaneSyncAndCover(it) }
    }

    override fun onDestroy() {
        App.main.removeCallbacks(autoSaveRunnable)
        activePopup?.dismiss()
        activeOverviewDialog?.dismiss()
        activeOverviewDialog = null
        if (::leftPane.isInitialized) leftPane.dispose()
        rightPane?.dispose()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (event.isCtrlPressed && ::activePane.isInitialized) {
            when (keyCode) {
                KeyEvent.KEYCODE_Z -> { if (event.isShiftPressed) canvas.redoAction() else canvas.undoAction(); return true }
                KeyEvent.KEYCODE_V -> { pasteSystem(); return true }
                KeyEvent.KEYCODE_Y -> { canvas.redoAction(); return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    // ========================================================================= UI Build

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.color(this@EditorActivity, R.color.bar))
        }

        // ---- 1. Multi-Tab Strip
        tabBarWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(UiKit.color(this@EditorActivity, R.color.sidebar))
            setPadding(UiKit.dp(this@EditorActivity, 6f), UiKit.dp(this@EditorActivity, 4f), UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 4f))
        }
        val tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        tabScroll.addView(tabRow)
        tabBarWrap.addView(tabScroll)
        root.addView(tabBarWrap)

        tabDivider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@EditorActivity, 1f))
            setBackgroundColor(UiKit.color(this@EditorActivity, R.color.bar_line))
        }
        root.addView(tabDivider)

        topBar = NotebookHeader(this,
            back = { requestExitEditor() }, open = ::showOpenTabPicker, rename = { promptRename(leftPane) },
            sync = ::showEditorSync, menu = ::openCommands,
            split = { if (splitKind != SplitKind.NONE) showSplitActiveMenu(it) else showSplitPicker() },
            scratch = ::toggleScratch,
            textTool = { onToolClicked(Tool.TEXT, it) },
            excerpt = { setCropMode(!cropMode) },
            input = {
                Prefs.stylusOnly = !Prefs.stylusOnly
                updateInputMode()
                toast(if (Prefs.stylusOnly) "仅手写笔书写" else "手指和手写笔均可书写")
            },
            fold = { Prefs.rackHidden = !Prefs.rackHidden; updateRackVisibility() },
            settings = { openEditorPreferences() },
            undo = { canvas.undoAction() }, redo = { canvas.redoAction() }
        )
        root.addView(topBar)

        topDivider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@EditorActivity, 1f))
            setBackgroundColor(UiKit.color(this@EditorActivity, R.color.bar_line))
        }
        root.addView(topDivider)

        // ---- 3. Pen Tool Bar
        toolBarWrap = PenRack(this)
        undoBtn = UiKit.iconBtn(this, R.drawable.ic_undo, "撤销") { canvas.undoAction() }
        redoBtn = UiKit.iconBtn(this, R.drawable.ic_redo, "重做") { canvas.redoAction() }
        fun addTool(t: Tool, glyph: ToolGlyph) {
            toolBtns[t] = ToolButtonView(this, glyph) { onToolClicked(t, it) }
        }
        addTool(Tool.PEN, ToolGlyph.PEN)
        addTool(Tool.HIGHLIGHTER, ToolGlyph.HIGHLIGHTER)
        addTool(Tool.ERASER, ToolGlyph.ERASER)
        addTool(Tool.LASSO, ToolGlyph.LASSO)
        addTool(Tool.PENCIL, ToolGlyph.PENCIL)
        addTool(Tool.TEXT, ToolGlyph.TEXT)
        addTool(Tool.HAND, ToolGlyph.HAND)
        addTool(Tool.BALLPOINT, ToolGlyph.BALLPOINT)
        addTool(Tool.TAPE, ToolGlyph.TAPE)
        addTool(Tool.LASER, ToolGlyph.LASER)

        for (i in 0 until 8) {
            val dot = ColorDotView(this, 28f).apply {
                contentDescription = "快捷颜色 ${i + 1}"
                setOnClickListener { onColorSlotClicked(i) }
                setOnLongClickListener {
                    if (hasOwnPalette()) customToolColor() else showColorPalettePopup(inkIndex(), i)
                    true
                }
            }
            colorDots.add(dot)
            toolBarWrap.colors.addView(dot)
        }
        for (i in 0 until WIDTH_SLOT_COUNT) {
            val dot = WidthDotView(this, 28f).apply {
                contentDescription = "笔画粗细 ${i + 1}"
                setOnClickListener { onWidthSlotClicked(i, it) }
            }
            widthDots.add(dot)
            toolBarWrap.widths.addView(dot)
        }

        val extra = ToolButtonView(this, ToolGlyph.CASE, ::openPenCase)
        val palette = UiKit.iconBtn(this, R.drawable.ic_palette, "颜色与粗细", 38f, 9f) {
            if (toolBarWrap.compactColors) openInkOptions(it) else customToolColor()
        }
        updateInputMode()
        toolBarWrap.setup(dragHandle(), undoBtn, redoBtn, extra, palette,
            select = { onToolClicked(Tool.LASSO, it) }, browse = { onToolClicked(Tool.HAND, it) })
        root.addView(toolBarWrap)

        toolDivider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@EditorActivity, 1f))
            setBackgroundColor(UiKit.color(this@EditorActivity, R.color.bar_line))
        }
        root.addView(toolDivider)

        // ---- 4. Split-Screen Workspace
        stageOverlayHost = FrameLayout(this).apply {
            setBackgroundColor(UiKit.color(this@EditorActivity, R.color.desk))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        splitContainer = LinearLayout(this).apply {
            orientation = if (splitVertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        leftHost = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        leftCanvasBox = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        leftFocusBar = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@EditorActivity, 2.5f), Gravity.TOP)
            setBackgroundColor(UiKit.color(this@EditorActivity, R.color.brand))
            visibility = View.GONE
        }
        leftHost.addView(leftCanvasBox)
        leftHost.addView(leftFocusBar)

        // Resizable Split Handle (works both Horizontally and Vertically + Double-Tap resets 1:1!)
        splitGrip = View(this).apply {
            background = UiKit.roundBg(UiKit.color(this@EditorActivity, R.color.icon_dim), UiKit.dpF(this@EditorActivity, 2f))
        }
        splitHandle = FrameLayout(this).apply {
            setBackgroundColor(UiKit.color(this@EditorActivity, R.color.bar_line))
            visibility = View.GONE
            addView(splitGrip)
            var dragStart = 0f
            var startRatio = 0.5f
            var lastTapMs = 0L
            var moved = false
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        parent?.requestDisallowInterceptTouchEvent(true)
                        dragStart = if (splitVertical) ev.rawY else ev.rawX
                        startRatio = splitRatio
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val cur = if (splitVertical) ev.rawY else ev.rawX
                        if (abs(cur - dragStart) > UiKit.dp(this@EditorActivity, 4f)) moved = true
                        if (moved) {
                            val delta = (cur - dragStart) / splitSpace()
                            val next = limitedRatio(startRatio + if (splitPositionsReversed) -delta else delta)
                            if (next != splitRatio) {
                                splitRatio = next
                                resizePanes()
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            val now = System.currentTimeMillis()
                            if (now - lastTapMs < 320) {
                                splitRatio = 0.5f
                                applySplitLayout()
                                persistCurrentSplitMemory()
                                toast("分屏已重置为 1:1")
                                lastTapMs = 0L
                            } else lastTapMs = now
                        } else {
                            lastTapMs = 0L
                            persistCurrentSplitMemory()
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> { lastTapMs = 0L; true }
                    else -> true
                }
            }
        }

        // Right / Bottom Split Pane
        rightHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.color(this@EditorActivity, R.color.desk))
            visibility = View.GONE
        }
        rightFocusBar = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@EditorActivity, 2.5f))
            setBackgroundColor(UiKit.color(this@EditorActivity, R.color.brand))
            visibility = View.INVISIBLE
        }
        rightHost.addView(rightFocusBar)

        val rightHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(UiKit.color(this@EditorActivity, R.color.sidebar))
            setPadding(UiKit.dp(this@EditorActivity, 10f), UiKit.dp(this@EditorActivity, 5f), UiKit.dp(this@EditorActivity, 6f), UiKit.dp(this@EditorActivity, 5f))
        }
        rightHeaderTitle = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(UiKit.color(this@EditorActivity, R.color.icon))
            paint.isFakeBoldText = true
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            minWidth = UiKit.dp(this@EditorActivity, 32f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiKit.dp(this@EditorActivity, 6f)
            }
        }

        // Compact Pager Capsule: [ ‹  313/317  › ] — Prev / Jump-to-page / Next
        rightPagerBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.roundBg(
                UiKit.color(this@EditorActivity, R.color.bar),
                UiKit.dpF(this@EditorActivity, 14f),
                UiKit.color(this@EditorActivity, R.color.bar_line),
                UiKit.dp(this@EditorActivity, 1f),
            )
            setPadding(UiKit.dp(this@EditorActivity, 2f), 0, UiKit.dp(this@EditorActivity, 2f), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this@EditorActivity, 28f))
            visibility = View.GONE
        }
        rightPrevBtn = TextView(this).apply {
            text = "‹"
            contentDescription = "副屏上一页"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(UiKit.color(this@EditorActivity, R.color.icon))
            paint.isFakeBoldText = true
            background = UiKit.rippleRound(this@EditorActivity, Color.TRANSPARENT, 12f)
            layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@EditorActivity, 24f), UiKit.dp(this@EditorActivity, 24f))
            setOnClickListener {
                rightPane?.canvas?.prevPage(animated = true)
            }
        }
        rightPageJumpBtn = TextView(this).apply {
            text = "1/1"
            contentDescription = "输入页码跳转"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(UiKit.color(this@EditorActivity, R.color.brand))
            paint.isFakeBoldText = true
            isSingleLine = true
            setPadding(UiKit.dp(this@EditorActivity, 5f), 0, UiKit.dp(this@EditorActivity, 5f), 0)
            background = UiKit.rippleRound(this@EditorActivity, Color.TRANSPARENT, 10f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this@EditorActivity, 24f))
            setOnClickListener { rightPane?.let { rp -> showJumpToPageDialog(rp) } }
        }
        rightNextBtn = TextView(this).apply {
            text = "›"
            contentDescription = "副屏下一页"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(UiKit.color(this@EditorActivity, R.color.icon))
            paint.isFakeBoldText = true
            background = UiKit.rippleRound(this@EditorActivity, Color.TRANSPARENT, 12f)
            layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@EditorActivity, 24f), UiKit.dp(this@EditorActivity, 24f))
            setOnClickListener {
                rightPane?.canvas?.nextPage(animated = true)
            }
        }
        rightPagerBox.addView(rightPrevBtn)
        rightPagerBox.addView(rightPageJumpBtn)
        rightPagerBox.addView(rightNextBtn)

        // Subtle divider + compact right-pane edit actions (Undo / Redo / Add Page)
        rightEditDivider = View(this).apply {
            setBackgroundColor(UiKit.color(this@EditorActivity, R.color.bar_line))
            layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@EditorActivity, 1f), UiKit.dp(this@EditorActivity, 16f)).apply {
                marginStart = UiKit.dp(this@EditorActivity, 6f)
                marginEnd = UiKit.dp(this@EditorActivity, 4f)
            }
            visibility = View.GONE
        }
        rightEditBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        rightUndoBtn = UiKit.iconBtn(this, R.drawable.ic_undo, "副屏撤销", sizeDp = 26f, padDp = 4.5f) {
            rightPane?.takeIf { !it.isReadOnlyRef }?.canvas?.undoAction()
        }
        rightRedoBtn = UiKit.iconBtn(this, R.drawable.ic_redo, "副屏重做", sizeDp = 26f, padDp = 4.5f) {
            rightPane?.takeIf { !it.isReadOnlyRef }?.canvas?.redoAction()
        }
        rightAddPageBtn = UiKit.iconBtn(this, R.drawable.ic_page_add, "副屏加新页", sizeDp = 26f, padDp = 4.5f) {
            rightPane?.takeIf { !it.isReadOnlyRef && !it.canvas.isInfinite }?.let { rp ->
                rp.canvas.addPageAfter(rp.canvas.currentPageIndex())
                toast("副屏已添加新页")
            }
        }
        rightEditBox.addView(rightUndoBtn)
        rightEditBox.addView(rightRedoBtn)
        rightEditBox.addView(rightAddPageBtn)

        val rightMoreBtn = UiKit.iconBtn(this, R.drawable.ic_tune, "副屏选项", sizeDp = 28f, padDp = 5f) { showSplitActiveMenu(it, secondary = true) }.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.marginStart = UiKit.dp(this@EditorActivity, 2f)
        }
        val rightCloseBtn = UiKit.iconBtn(this, R.drawable.ic_close, "关闭分屏", sizeDp = 28f, padDp = 5f) { closeSplitPane() }

        val rightToolsScroll = object : HorizontalScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val availW = MeasureSpec.getSize(widthMeasureSpec)
                val wSpec = if (availW > 0 && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.EXACTLY) {
                    val maxW = (availW - UiKit.dp(context, 136f)).coerceAtLeast(UiKit.dp(context, 64f))
                    MeasureSpec.makeMeasureSpec(minOf(availW, maxW), MeasureSpec.AT_MOST)
                } else widthMeasureSpec
                super.onMeasure(wSpec, heightMeasureSpec)
            }
        }.apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val rightToolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        rightToolsRow.addView(rightPagerBox)
        rightToolsRow.addView(rightEditDivider)
        rightToolsRow.addView(rightEditBox)
        rightToolsScroll.addView(rightToolsRow)

        rightHeader.addView(rightHeaderTitle)
        rightHeader.addView(rightToolsScroll)
        rightHeader.addView(rightMoreBtn)
        rightHeader.addView(rightCloseBtn)
        rightHost.addView(rightHeader)
        rightHost.addOnLayoutChangeListener { _,left,_,right,_,_,_,_,_ ->
            val width = right - left
            rightToolsScroll.visibility = if (width < UiKit.dp(this, 240f)) View.GONE else View.VISIBLE
            rightHeaderTitle.visibility = if (width < UiKit.dp(this, 152f)) View.GONE else View.VISIBLE
        }
        rightHost.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@EditorActivity, 1f))
            setBackgroundColor(UiKit.color(this@EditorActivity, R.color.bar_line))
        })
        rightBody = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        rightHost.addView(rightBody)

        splitContainer.addView(leftHost)
        splitContainer.addView(splitHandle)
        splitContainer.addView(rightHost)
        stageOverlayHost.addView(splitContainer)
        dropPreview = DropPreview(this)
        stageOverlayHost.addView(dropPreview, FrameLayout.LayoutParams(-1,-1))
        splitContainer.addOnLayoutChangeListener { _,l,t,r,b,ol,ot,or,ob ->
            if (splitKind != SplitKind.NONE && (r-l != or-ol || b-t != ob-ot)) {
                val next = limitedRatio(splitRatio)
                if (next != splitRatio) { splitRatio = next; resizePanes() }
                scratchPad?.fit(leftHost)
            }
        }

        // Floating selection actions
        selBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiKit.dp(this@EditorActivity, 6f), UiKit.dp(this@EditorActivity, 4f), UiKit.dp(this@EditorActivity, 6f), UiKit.dp(this@EditorActivity, 4f))
            background = UiKit.roundBg(UiKit.color(this@EditorActivity, R.color.bar), UiKit.dpF(this@EditorActivity, 14f), UiKit.color(this@EditorActivity, R.color.bar_line), UiKit.dp(this@EditorActivity, 1f))
            elevation = UiKit.dpF(this@EditorActivity, 6f)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        fun selAction(label: String, tint: Int = UiKit.color(this, R.color.icon), onClick: (View) -> Unit): TextView = TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(tint)
            setPadding(UiKit.dp(this@EditorActivity, 9f), UiKit.dp(this@EditorActivity, 6f), UiKit.dp(this@EditorActivity, 9f), UiKit.dp(this@EditorActivity, 6f))
            background = UiKit.rippleRound(this@EditorActivity, Color.TRANSPARENT, 8f)
            setOnClickListener(onClick)
        }
        selEditBtn = selAction("编辑") {
            val selected = canvas.selection ?: return@selAction
            when (val item = selected.items.singleOrNull()) {
                is TextItem -> {
                    canvas.clearSelection()
                    showTextDialog(selected.page, item, item.x, item.y)
                }
                is ImageItem -> editPhoto(File(nbDir, item.fileName), item, selected.page)
                else -> Unit
            }
        }
        selWrongBtn = selAction("加入错题本", UiKit.color(this, R.color.brand)) { editStudySelection(Study.Kind.WRONG) }
        selCardBtn = selAction("制作复习卡片", UiKit.color(this, R.color.brand)) { editStudySelection(Study.Kind.REVIEW) }
        selColorBtn = selAction("改色") { showRecolorPopup() }
        selCutBtn = selAction("剪切") { canvas.cutSelection(); toast("已剪切") }
        selDuplicateBtn = selAction("再制") { canvas.duplicateSelection() }
        selBar.addView(selEditBtn)
        selBar.addView(selColorBtn)
        selBar.addView(selAction("复制") { canvas.copySelection(); toast("已复制，套索点空白处可粘贴") })
        selBar.addView(selCutBtn)
        selBar.addView(selDuplicateBtn)
        selBar.addView(selWrongBtn)
        selBar.addView(selCardBtn)
        selBar.addView(selAction("资料", UiKit.color(this, R.color.brand)) { selectionMenu(it) })
        selBar.addView(selAction("删除", UiKit.color(this, R.color.danger)) { canvas.deleteSelection() })
        stageOverlayHost.addView(selBar)

        pastePill = UiKit.pillText(this, "粘贴到这里") {
            pasteTarget?.let { (pi, x, y) -> if (!canvas.paste(pi, x, y)) toast("粘贴失败，未插入内容") }
            it.visibility = View.GONE
        }.apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        stageOverlayHost.addView(pastePill)

        cropBanner = LinearLayout(this).apply {
            val ctx=this@EditorActivity
            fun dp(n:Int)=UiKit.dp(ctx,n.toFloat())
            gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(6),dp(4),dp(6),dp(4))
            background=UiKit.roundBg(UiKit.color(ctx,R.color.bar),dp(24).toFloat(),UiKit.color(ctx,R.color.bar_line),dp(1))
            elevation=dp(6).toFloat()
            visibility=View.GONE
            layoutParams=FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin=dp(10);bottomMargin=dp(10)
            }
            addView(ctx.command("取消") { setCropMode(false) }.apply { textSize=13f })
            addView(TextView(ctx).apply {
                text="拖动四边或四角调整"
                textSize=12f
                gravity=Gravity.CENTER
                setTextColor(UiKit.color(ctx,R.color.icon_dim))
                setPadding(dp(9),0,dp(16),0)
            },LinearLayout.LayoutParams(-2,-2,1f))
            addView(ctx.command("完成摘录") {
                cropSource?.canvas?.confirmCropCapture(::toast) ?: toast("请先框选摘录区域")
            }.apply {
                textSize=13f
                minHeight=dp(36)
                setTextColor(UiKit.color(ctx,R.color.bar))
                background=UiKit.rippleRound(ctx,UiKit.color(ctx,R.color.brand),20f)
            })
        }
        stageOverlayHost.addView(cropBanner)

        // Bottom-right HUD (Zoom pill + [ ‹ | 1 / N | › ] Page Navigation Capsule)
        val hud = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = UiKit.dp(this@EditorActivity, 16f)
                bottomMargin = UiKit.dp(this@EditorActivity, 14f)
            }
        }
        zoomPill = UiKit.pillText(this, "100%") { canvas.zoomToFit() }.apply { visibility = View.GONE }
        hud.addView(zoomPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(this@EditorActivity, 8f) })

        val pagerCapsule = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.roundBg(
                UiKit.color(this@EditorActivity, R.color.bar),
                UiKit.dpF(this@EditorActivity, 18f),
                UiKit.color(this@EditorActivity, R.color.bar_line),
                UiKit.dp(this@EditorActivity, 1f),
            )
            elevation = UiKit.dpF(this@EditorActivity, 2f)
            setPadding(UiKit.dp(this@EditorActivity, 3f), UiKit.dp(this@EditorActivity, 2f), UiKit.dp(this@EditorActivity, 3f), UiKit.dp(this@EditorActivity, 2f))
        }
        pagePrevBtn = TextView(this).apply {
            text = "‹"
            contentDescription = "上一页"
            tooltipText = "上一页"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(UiKit.color(this@EditorActivity, R.color.icon))
            paint.isFakeBoldText = true
            background = UiKit.rippleRound(this@EditorActivity, Color.TRANSPARENT, 14f)
            layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@EditorActivity, 32f), UiKit.dp(this@EditorActivity, 30f))
            setOnClickListener { canvas.prevPage(animated = true) }
        }
        pagePill = TextView(this).apply {
            text = "1 / 1"
            contentDescription = "页面管理（长按跳转页码）"
            tooltipText = "点击页面管理，长按跳转页码"
            gravity = Gravity.CENTER
            isSingleLine = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(UiKit.color(this@EditorActivity, R.color.icon))
            paint.isFakeBoldText = true
            setPadding(UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 4f), UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 4f))
            background = UiKit.rippleRound(this@EditorActivity, Color.TRANSPARENT, 14f)
            setOnClickListener { if (!canvas.isInfinite) openPageOverview() else canvas.fitInfiniteContent() }
            setOnLongClickListener {
                if (!canvas.isInfinite) { showJumpToPageDialog(activePane); true } else false
            }
        }
        pageNextBtn = TextView(this).apply {
            text = "›"
            contentDescription = "下一页"
            tooltipText = "下一页"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(UiKit.color(this@EditorActivity, R.color.icon))
            paint.isFakeBoldText = true
            background = UiKit.rippleRound(this@EditorActivity, Color.TRANSPARENT, 14f)
            layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@EditorActivity, 32f), UiKit.dp(this@EditorActivity, 30f))
            setOnClickListener { canvas.nextPage(animated = true) }
        }
        bookmarkBtn = UiKit.iconBtn(this, R.drawable.ic_mark, "书签标记（长按命名）", 32f, 7f) {
            toggleBookmark()
        }.apply {
            setOnLongClickListener { promptBookmarkLabel(canvas.currentPageIndex()); true }
        }
        addQuestionButton=UiKit.iconBtn(this,R.drawable.ic_note_insert,"添加错题",36f,8f) {
            val origin=WrongBooks.source(notebook) ?: return@iconBtn
            if (currentPanes().all { savePaneSyncAndCover(it) }) {
                prepare("正在读取摘录…",{ Study.scan(Study.Kind.WRONG) }) { shelf ->
                    Study.addFromShelf(this,Study.Kind.WRONG,shelf,origin)
                }
            }
        }
        solutionButton=UiKit.pillText(this,"查看解析") {
            val pane=activePane
            val index=pane.canvas.currentPageIndex()
            val nb=pane.notebook
            val spread=if(nb.layoutMode==LayoutMode.HORIZONTAL_DOUBLE) listOf(index/2*2,index/2*2+1) else listOf(index)
            val questions=spread.mapNotNull { nb.pages.getOrNull(it) }.filter { WrongBooks.key(it,nb.id)!=null }
            if (questions.isEmpty() || !currentPanes().all { savePaneSyncAndCover(it) }) return@pillText
            fun open(page:Page)=SolutionSheet.open(this,nb,page,pane.canvas)
            if(questions.size==1) open(questions.first())
            else chooseItem("查看哪一题的解析",questions.map { "第 ${nb.pages.indexOf(it)+1} 页  "+it.bookmarkLabel }) {
                open(questions[it])
            }
        }.apply {
            setTextColor(UiKit.color(context,R.color.brand))
            paint.isFakeBoldText=true
        }
        pagerCapsule.addView(addQuestionButton)
        pagerCapsule.addView(solutionButton)
        pagerCapsule.addView(bookmarkBtn)
        pagerCapsule.addView(pagePrevBtn)
        pagerCapsule.addView(pagePill)
        pagerCapsule.addView(pageNextBtn)
        hud.addView(pagerCapsule)
        stageOverlayHost.addView(hud)

        exitFsBtn = UiKit.pillText(this, "退出全屏") { setFullscreen(false) }.apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                topMargin = UiKit.dp(this@EditorActivity, 14f)
                marginEnd = UiKit.dp(this@EditorActivity, 14f)
            }
        }
        stageOverlayHost.addView(exitFsBtn)

        root.addView(stageOverlayHost)
        stageOverlayHost.addOnLayoutChangeListener { host,_,_,_,_,_,_,_,_ ->
            if (toolBarWrap.parent === host && toolBarWrap.isShown) {
                toolBarWrap.x = toolBarWrap.x.coerceIn(0f, maxOf(0,host.width-toolBarWrap.width).toFloat())
                toolBarWrap.y = toolBarWrap.y.coerceIn(0f, maxOf(0,host.height-toolBarWrap.height).toFloat())
            }
        }
        applyDock()
        arrangeTools()
        UiKit.applySystemBarInsets(root)
        setContentView(root)
        applySplitLayout()
    }

    // ========================================================================= Pane & Tab Management

    private fun isActivePane(pane: DocPane): Boolean = ::activePane.isInitialized && activePane === pane

    private fun createDocPane(
        id: String,
        host: FrameLayout,
        readOnlyRef: Boolean = false,
        initialTools: PaneToolState = defaultToolState.copy(),
        preloadedNb: Notebook? = null,
        progressOwner: String? = null,
    ): DocPane? {
        val nb = preloadedNb ?: Repo.loadNotebook(id) ?: return null
        if (nb.pages.isEmpty()) nb.pages.add(Page())
        val dir = Repo.notebookDir(id)
        val pf = nb.pdfFile?.let { File(dir, it) }?.takeIf { it.exists() }
        val pdf = if (pf != null) try { PdfPages(pf) } catch (e: Exception) { e.printStackTrace(); null } else null

        val cv = InkCanvasView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            this.displayWhite = Palette.current.paper
            setFrameColor(Palette.current[R.color.brand])
            this.readOnly = readOnlyRef
            this.cropCaptureMode = cropMode
        }
        val ov = OverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        cv.overlay = ov
        host.removeAllViews()
        host.addView(cv)
        host.addView(ov)

        val pane = DocPane(id, nb, dir, pdf, cv, ov, initialTools, readOnlyRef)
        applyToolStateToCanvas(cv, pane.toolState)
        pane.progressOwner = progressOwner
        cv.setDocument(nb, dir, pdf, progressOwner?.let { Prefs.readSplitPage(it, id) })
        cv.listener = object : InkCanvasView.Listener {
            override fun onSelectionDrag(s: InkCanvasView.Selection, x: Float, y: Float, grip: PointF, drop: Boolean): Boolean =
                dragBetweenPanes(pane, s, x, y, grip, drop)
            override fun onDragEnd() = dropPreview.endDrag()
            override fun onCanvasTouched() {
                if (dropPreview.visibility == View.VISIBLE) dropPreview.clear()
                if (cropMode && cropSource !== pane) {
                    cropSource?.canvas?.apply { cropCaptureMode = false; cropCaptureMode = true }
                    cropSource = pane
                }
                if (!readOnlyRef && !isActivePane(pane)) setActivePane(pane)
            }
            override fun onCropFrameChanged(screenRect: RectF) {
                if (!cropMode || cropSource !== pane) return
                val location = cv.originIn(stageOverlayHost)
                val top = screenRect.top+location.y
                val bottom = screenRect.bottom+location.y
                val reserve = cropBanner.height + UiKit.dp(this@EditorActivity,34f)
                positionCropActions(top < reserve && (top+bottom)/2 < stageOverlayHost.height/2)
            }
            override fun cropDestinationError(pageIndex: Int): String? {
                val receiver = if (pane.isReadOnlyRef) opposite(pane) else pane
                if (receiver == null || receiver.canvas.readOnly) return "请先打开可编辑的笔记"
                val index = if (receiver === pane) pageIndex else receiver.canvas.currentPageIndex()
                val page = receiver.notebook.pages.getOrNull(index) ?: return "目标页面已变更，请重新框选"
                return if (page.canInsert()) null else "请先切换到可编辑的图层"
            }
            override fun onCropCaptured(pageIndex: Int, pageRect: RectF) {
                handleCropCaptured(pane, pageIndex, pageRect)
            }
            override fun onPageInfo(current: Int, total: Int) {
                if (rightPane === pane) {
                    updateRightPagerUi(pane, current, total)
                }
                if (isActivePane(pane)) {
                    updateMainPagerUi(pane, current, total)
                    updateBookmarkIcon()
                }
            }
            override fun onUndoChanged(canUndo: Boolean, canRedo: Boolean) {
                if (isActivePane(pane)) updateUndoButtons(canUndo, canRedo)
                if (rightPane === pane && !pane.isReadOnlyRef) updateRightUndoButtons(canUndo, canRedo)
            }
            override fun onSelectionChanged(screenRect: RectF?) {
                if (!isActivePane(pane)) return
                pastePill.visibility = View.GONE
                if (screenRect == null) { barSelection = null; selBar.visibility = View.GONE; return }
                val locPane = IntArray(2); val locStage = IntArray(2)
                pane.canvas.getLocationInWindow(locPane)
                stageOverlayHost.getLocationInWindow(locStage)
                val mapped = RectF(screenRect)
                mapped.offset((locPane[0] - locStage[0]).toFloat(), (locPane[1] - locStage[1]).toFloat())
                positionSelectionBar(mapped)
            }
            override fun onTextRequest(pageIndex: Int, existing: TextItem?, x: Float, y: Float) {
                if (readOnlyRef) return
                setActivePane(pane)
                showTextDialog(pageIndex, existing, x, y)
            }
            override fun onLassoTap(pageIndex: Int, x: Float, y: Float, sx: Float, sy: Float) {
                if (readOnlyRef) return
                setActivePane(pane)
                if (InkCanvasView.clipboard.isEmpty()) { pastePill.visibility = View.GONE; return }
                val locPane = IntArray(2); val locStage = IntArray(2)
                pane.canvas.getLocationInWindow(locPane)
                stageOverlayHost.getLocationInWindow(locStage)
                val mx = sx + (locPane[0] - locStage[0])
                val my = sy + (locPane[1] - locStage[1])
                pasteTarget = Triple(pageIndex, x, y)
                pastePill.visibility = View.VISIBLE
                pastePill.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                val px = (mx - pastePill.measuredWidth / 2f).coerceIn(12f, (stageOverlayHost.width - pastePill.measuredWidth - 12).toFloat().coerceAtLeast(12f))
                val py = (my - pastePill.measuredHeight - UiKit.dp(this@EditorActivity, 12f)).coerceIn(12f, (stageOverlayHost.height - pastePill.measuredHeight - 12).toFloat().coerceAtLeast(12f))
                pastePill.x = px; pastePill.y = py
            }
            override fun onContentChanged() {
                if (!readOnlyRef) { pane.dirty = true; scheduleSave() }
            }
            override fun onErased() {
                if(pane.toolState.tool==Tool.ERASER && Prefs.getInt("autoPen",0)==1) {
                    val restored = pane.toolState.beforeEraser
                    pane.canvas.tool = restored
                    onToolChanged(restored)
                }
            }
            override fun onToolChanged(tool: Tool) {
                pane.toolState.tool = tool
                if (!Prefs.splitIndependentTools) syncToolToOtherPane(pane)
                if (isActivePane(pane)) updateToolUi()
            }
            override fun onScaleChanged(ratio: Float) {
                if (isActivePane(pane)) updateZoomPill(ratio)
            }
            override fun onScribbleErased() {
                toast("已涂抹擦除（可撤销）")
            }
        }
        return pane
    }

    private fun loadLeftNotebook(id: String): Boolean {
        if (::leftPane.isInitialized && leftPane.id == id) return true
        rightPane?.takeIf { (it.id == id || it.canvas.undo.hasSharedMoves) && !it.isReadOnlyRef }?.let {
            if (!savePaneSyncAndCover(it)) return false
        }
        val nb = Repo.loadNotebook(id) ?: return false
        if (scratchPad?.save() == false) return false
        if (::leftPane.isInitialized) {
            if (!savePaneSyncAndCover(leftPane)) return false
            if (cropMode) setCropMode(false)
            leftPane.dispose()
        }
        val pane = createDocPane(id, leftCanvasBox, preloadedNb = nb) ?: return false
        rightPane?.let { right ->
            right.saveSplitPage()
            if (!right.isReadOnlyRef && right.id != id) {
                right.progressOwner = id
                right.canvas.restoreSplitPage(Prefs.readSplitPage(id, right.id))
            }
        }
        scratchPad?.let { stageOverlayHost.removeView(it) }
        scratchPad = null
        leftPane = pane
        setActivePane(pane)
        return true
    }

    private fun setActivePane(pane: DocPane) {
        if (::activePane.isInitialized && activePane !== pane) activePane.canvas.clearSelection()
        activePane = pane
        selBar.visibility = View.GONE
        pastePill.visibility = View.GONE
        updatePaneIndicators()
        refreshTopBarForActivePane()
    }

    private fun updatePaneIndicators() {
        val isSplit = splitKind != SplitKind.NONE
        leftFocusBar.visibility = if (isSplit && isActivePane(leftPane)) View.VISIBLE else View.GONE
        rightFocusBar.visibility = if (isSplit && rightPane != null && !rightPane!!.isReadOnlyRef && isActivePane(rightPane!!)) View.VISIBLE else View.INVISIBLE
    }

    private fun refreshTopBarForActivePane() {
        val nb = activePane.notebook
        val inf = nb.isInfiniteCanvas
        titleTv.text = leftPane.notebook.title
        topBar.document(inf)
        updateCropPillStyle()
        updateMainPagerUi(activePane, activePane.canvas.currentPageIndex(), nb.pages.size)
        updateBookmarkIcon()
        updateUndoButtons(activePane.canvas.undo.canUndo, activePane.canvas.undo.canRedo)
        updateZoomPill(activePane.canvas.zoomRatio())
        updateSplitPillStyle()
    }

    private fun updateUndoButtons(canUndo: Boolean, canRedo: Boolean) {
        topBar.history(canUndo,canRedo)
        undoBtn.isEnabled = canUndo; undoBtn.alpha = if (canUndo) 1f else 0.32f
        redoBtn.isEnabled = canRedo; redoBtn.alpha = if (canRedo) 1f else 0.32f
    }

    private fun updateRightUndoButtons(canUndo: Boolean, canRedo: Boolean) {
        rightUndoBtn.isEnabled = canUndo; rightUndoBtn.alpha = if (canUndo) 1f else 0.30f
        rightRedoBtn.isEnabled = canRedo; rightRedoBtn.alpha = if (canRedo) 1f else 0.30f
    }

    private fun formatPageRange(pane: DocPane, current: Int, total: Int, compact: Boolean): String {
        val sep = if (compact) "/" else " / "
        if (pane.notebook.layoutMode == LayoutMode.HORIZONTAL_DOUBLE && total > 1) {
            val base = (current / 2) * 2
            return if (base + 1 < total) "${base + 1}-${base + 2}$sep$total" else "${base + 1}$sep$total"
        }
        return "${current + 1}$sep$total"
    }

    private fun updateMainPagerUi(pane: DocPane, current: Int, total: Int) {
        fun isQuestion(i:Int)=pane.notebook.pages.getOrNull(i)?.let { WrongBooks.key(it,pane.id)!=null }==true
        val question=isQuestion(current) || (pane.notebook.layoutMode==LayoutMode.HORIZONTAL_DOUBLE && isQuestion(current xor 1))
        solutionButton.visibility=if(question) View.VISIBLE else View.GONE
        addQuestionButton.visibility=solutionButton.visibility
        bookmarkBtn.visibility = if (pane.canvas.isInfinite) View.GONE else View.VISIBLE
        if (pane.canvas.isInfinite) {
            pagePrevBtn.visibility = View.GONE
            pageNextBtn.visibility = View.GONE
            pagePill.text = "∞ 无限画布"
            return
        }
        pagePrevBtn.visibility = View.VISIBLE
        pageNextBtn.visibility = View.VISIBLE
        pagePill.text = formatPageRange(pane, current, total, compact = false)
        val hasPrev = pane.canvas.hasPrevPage()
        val hasNext = pane.canvas.hasNextPage()
        pagePrevBtn.isEnabled = hasPrev; pagePrevBtn.alpha = if (hasPrev) 1f else 0.28f
        pageNextBtn.isEnabled = hasNext; pageNextBtn.alpha = if (hasNext) 1f else 0.28f
    }

    private fun updateRightPagerUi(pane: DocPane, current: Int, total: Int) {
        if (pane.canvas.isInfinite || total <= 0) {
            rightPagerBox.visibility = View.GONE
            return
        }
        rightPagerBox.visibility = View.VISIBLE
        rightPageJumpBtn.text = formatPageRange(pane, current, total, compact = true)
        val hasPrev = pane.canvas.hasPrevPage()
        val hasNext = pane.canvas.hasNextPage()
        rightPrevBtn.isEnabled = hasPrev; rightPrevBtn.alpha = if (hasPrev) 1f else 0.28f
        rightNextBtn.isEnabled = hasNext; rightNextBtn.alpha = if (hasNext) 1f else 0.28f
    }

    private fun showJumpToPageDialog(pane: DocPane) {
        if (pane.canvas.isInfinite) return
        val total = pane.notebook.pages.size
        if (total <= 1) { toast("当前文档仅有 1 页"); return }
        val cur = pane.canvas.currentPageIndex()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@EditorActivity, 20f), UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 20f), UiKit.dp(this@EditorActivity, 4f))
        }
        val edit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_GO
            hint = "输入页码（1 ~ $total）"
            setText("${cur + 1}")
            selectAll()
            isSingleLine = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        }
        box.addView(edit)

        var dialog: AlertDialog? = null
        fun jumpTo(targetOneBased: Int): Boolean {
            if (targetOneBased !in 1..total) {
                toast("请输入 1 ~ $total 之间的页码")
                return false
            }
            pane.canvas.scrollToPage(targetOneBased - 1, animated = false)
            dialog?.dismiss()
            return true
        }

        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(this@EditorActivity, 10f), 0, 0)
        }
        fun quickChip(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(UiKit.color(this@EditorActivity, R.color.icon))
            setPadding(UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 6f), UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 6f))
            background = UiKit.rippleRound(this@EditorActivity, UiKit.color(this@EditorActivity, R.color.sidebar), 12f, UiKit.color(this@EditorActivity, R.color.bar_line), 1f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(this@EditorActivity, 6f) }
            setOnClickListener { onClick() }
        }
        quickRow.addView(quickChip("首页 (1)") { jumpTo(1) })
        quickRow.addView(quickChip("上一页") { pane.canvas.prevPage(animated = false); dialog?.dismiss() })
        quickRow.addView(quickChip("下一页") { pane.canvas.nextPage(animated = false); dialog?.dismiss() })
        quickRow.addView(quickChip("末页 ($total)") { jumpTo(total) }.apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = 0 })
        box.addView(quickRow)

        val dlg = AlertDialog.Builder(this)
            .setTitle("跳转到指定页（共 $total 页）")
            .setView(box)
            .setPositiveButton("跳转") { _, _ ->
                val n = edit.text.toString().trim().toIntOrNull()
                if (n != null) jumpTo(n) else toast("请输入有效页码")
            }
            .setNegativeButton("取消", null)
            .create()
        dialog = dlg
        edit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                val n = edit.text.toString().trim().toIntOrNull()
                if (n != null) jumpTo(n) else toast("请输入有效页码")
                true
            } else false
        }
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
        edit.requestFocus()
    }

    private fun updateZoomPill(ratio: Float) {
        val pct = (ratio * 100f).roundToInt()
        if (zoomPill.tag != pct) {
            zoomPill.tag = pct
            zoomPill.text = "$pct%"
        }
        zoomPill.visibility = if (abs(pct - 100) <= 2 && !canvas.isInfinite) View.GONE else View.VISIBLE
    }

    private fun updateTabVisibility() {
        val tabs = if (!fullscreen && openTabIds.size > 1) View.VISIBLE else View.GONE
        tabBarWrap.visibility = tabs
        tabDivider.visibility = tabs
    }

    private fun rebuildTabBar() {
        openTabIds.removeAll { Repo.getActive(it) == null }
        if (::leftPane.isInitialized && leftPane.id !in openTabIds) openTabIds.add(0, leftPane.id)
        updateTabVisibility()
        tabRow.removeAllViews()
        for (id in openTabIds) {
            val entry = Repo.getActive(id) ?: continue
            val isCurrent = ::leftPane.isInitialized && leftPane.id == id
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 4f), UiKit.dp(this@EditorActivity, 6f), UiKit.dp(this@EditorActivity, 4f))
                background = UiKit.rippleRound(this@EditorActivity, if (isCurrent) UiKit.color(this@EditorActivity, R.color.tool_sel) else Color.TRANSPARENT, 18f)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(this@EditorActivity, 4f) }
                setOnClickListener { switchTab(id) }
            }
            chip.addView(TextView(this).apply {
                text = entry.name; maxWidth = UiKit.dp(this@EditorActivity, 160f); isSingleLine = true; ellipsize = TextUtils.TruncateAt.END
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(if (isCurrent) UiKit.color(this@EditorActivity, R.color.brand) else UiKit.color(this@EditorActivity, R.color.icon_dim))
                paint.isFakeBoldText = isCurrent
            })
            if (openTabIds.size > 1) {
                chip.addView(TextView(this).apply {
                    text = "×"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon_dim))
                    setPadding(UiKit.dp(this@EditorActivity, 6f), 0, UiKit.dp(this@EditorActivity, 2f), 0)
                    setOnClickListener { closeTab(id) }
                })
            }
            tabRow.addView(chip)
            if (isCurrent) chip.post {
                if (chip.isAttachedToWindow) chip.requestRectangleOnScreen(android.graphics.Rect(0, 0, chip.width, chip.height), true)
            }
        }
    }

    private fun closeTab(id: String) {
        val idx = openTabIds.indexOf(id)
        if (idx < 0 || openTabIds.size <= 1) return
        if (leftPane.id == id) {
            persistCurrentSplitMemory()
            val candidateIds = openTabIds.filter { it != id }
            val startAt = idx.coerceAtMost(candidateIds.lastIndex)
            val ordered = candidateIds.drop(startAt) + candidateIds.take(startAt)
            var switchedId: String? = null
            for (cand in ordered) {
                if (loadLeftNotebook(cand)) {
                    switchedId = cand
                    break
                }
            }
            if (switchedId == null) {
                toast("其他标签页无法打开")
                rebuildTabBar()
                return
            }
            openTabIds.remove(id)
            if (rightPane?.id == switchedId || splitKind == SplitKind.SAME_DOC_REF) {
                closeSplitPane(clearMemory = false)
            }
            if (splitKind == SplitKind.NONE) tryRestoreSplitMemory(switchedId)
        } else {
            openTabIds.removeAt(idx)
        }
        rebuildTabBar()
    }

    private fun showOpenTabPicker() {
        val books = Repo.all().filter { it.type == EntryType.NOTEBOOK }.sortedByDescending { it.modified }
        val picker = DocumentPicker(this)
        picker.action("新建空白笔记本", R.drawable.ic_book) {
            showQuickCreateNotebookDialog("新笔记", false, null) { switchTab(it.id) }
        }
        picker.action("新建无限画布", R.drawable.ic_focus) {
            showQuickCreateNotebookDialog("无限画布", true, null) { switchTab(it.id) }
        }
        picker.show("打开或新建标签页", books, openTabIds) { switchTab(it.id) }
    }

    private fun switchTab(id: String) {
        if (id == leftPane.id) {
            setActivePane(leftPane)
            return
        }
        persistCurrentSplitMemory()
        if (!loadLeftNotebook(id)) {
            toast("无法打开该笔记本")
            return
        }
        if (id !in openTabIds) openTabIds.add(id)
        if (rightPane?.id == id || splitKind == SplitKind.SAME_DOC_REF) closeSplitPane(clearMemory = false)
        if (splitKind == SplitKind.NONE) tryRestoreSplitMemory(id) else persistCurrentSplitMemory()
        rebuildTabBar()
    }

    private fun showQuickCreateNotebookDialog(
        defaultTitle: String,
        isInfinite: Boolean,
        parentId: String?,
        onCreated: (LibEntry) -> Unit,
    ) {
        val tpls = if (isInfinite) listOf(Template.BLANK, Template.LINED, Template.GRID, Template.DOTTED) else Template.entries
        val savedOrd = if (isInfinite) Prefs.getInt("defaultInfTemplate", Template.DOTTED.ordinal) else Prefs.defaultTemplate
        var chosenTpl = tpls.firstOrNull { it.ordinal == savedOrd } ?: if (isInfinite) Template.DOTTED else Template.LINED
        var chosenBg = Prefs.getInt("defaultPaperBg", Page.PAPER_WHITE)
        if (UiKit.PAPER_COLORS.none { it.first == chosenBg }) chosenBg = Page.PAPER_WHITE
        var sizeIdx = 0

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@EditorActivity, 20f), UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 20f), UiKit.dp(this@EditorActivity, 6f))
        }
        val nameEt = EditText(this).apply {
            hint = if (isInfinite) "无限画布名称" else "笔记本名称"
            setText(defaultTitle)
            selectAll()
            isSingleLine = true
        }
        box.addView(nameEt)

        fun section(t: String) = TextView(this).apply {
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(UiKit.color(this@EditorActivity, R.color.icon))
            paint.isFakeBoldText = true
            setPadding(0, UiKit.dp(this@EditorActivity, 12f), 0, UiKit.dp(this@EditorActivity, 6f))
        }

        box.addView(section(if (isInfinite) "画布底纹" else "纸张模板"))
        val tplBtns = ArrayList<TextView>()
        fun styleTpls() {
            tpls.forEachIndexed { i, t ->
                val sel = t == chosenTpl
                tplBtns[i].background = UiKit.rippleRound(this, if (sel) UiKit.color(this, R.color.tool_sel) else Color.TRANSPARENT, 8f, if (sel) UiKit.color(this, R.color.brand) else UiKit.color(this, R.color.bar_line), if (sel) 1.5f else 1f)
                tplBtns[i].setTextColor(if (sel) UiKit.color(this, R.color.brand) else UiKit.color(this, R.color.icon))
            }
        }
        val cols = if (tpls.size == 4) 2 else 3
        var row: LinearLayout? = null
        tpls.forEachIndexed { idx, t ->
            if (idx % cols == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, UiKit.dp(this@EditorActivity, 4f), 0, 0) }
                box.addView(row)
            }
            val b = TextView(this).apply {
                text = t.label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 9f), UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 9f))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = if (idx % cols < cols - 1) UiKit.dp(this@EditorActivity, 6f) else 0
                }
                setOnClickListener { chosenTpl = t; styleTpls() }
            }
            tplBtns.add(b)
            row!!.addView(b)
        }
        styleTpls()

        box.addView(section("纸张底色"))
        val bgRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val bgDots = ArrayList<ColorDotView>()
        UiKit.PAPER_COLORS.forEach { (col, lbl) ->
            val wrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val d = ColorDotView(this, 34f).apply {
                dotColor = col
                isPicked = col == chosenBg
                setOnClickListener {
                    chosenBg = col
                    bgDots.forEach { bd -> bd.isPicked = bd.dotColor == chosenBg }
                }
            }
            bgDots.add(d); wrap.addView(d)
            wrap.addView(TextView(this).apply { text = lbl; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon_dim)) })
            bgRow.addView(wrap)
        }
        box.addView(bgRow)

        val sizes = listOf(
            "A4 竖版" to (Page.A4_W to Page.A4_H),
            "A4 横版" to (Page.A4_H to Page.A4_W),
            "16:9 宽屏" to (842f to 474f),
        )
        if (!isInfinite) {
            box.addView(section("页面比例"))
            val sizeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val sizeBtns = ArrayList<TextView>()
            fun styleSizes() {
                sizeBtns.forEachIndexed { i, b ->
                    val sel = i == sizeIdx
                    b.background = UiKit.rippleRound(this, if (sel) UiKit.color(this, R.color.tool_sel) else Color.TRANSPARENT, 8f, if (sel) UiKit.color(this, R.color.brand) else UiKit.color(this, R.color.bar_line), if (sel) 1.5f else 1f)
                    b.setTextColor(if (sel) UiKit.color(this, R.color.brand) else UiKit.color(this, R.color.icon))
                }
            }
            sizes.forEachIndexed { idx, (lbl, _) ->
                val b = TextView(this).apply {
                    text = lbl; gravity = Gravity.CENTER; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setPadding(UiKit.dp(this@EditorActivity, 6f), UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 6f), UiKit.dp(this@EditorActivity, 8f))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = if (idx < sizes.lastIndex) UiKit.dp(this@EditorActivity, 6f) else 0
                    }
                    setOnClickListener { sizeIdx = idx; styleSizes() }
                }
                sizeBtns.add(b); sizeRow.addView(b)
            }
            styleSizes(); box.addView(sizeRow)
        }

        val scroll = ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this)
            .setTitle(if (isInfinite) "新建无限画布" else "新建对照笔记")
            .setView(scroll)
            .setPositiveButton("创建并打开") { _, _ ->
                val title = nameEt.text.toString().trim().ifEmpty { defaultTitle }
                if (isInfinite) Prefs.putInt("defaultInfTemplate", chosenTpl.ordinal) else Prefs.defaultTemplate = chosenTpl.ordinal
                Prefs.putInt("defaultPaperBg", chosenBg)
                val (w, h) = if (isInfinite) (800f to 600f) else sizes[sizeIdx].second
                val cover = if (isInfinite) Repo.COVER_COLORS[4] else Repo.COVER_COLORS[1]
                val entry = Repo.createNotebook(title, parentId, cover, chosenTpl, chosenBg, w, h, isInfinite = isInfinite)
                onCreated(entry)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ========================================================================= Upgraded Split-Screen Dual Pane

    private fun showSplitPicker() {
        val docs = Repo.all().filter { it.type != EntryType.FOLDER && it.id != leftPane.id }
            .sortedByDescending { it.modified }
        fun draft(name: String, infinite: Boolean) {
            showQuickCreateNotebookDialog("${leftPane.notebook.title}-$name", infinite, Repo.get(leftPane.id)?.parentId) {
                sessionSplitDraftIds.add(it.id)
                openRightNotebook(it.id)
            }
        }
        val picker = DocumentPicker(this)
        picker.action("同文档对照阅读", R.drawable.ic_split) { openRightSameDocReference() }
        picker.action("新建空白对照笔记", R.drawable.ic_book) { draft("笔记", false) }
        picker.action("新建无限画布草稿", R.drawable.ic_focus) { draft("草稿", true) }
        picker.show("选择分屏文档", docs, listOf(rightDocId)) { picked ->
            when (picked.type) {
                EntryType.MARKDOWN -> openRightMarkdown(picked.id)
                EntryType.XMIND -> openRightXMind(picked.id)
                EntryType.NOTEBOOK -> openRightNotebook(picked.id)
                EntryType.FOLDER -> Unit
            }
        }
    }

    private fun toggleScratch() {
        if (scratchPad?.visibility == View.VISIBLE) {
            scratchPad?.collapse()
            return
        }
        if (cropMode) setCropMode(false)
        activePane.canvas.clearSelection()
        val pad = scratchPad ?: try {
            ScratchPad(this, leftPane.id).also {
                scratchPad = it
                stageOverlayHost.addView(it)
            }
        } catch (_: Exception) {
            toast("无法打开本机草稿，原文件已保留")
            return
        }
        pad.visibility = View.VISIBLE
        pad.bringToFront()
        pad.fit(leftHost)
    }

    private fun showSplitActiveMenu(anchor: View, secondary: Boolean = false) {
        activePopup?.dismiss()
        activePopup = anchor.panel {
            item(if (scratchPad?.visibility == View.VISIBLE) "收起草稿纸" else "草稿纸", R.drawable.ic_pencil,
                "拖动标题移动，按主笔记保存在本机") { toggleScratch() }
            section("分屏布局")
            item("切换对屏文档", R.drawable.ic_book) { showSplitPicker() }
            item(if (splitVertical) "切换为左右分屏" else "切换为上下分屏", R.drawable.ic_split) {
                toggleSplitOrientation()
            }
            item("交换主、副屏位置", R.drawable.ic_sync) { swapSplitPanes() }
            item("恢复等分", R.drawable.ic_margin) {
                splitRatio = 0.5f
                applySplitLayout()
                persistCurrentSplitMemory()
            }
            val rp = rightPane
            if (secondary && splitKind == SplitKind.NOTEBOOK && rp != null) {
                section("副屏页面")
                item("纸张模板与颜色", R.drawable.ic_palette) { showPageStyleDialog(rp) }
                if (!rp.canvas.isInfinite) {
                    item("扩展页边留白", R.drawable.ic_margin) {
                        setActivePane(rp)
                        showMarginDialog(rp.canvas.currentPageIndex())
                    }
                    item("页面总览与书签", R.drawable.ic_tiles) { setActivePane(rp); openPageOverview() }
                }
            } else if (secondary && splitKind == SplitKind.XMIND && rightDocId.isNotEmpty()) {
                section("副屏导图")
                item("编辑此思维导图", R.drawable.ic_map) {
                    startActivity(Intent(this@EditorActivity, XMindActivity::class.java)
                        .putExtra(XMindActivity.EXTRA_ENTRY_ID, rightDocId))
                }
            }
            item("关闭分屏", R.drawable.ic_close) { closeSplitPane() }
        }
    }

    private fun toggleSplitOrientation() {
        splitVertical = !splitVertical
        applySplitLayout()
        persistCurrentSplitMemory()
        toast(if (splitVertical) "已切换为上下分屏（拖动分隔条可调比例，双击重置 1:1）" else "已切换为左右分屏（拖动分隔条可调比例，双击重置 1:1）")
    }

    private fun openRightNotebook(id: String, restoring: Boolean = false): Boolean {
        if (id == leftPane.id) return openRightSameDocReference(restoring)
        if (splitKind == SplitKind.NOTEBOOK && rightPane?.id == id) return true
        val nb = Repo.loadNotebook(id)
        if (nb == null) {
            if (!restoring) toast("无法打开该笔记本")
            return false
        }
        if (!restoring && splitKind == SplitKind.NONE) splitRatio = 0.5f
        if (!closeRightResourcesOnly()) return false
        val rightTools = leftPane.toolState.copy()
        val rightIsDoc = Repo.notebookOrigin(id).let { it == "PDF" || it == "DOCX" || it == "PPTX" }
        val leftIsDoc = leftPane.notebook.pdfFile != null
        // Smart default for independent dual-pane tools: PDF/PPT side gets Highlighter, Note side gets Pen!
        if (Prefs.splitIndependentTools && rightIsDoc != leftIsDoc) {
            if (rightIsDoc) {
                rightTools.tool = Tool.HIGHLIGHTER
            } else if (leftPane.toolState.tool == Tool.PEN) {
                leftPane.toolState.tool = Tool.HIGHLIGHTER
                applyToolStateToCanvas(leftPane.canvas, leftPane.toolState)
                rightTools.tool = Tool.PEN
            }
        }
        val pane = createDocPane(id, rightBody, readOnlyRef = false, initialTools = rightTools, preloadedNb = nb, progressOwner = leftPane.id)
            ?: run { closeSplitPane(clearMemory = false); return false }
        rightPane = pane
        rightDocId = id
        splitKind = SplitKind.NOTEBOOK
        rightHeaderTitle.text = pane.notebook.title
        val inf = pane.notebook.isInfiniteCanvas
        rightEditDivider.visibility = if (inf) View.GONE else View.VISIBLE
        rightEditBox.visibility = View.VISIBLE
        rightAddPageBtn.visibility = if (inf) View.GONE else View.VISIBLE
        updateRightUndoButtons(pane.canvas.undo.canUndo, pane.canvas.undo.canRedo)
        updateRightPagerUi(pane, pane.canvas.currentPageIndex(), pane.notebook.pages.size)
        showSplitUi()
        setActivePane(pane)
        if (!restoring) {
            persistCurrentSplitMemory()
            if (Prefs.splitIndependentTools && rightIsDoc != leftIsDoc) {
                toast("双屏独立笔具已就绪：文档侧荧光笔 · 笔记侧钢笔，各自独立记忆")
            }
        }
        return true
    }

    private fun openRightSameDocReference(restoring: Boolean = false): Boolean {
        // Save latest strokes from leftPane only when needed so reference pane sees up-to-date content
        if ((!restoring || leftPane.dirty || leftPane.pendingSaveSeq != null) && !savePaneSyncAndCover(leftPane)) return false
        val nb = Repo.loadNotebook(leftPane.id)
        if (nb == null) {
            if (!restoring) toast("无法打开同文档对照视图")
            return false
        }
        if (!restoring && splitKind == SplitKind.NONE) splitRatio = 0.5f
        if (!closeRightResourcesOnly()) return false
        val pane = createDocPane(leftPane.id, rightBody, readOnlyRef = true, preloadedNb = nb, progressOwner = leftPane.id)
            ?: run { closeSplitPane(clearMemory = false); return false }
        rightPane = pane
        rightDocId = ""
        splitKind = SplitKind.SAME_DOC_REF
        rightHeaderTitle.text = "${leftPane.notebook.title}（对照只读）"
        rightEditDivider.visibility = View.GONE
        rightEditBox.visibility = View.GONE
        updateRightPagerUi(pane, pane.canvas.currentPageIndex(), pane.notebook.pages.size)
        showSplitUi()
        setActivePane(leftPane)
        if (!restoring) {
            persistCurrentSplitMemory()
            toast("已打开同文档对照视图，可独立翻到答案/目录页参考")
        }
        return true
    }

    private fun openRightMarkdown(id: String, restoring: Boolean = false) {
        if (!restoring && splitKind == SplitKind.NONE) splitRatio = 0.5f
        setCropMode(false)
        if (!closeRightResourcesOnly()) return
        rightPane = null
        rightDocId = id
        splitKind = SplitKind.MARKDOWN
        val entry = Repo.get(id)
        rightHeaderTitle.text = "${entry?.name ?: "Markdown"}（阅读）"
        rightPagerBox.visibility = View.GONE
        rightEditDivider.visibility = View.GONE
        rightEditBox.visibility = View.GONE
        rightBody.removeAllViews()
        val loadGen = ++rightLoadGen
        val night = UiKit.isNightMode(this)
        val codeBg = if (night) 0xFF2A2D35.toInt() else 0xFFF1F5F9.toInt()
        val d = resources.displayMetrics.density
        val markwon = Markwon.builder(this)
            .usePlugin(TablePlugin.create(this))
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(TaskListPlugin.create(this))
            .usePlugin(LinkifyPlugin.create())
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(b: MarkwonTheme.Builder) {
                    b.linkColor(0xFF3B66F5.toInt()).codeBackgroundColor(codeBg)
                        .codeBlockBackgroundColor(codeBg).blockQuoteColor(0xFF3B66F5.toInt())
                        .blockQuoteWidth((3.5f * d).toInt())
                }
            }).build()

        val scroll = ScrollView(this).apply {
            setBackgroundColor(UiKit.color(this@EditorActivity, R.color.bar))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val tv = TextView(this).apply {
            setTextIsSelectable(true)
            setTextColor(UiKit.color(this@EditorActivity, R.color.icon))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * Prefs.mdFontScale.coerceIn(0.8f, 1.5f))
            setLineSpacing(0f, 1.42f)
            setPadding(UiKit.dp(this@EditorActivity, 20f), UiKit.dp(this@EditorActivity, 16f), UiKit.dp(this@EditorActivity, 20f), UiKit.dp(this@EditorActivity, 32f))
            movementMethod = UiKit.selectableLinkMovementMethod(this@EditorActivity)
            text = "正在加载…"
        }
        scroll.addView(tv)
        rightBody.addView(scroll)
        showSplitUi()
        setActivePane(leftPane)
        if (!restoring) persistCurrentSplitMemory()

        App.bg {
            val text = try { Repo.mdFile(id).takeIf { it.exists() }?.readText(Charsets.UTF_8) ?: "" } catch (_: Exception) { "" }
            val spanned = markwon.toMarkdown(text.ifBlank { "*（空白 Markdown 文档）*" })
            App.ui {
                if (isFinishing || isDestroyed || loadGen != rightLoadGen) return@ui
                markwon.setParsedMarkdown(tv, spanned)
            }
        }
    }

    private fun openRightXMind(id: String, restoring: Boolean = false) {
        if (!restoring && splitKind == SplitKind.NONE) splitRatio = 0.5f
        setCropMode(false)
        if (!closeRightResourcesOnly()) return
        val loadGen = ++rightLoadGen
        rightPane = null
        rightDocId = id
        splitKind = SplitKind.XMIND
        val entry = Repo.get(id)
        rightHeaderTitle.text = "${entry?.name ?: "思维导图"}（XMind）"
        rightPagerBox.visibility = View.GONE
        rightEditDivider.visibility = View.GONE
        rightEditBox.visibility = View.GONE
        rightBody.removeAllViews()

        val loadingTv = TextView(this).apply {
            text = "正在加载思维导图…"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(UiKit.color(this@EditorActivity, R.color.icon_dim))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        rightBody.addView(loadingTv)
        showSplitUi()
        setActivePane(leftPane)
        if (!restoring) persistCurrentSplitMemory()

        val xmindFile = Repo.xmindFile(id)
        rightXMindLoadedAt = xmindFile.lastModified()
        App.bg {
            val map = try { xmindFile.inputStream().use { XMindParser.readMap(it) } } catch (e: Exception) {
                App.ui {
                    if (isFinishing || isDestroyed || loadGen != rightLoadGen) return@ui
                    if (!restoring) toast("无法打开思维导图：${e.message}")
                    closeSplitPane(clearMemory = false)
                }
                return@bg
            }
            App.ui {
                if (isFinishing || isDestroyed || loadGen != rightLoadGen) return@ui
                rightBody.removeAllViews()
                val wrap = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                }
                val xv = XMindView(this).apply {
                    balancedLayout = false // Logic tree reads super cleanly in split pane!
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                    onNodeNoteTap = { node ->
                        AlertDialog.Builder(this@EditorActivity).setTitle(node.title).setMessage(node.note).setPositiveButton("关闭", null).show()
                    }
                }
                val sheets = map.sheets
                if (sheets.size > 1) {
                    val sBar = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; setBackgroundColor(UiKit.color(this@EditorActivity, R.color.bar)) }
                    val sRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 4f), UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 4f)) }
                    sheets.forEachIndexed { idx, sh ->
                        sRow.addView(UiKit.pillText(this, sh.title) { xv.setSheet(sheets[idx]) }.apply {
                            elevation = 0f; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(this@EditorActivity, 6f) }
                        })
                    }
                    sBar.addView(sRow); wrap.addView(sBar)
                }
                wrap.addView(xv)
                xv.setSheet(sheets[map.activeIndex])
                rightBody.addView(wrap)
            }
        }
    }

    private fun persistCurrentSplitMemory() {
        if (!Prefs.rememberSplitState || !::leftPane.isInitialized) return
        if (splitKind == SplitKind.NONE) return
        if (leftPane.id in deletedDraftIds || rightDocId in deletedDraftIds) return
        Prefs.saveSplitMemory(
            leftPane.id,
            SplitMemory(splitKind.name, rightDocId, splitVertical, splitRatio, splitPositionsReversed),
        )
    }

    private fun describeDraft(id: String): Pair<String, String> {
        val nb = when {
            rightPane?.id == id -> rightPane?.notebook
            ::leftPane.isInitialized && leftPane.id == id -> leftPane.notebook
            else -> Repo.loadNotebook(id)
        }
        val kind = if (nb?.isInfiniteCanvas == true) "无限画布" else "对照笔记"
        val status = if (nb?.pages?.any { it.items.isNotEmpty() } == true) "含笔记内容" else "空白"
        return kind to status
    }

    private fun requestExitEditor(discardPending: Boolean = false) {
        if (!discardPending && pendingExcerpts.isNotEmpty()) {
            AlertDialog.Builder(this).setTitle("摘录正在生成")
                .setMessage("现在退出会丢失尚未插入的摘录。")
                .setNegativeButton("留在笔记", null)
                .setPositiveButton("仍然退出") { _, _ -> requestExitEditor(true) }.show()
            return
        }
        val pending = sessionSplitDraftIds.filter { Repo.get(it) != null }
        if (pending.isEmpty()) {
            deleteDraftsAndExit(emptyList(), keptCount = 0)
            return
        }
        if (pending.size == 1) {
            val id = pending[0]
            val name = Repo.get(id)?.name ?: "分屏草稿"
            val (kind, status) = describeDraft(id)
            AlertDialog.Builder(this)
                .setTitle("是否保留分屏创建的草稿？")
                .setMessage("本次分屏期间新建了「$name」（$kind · $status）。\n退出后是否保留到书架？")
                .setPositiveButton("保留并退出") { _, _ ->
                    deleteDraftsAndExit(emptyList(), keptCount = 1)
                }
                .setNegativeButton("删除草稿并退出") { _, _ ->
                    deleteDraftsAndExit(listOf(id), keptCount = 0)
                }
                .setNeutralButton("取消", null)
                .show()
            return
        }

        val labels = pending.map { id ->
            val name = Repo.get(id)?.name ?: "分屏草稿"
            val (kind, status) = describeDraft(id)
            "[$kind] $name（$status）"
        }.toTypedArray()
        val keepFlags = BooleanArray(pending.size) { true }
        AlertDialog.Builder(this)
            .setTitle("是否保留分屏创建的 ${pending.size} 份草稿？（勾选为保留）")
            .setMultiChoiceItems(labels, keepFlags) { _, which, isChecked -> keepFlags[which] = isChecked }
            .setPositiveButton("按勾选退出") { _, _ ->
                val toDelete = ArrayList<String>()
                var kept = 0
                pending.forEachIndexed { i, id ->
                    if (keepFlags[i]) kept++ else toDelete.add(id)
                }
                deleteDraftsAndExit(toDelete, keptCount = kept)
            }
            .setNegativeButton("全部删除并退出") { _, _ ->
                deleteDraftsAndExit(pending, keptCount = 0)
            }
            .setNeutralButton("取消", null)
            .show()
    }

    private fun deleteDraftsAndExit(toDelete: Collection<String>, keptCount: Int) {
        App.main.removeCallbacks(autoSaveRunnable)
        val delSet = toDelete.toSet()
        if (::leftPane.isInitialized && leftPane.id !in delSet && !savePaneSyncAndCover(leftPane)) return
        rightPane?.takeIf { it.id !in delSet }?.let { if (!savePaneSyncAndCover(it)) return }
        savedForExit = true
        deletedDraftIds.addAll(delSet)
        sessionSplitDraftIds.clear()

        if (rightPane?.id in delSet || rightDocId in delSet) {
            rightPane?.dispose()
            rightPane = null
            rightDocId = ""
            splitKind = SplitKind.NONE
        }
        if (::leftPane.isInitialized && leftPane.id in delSet) {
            leftPane.dispose()
        }

        for (id in delSet) {
            openTabIds.remove(id)
            Prefs.clearSplitMemory(id)
            Prefs.clearSplitMemoryByRightId(id)
            Repo.delete(id)
        }

        if (delSet.isNotEmpty()) {
            val msg = when {
                keptCount > 0 -> "已保留 $keptCount 份，删除 ${delSet.size} 份临时草稿"
                delSet.size == 1 -> "已删除分屏临时草稿"
                else -> "已删除 ${delSet.size} 份分屏临时草稿"
            }
            toast(msg)
        }
        finish()
    }

    private fun tryRestoreSplitMemory(leftId: String) {
        if (!Prefs.rememberSplitState) return
        val mem = Prefs.getSplitMemory(leftId) ?: return
        val kind = try { SplitKind.valueOf(mem.kind) } catch (_: Exception) { Prefs.clearSplitMemory(leftId); return }
        if (kind == SplitKind.NONE) return
        val valid = when (kind) {
            SplitKind.SAME_DOC_REF -> true
            SplitKind.NOTEBOOK -> mem.rightId.isNotEmpty() && mem.rightId != leftId && Repo.getActive(mem.rightId)?.type == EntryType.NOTEBOOK
            SplitKind.MARKDOWN -> mem.rightId.isNotEmpty() && Repo.getActive(mem.rightId)?.type == EntryType.MARKDOWN
            SplitKind.XMIND -> mem.rightId.isNotEmpty() && Repo.getActive(mem.rightId)?.type == EntryType.XMIND
            SplitKind.NONE -> false
        }
        if (!valid) { Prefs.clearSplitMemory(leftId); return }
        val reference = if (kind == SplitKind.SAME_DOC_REF) "同一文件的对照页" else "「${Repo.getActive(mem.rightId)?.name ?: "副屏文件"}」"
        AlertDialog.Builder(this)
            .setTitle("恢复上次分屏？")
            .setMessage("上次的副屏是$reference。是否继续分屏阅读？")
            .setPositiveButton("恢复分屏") { _, _ ->
                if (leftPane.id == leftId && splitKind == SplitKind.NONE) restoreSplit(leftId, mem, kind)
            }
            .setNegativeButton("只打开主文件") { _, _ -> Prefs.clearSplitMemory(leftId) }
            .show()
    }

    private fun restoreSplit(leftId: String, mem: SplitMemory, kind: SplitKind) {
        splitVertical = mem.vertical
        splitRatio = mem.ratio.validSplitRatio()
        splitPositionsReversed = mem.reversed
        when (kind) {
            SplitKind.NOTEBOOK -> {
                if (openRightNotebook(mem.rightId, restoring = true)) {
                    toast("已恢复上次分屏：${Repo.get(mem.rightId)?.name ?: "笔记"}")
                } else {
                    Prefs.clearSplitMemory(leftId)
                }
            }
            SplitKind.SAME_DOC_REF -> {
                if (openRightSameDocReference(restoring = true)) {
                    toast("已恢复上次同文档对照分屏")
                } else {
                    Prefs.clearSplitMemory(leftId)
                }
            }
            SplitKind.MARKDOWN -> {
                openRightMarkdown(mem.rightId, restoring = true)
                toast("已恢复上次分屏：${Repo.get(mem.rightId)?.name ?: "Markdown"}")
            }
            SplitKind.XMIND -> {
                openRightXMind(mem.rightId, restoring = true)
                toast("已恢复上次分屏：${Repo.get(mem.rightId)?.name ?: "思维导图"}")
            }
            SplitKind.NONE -> {}
        }
    }

    private fun showSplitUi() {
        rightHeaderTitle.setOnClickListener(if (splitKind == SplitKind.NOTEBOOK)
            View.OnClickListener { rightPane?.let { promptRename(it) } } else null)
        rightHeaderTitle.isClickable = splitKind == SplitKind.NOTEBOOK
        splitHandle.visibility = View.VISIBLE
        rightHost.visibility = View.VISIBLE
        applySplitLayout()
        updateSplitPillStyle()
    }

    private fun swapSplitPanes() {
        if (splitKind == SplitKind.NONE) return
        splitPositionsReversed = !splitPositionsReversed
        applySplitLayout()
        persistCurrentSplitMemory()
        toast("主、副屏位置已交换")
    }

    private fun opposite(pane: DocPane) = if (pane === leftPane) rightPane else leftPane

    private fun dragBetweenPanes(source: DocPane, s: InkCanvasView.Selection, x: Float, y: Float, grip: PointF, drop: Boolean): Boolean {
        if (splitKind == SplitKind.NONE) return false
        val cv = source.canvas
        val towardStart = (source === leftPane) == splitPositionsReversed
        val target = opposite(source)?.takeUnless { it.isReadOnlyRef }
        return dropPreview.track(cv, target?.canvas, s, x, y, grip, splitVertical, towardStart, drop) { at ->
            if (target == null || at == null) {
                toast("请拖到对屏可编辑的纸面")
                false
            } else {
                val moved = cv.moveSelectionTo(target.canvas, s, at, grip) { setActivePane(target) }
                if (!moved) toast("未能移动，原内容已保留")
                moved
            }
        }
    }

    private fun closeRightResourcesOnly(): Boolean {
        dropPreview.clear()
        rightPane?.let {
            it.saveSplitPage()
            // Closing a pane ends shared history. Persist both sides first.
            if (it.canvas.undo.hasSharedMoves && !savePaneSyncAndCover(leftPane)) return false
            if (!savePaneSyncAndCover(it)) return false
            it.dispose()
        }
        if (cropMode) setCropMode(false)
        rightLoadGen++
        rightBody.removeAllViews()
        return true
    }

    // ========================================================================= Flexcil-style Crop Capture

    private fun positionCropActions(bottom:Boolean) {
        val params=cropBanner.layoutParams as FrameLayout.LayoutParams
        val gravity=Gravity.CENTER_HORIZONTAL or (if (bottom) Gravity.BOTTOM else Gravity.TOP)
        if (params.gravity!=gravity) {
            params.gravity=gravity
            cropBanner.layoutParams=params
        }
    }

    private fun setCropMode(enable: Boolean) {
        if (enable) {
            positionCropActions(toolBarWrap.parent === stageOverlayHost && toolBarWrap.isShown && toolBarWrap.y < toolBarWrap.height*2)
            scratchPad?.collapse()
            activePane.canvas.clearSelection()
        }
        cropSource = null
        cropMode = enable
        if (::leftPane.isInitialized) leftPane.canvas.cropCaptureMode = enable
        rightPane?.canvas?.cropCaptureMode = enable
        cropBanner.visibility = if (enable) View.VISIBLE else View.GONE
        updateCropPillStyle()
    }

    private fun updateCropPillStyle() {
        topBar.updateCrop(cropMode)
        updateToolUi()
    }

    private fun handleCropCaptured(sourcePane: DocPane, pageIndex: Int, pageRect: RectF) {
        setCropMode(false)
        val snapPage = sourcePane.canvas.snapshotPage(pageIndex, pageRect)
            ?: return toast("原页面已变更，请重新框选")
        val receiver = if (sourcePane.isReadOnlyRef) opposite(sourcePane) ?: return toast("请先打开可编辑的笔记") else sourcePane
        val index = if (receiver === sourcePane) pageIndex else receiver.canvas.currentPageIndex()
        val destination = ImageDestination(receiver, index)
        pendingExcerpts.add(destination)
        val outFile = File(receiver.dir, "crop_${newId()}.png")
        val srcDir = sourcePane.dir
        val srcPdfFile = sourcePane.notebook.pdfFile?.takeIf { snapPage.pdfIndex >= 0 }?.let { File(srcDir, it) }
        toast("正在高清裁剪摘录…")
        App.excerpts.execute {
            val result = runCatching {
                val pdf = srcPdfFile?.let { PdfPages(it) }
                try {
                    checkNotNull(Exporter.renderCroppedRegionToFile(snapPage, pageRect, srcDir, pdf, outFile)) {
                        "请扩大选框后重试"
                    }
                } finally { pdf?.close() }
            }
            App.ui {
                val dim = result.getOrNull()
                if (isFinishing || isDestroyed || dim == null || sourcePane !in currentPanes() ||
                    sourcePane.notebook.pages.none { it.id == snapPage.id }) {
                    pendingExcerpts.remove(destination)
                    outFile.delete()
                    if (!isFinishing && !isDestroyed) toast(when (val error = result.exceptionOrNull()) {
                        null -> "原页面已关闭或移除，摘录未插入"
                        is OutOfMemoryError -> "内存不足，请缩小摘录范围后重试"
                        else -> "摘录失败：${error.message ?: "请重新框选"}"
                    })
                    return@ui
                }
                val origin = Knowledge.ref(sourcePane.id, snapPage.id, pageRect)
                val meta = org.json.JSONObject().put("source", origin).toString()
                destination.place(outFile, dim.first, dim.second, meta)
            }
        }
    }

    private fun closeSplitPane(clearMemory: Boolean = true) {
        if (!closeRightResourcesOnly()) return
        scratchPad?.collapse()
        if (clearMemory && ::leftPane.isInitialized) Prefs.clearSplitMemory(leftPane.id)
        setCropMode(false)
        rightPane = null
        rightDocId = ""
        splitKind = SplitKind.NONE
        splitPositionsReversed = false
        splitRatio = 0.5f
        splitHandle.visibility = View.GONE
        rightHost.visibility = View.GONE
        applySplitLayout()
        setActivePane(leftPane)
        updateSplitPillStyle()
    }

    private fun splitSpace(): Float {
        val extent = if (splitVertical) splitContainer.height else splitContainer.width
        return (extent - UiKit.dp(this, 14f)).coerceAtLeast(1).toFloat()
    }

    private fun limitedRatio(ratio: Float): Float {
        val total = splitSpace()
        if (total <= 1f) return ratio.validSplitRatio()
        val min = (UiKit.dpF(this, if (splitVertical) 112f else 96f) / total).coerceAtMost(.5f)
        return ratio.validSplitRatio().coerceIn(min,1f-min)
    }

    // Reparenting the handle during ACTION_MOVE causes Android to cancel the ongoing gesture.
    private fun resizePanes() {
        (leftHost.layoutParams as LinearLayout.LayoutParams).weight = splitRatio
        (rightHost.layoutParams as LinearLayout.LayoutParams).weight = 1f - splitRatio
        splitContainer.requestLayout()
    }

    private fun applySplitLayout() {
        if (dropPreview.visibility == View.VISIBLE) dropPreview.clear()
        val isSplit = splitKind != SplitKind.NONE
        splitContainer.orientation = if (splitVertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        val order = when {
            !isSplit -> listOf(leftHost,splitHandle)
            splitPositionsReversed -> listOf(rightHost,splitHandle,leftHost)
            else -> listOf(leftHost,splitHandle,rightHost)
        }
        if (splitContainer.childCount != order.size || order.indices.any { splitContainer.getChildAt(it) !== order[it] }) {
            splitContainer.removeAllViews()
            order.forEach { splitContainer.addView(it) }
        }
        if (isSplit) {
            splitRatio = limitedRatio(splitRatio)
        }
        if (!isSplit) {
            leftHost.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            splitContainer.requestLayout()
            return
        }

        if (splitVertical) {
            leftHost.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, splitRatio)
            splitHandle.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 14f))
            splitGrip.layoutParams = FrameLayout.LayoutParams(UiKit.dp(this, 48f), UiKit.dp(this, 4f), Gravity.CENTER)
            rightHost.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f - splitRatio)
        } else {
            leftHost.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, splitRatio)
            splitHandle.layoutParams = LinearLayout.LayoutParams(UiKit.dp(this, 14f), ViewGroup.LayoutParams.MATCH_PARENT)
            splitGrip.layoutParams = FrameLayout.LayoutParams(UiKit.dp(this, 4f), UiKit.dp(this, 48f), Gravity.CENTER)
            rightHost.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - splitRatio)
        }
        splitContainer.requestLayout()
    }

    private fun updateSplitPillStyle() = topBar.updateSplit(splitKind != SplitKind.NONE)

    // ========================================================================= Tool State & Popovers

    private fun updateBookmarkIcon() {
        val p = notebook.pages.getOrNull(canvas.currentPageIndex())
        val bm = p?.bookmarked == true
        bookmarkBtn.setImageResource(if (bm) R.drawable.ic_bookmark_filled else R.drawable.ic_mark)
        bookmarkBtn.imageTintList = ColorStateList.valueOf(if (bm) 0xFFEF4444.toInt() else UiKit.color(this, R.color.icon))
    }

    private fun measureSelectionBar(items: List<PageItem>) {
        val one = items.singleOrNull()
        selEditBtn.text = if (one is ImageItem) "裁剪与旋转" else "编辑"
        selEditBtn.visibility = if (one is TextItem || one is ImageItem) View.VISIBLE else View.GONE
        selColorBtn.visibility = if (items.any { it is Stroke || it is TextItem || it is TapeItem }) View.VISIBLE else View.GONE
        selWrongBtn.visibility = View.VISIBLE
        selWrongBtn.text = wrongLabel(items)
        selCardBtn.text = cardLabel(items)
        selCardBtn.visibility = View.VISIBLE
        selCutBtn.visibility = View.VISIBLE
        selDuplicateBtn.visibility = View.VISIBLE
        selBar.visibility = View.VISIBLE
        selBar.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val limit = stageOverlayHost.width - UiKit.dp(this, 20f)
        for (v in listOf(selDuplicateBtn, selCutBtn, selColorBtn, selCardBtn, selWrongBtn)) {
            if (selBar.measuredWidth <= limit) break
            v.visibility = View.GONE
            selBar.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        }
    }

    private fun positionSelectionBar(r: RectF) {
        val selected = canvas.selection ?: return
        // Panning moves the same selection. Keep its labels and button layout.
        if (barSelection !== selected || barHostWidth != stageOverlayHost.width || selBar.visibility != View.VISIBLE) {
            measureSelectionBar(selected.items)
            barSelection = selected
            barHostWidth = stageOverlayHost.width
        }
        val bw = selBar.measuredWidth.toFloat()
        val bh = selBar.measuredHeight.toFloat()
        val pad = UiKit.dpF(this, 10f)
        val x = (r.centerX() - bw / 2f).coerceIn(pad, (stageOverlayHost.width - bw - pad).coerceAtLeast(pad))
        val below = r.bottom + UiKit.dpF(this, 25f)
        val above = r.top - bh - UiKit.dpF(this, 58f)
        val y = when {
            below + bh <= stageOverlayHost.height - pad -> below
            above >= pad -> above
            else -> pad
        }
        selBar.x = x; selBar.y = y
    }

    private fun activeStrokeKindIndex(tool: Tool = curTools.tool): Int = when (tool) {
        Tool.PEN -> 0; Tool.PENCIL -> 1; Tool.BALLPOINT -> 3; Tool.HIGHLIGHTER -> 2; else -> -1
    }

    private fun onToolClicked(t: Tool, anchor: View) {
        pastePill.visibility = View.GONE
        if (cropMode) setCropMode(false)
        if (curTools.tool == t) {
            when (t) {
                Tool.PEN, Tool.PENCIL, Tool.BALLPOINT, Tool.HIGHLIGHTER -> showStrokeSettingsPopup(t, anchor)
                Tool.TAPE -> showTapePopup(anchor)
                Tool.LASER -> showLaserPopup(anchor)
                Tool.ERASER -> showEraserPopup(anchor)
                else -> {}
            }
            return
        }
        if (t == Tool.ERASER) curTools.beforeEraser = curTools.tool
        curTools.tool = t
        if (activeStrokeKindIndex(t) >= 0) curTools.lastInk = t
        applyActiveToolChange()
        updateToolUi()
        if (t == Tool.TAPE) toast("记忆胶带：拖拽覆盖重点，单指轻点即可展开/遮挡")
    }

    private fun inkIndex() = activeStrokeKindIndex(curTools.lastInk).coerceAtLeast(0)
    private fun hasOwnPalette() = curTools.tool in listOf(Tool.TAPE, Tool.TEXT, Tool.LASER)
    private fun resumeInk(): Boolean {
        val changed = cropMode || activeStrokeKindIndex() < 0
        if (cropMode) setCropMode(false)
        if (changed) {
            curTools.tool = curTools.lastInk
            applyActiveToolChange()
            updateToolUi()
        }
        return changed
    }

    private fun onColorSlotClicked(slot: Int) {
        val resumed = (cropMode || !hasOwnPalette()) && resumeInk()
        val ts = curTools
        when (ts.tool) {
            Tool.PEN, Tool.PENCIL, Tool.BALLPOINT, Tool.HIGHLIGHTER -> {
                val k = activeStrokeKindIndex()
                if (!resumed && ts.activeColorSlot[k] == slot) showColorPalettePopup(k, slot)
                else { ts.activeColorSlot[k] = slot; applyActiveToolChange(); saveToolPrefs(); updateToolUi() }
            }
            Tool.TAPE -> { ts.tapeColor = UiKit.TAPE_COLORS[slot % UiKit.TAPE_COLORS.size]; applyActiveToolChange(); saveToolPrefs(); updateToolUi() }
            Tool.LASER -> { ts.laserColor = laserPalette[slot % laserPalette.size]; applyActiveToolChange(); saveToolPrefs(); updateToolUi() }
            Tool.TEXT -> { ts.textColor = UiKit.INK_COLORS[slot % UiKit.INK_COLORS.size]; applyActiveToolChange(); saveToolPrefs(); updateToolUi() }
            else -> {}
        }
    }

    private fun onWidthSlotClicked(slot: Int, anchor: View) {
        val resumed = resumeInk()
        val k = inkIndex()
        val ts = curTools
        if (!resumed && ts.activeWidthSlot[k] == slot) showWidthSliderPopup(k, slot, anchor)
        else { ts.activeWidthSlot[k] = slot; applyActiveToolChange(); saveToolPrefs(); updateToolUi() }
    }

    private fun updateInputMode() {
        val only = Prefs.stylusOnly
        inputMode.apply {
            setImageResource(if (only) R.drawable.ic_note_stylus else R.drawable.ic_note_touch)
            imageTintList = ColorStateList.valueOf(UiKit.color(context, if (only) R.color.brand else R.color.icon))
            background = UiKit.rippleRound(context, if (only) UiKit.color(context, R.color.tool_sel) else Color.TRANSPARENT, 20f)
            contentDescription = if (only) "仅手写笔书写，点按允许手指书写" else "手指和手写笔书写，点按切换为仅手写笔"
            tooltipText = contentDescription
        }
    }

    override fun refreshColors() {
        updateInputMode()
        toolBarWrap.refreshStyle()
        topBar.syncState = topBar.syncState
        rebuildTabBar()
        refreshTopBarForActivePane()
        updateToolUi()
    }

    private fun updateToolUi() {
        val ts = curTools
        if (activeStrokeKindIndex() >= 0) ts.lastInk = ts.tool
        topBar.editingText(ts.tool == Tool.TEXT && !cropMode)
        for ((t, b) in toolBtns) b.isPicked = (ts.tool == t && !cropMode)
        toolBtns[Tool.BALLPOINT]?.accentColor = ts.colorSlots[3][ts.activeColorSlot[3]]
        toolBtns[Tool.PEN]?.accentColor = ts.colorSlots[0][ts.activeColorSlot[0]]
        toolBtns[Tool.PENCIL]?.accentColor = ts.colorSlots[1][ts.activeColorSlot[1]]
        toolBtns[Tool.HIGHLIGHTER]?.accentColor = ts.colorSlots[2][ts.activeColorSlot[2]]
        toolBtns[Tool.TAPE]?.accentColor = ts.tapeColor
        toolBtns[Tool.LASER]?.accentColor = ts.laserColor

        val k = inkIndex()
        val ownPalette = !cropMode && hasOwnPalette()
        toolBarWrap.inkOptions(if (cropMode) null else toolBtns[ts.tool]?.glyph,
            if (ownPalette) -1 else ts.activeColorSlot[k], ts.activeWidthSlot[k])
        if (!ownPalette) {
            for (i in 0 until 8) { colorDots[i].dotColor = ts.colorSlots[k][i]; colorDots[i].isPicked = ts.activeColorSlot[k] == i }
        } else {
            val (palette, color) = when (ts.tool) {
                Tool.TAPE -> UiKit.TAPE_COLORS to ts.tapeColor
                Tool.LASER -> laserPalette to ts.laserColor
                else -> UiKit.INK_COLORS to ts.textColor
            }
            for ((i, dot) in colorDots.withIndex()) {
                dot.dotColor = palette[i % palette.size]
                dot.isPicked = color == dot.dotColor
            }
        }
        val minW = if (k == 2) 6f else 0.5f; val maxW = if (k == 2) 38f else 10f
        for (i in 0 until WIDTH_SLOT_COUNT) {
            val norm = ((ts.widthSlots[k][i] - minW) / (maxW - minW)).coerceIn(0f, 1f)
            widthDots[i].radiusFraction = 0.16f + norm.toDouble().pow(0.55).toFloat() * 0.56f
            widthDots[i].dotColor = ts.colorSlots[k][ts.activeColorSlot[k]].let { if (k == 2) (it or 0xFF000000.toInt()) else it }
            widthDots[i].isPicked = ts.activeWidthSlot[k] == i
            val value = ts.widthSlots[k][i]
            if (widthDots[i].tag != value) {
                widthDots[i].tag = value
                widthDots[i].tooltipText = "笔画粗细 " + String.format(java.util.Locale.getDefault(), "%.2f pt", value)
            }
        }
    }

    private fun showPopupCard(anchor: View, content: View) {
        activePopup?.dismiss()
        val wrap = FrameLayout(this).apply {
            setPadding(UiKit.dp(this@EditorActivity, 14f), UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 14f), UiKit.dp(this@EditorActivity, 12f))
            background = UiKit.roundBg(UiKit.color(this@EditorActivity, R.color.bar), UiKit.dpF(this@EditorActivity, 14f), UiKit.color(this@EditorActivity, R.color.bar_line), UiKit.dp(this@EditorActivity, 1f))
            elevation = UiKit.dpF(this@EditorActivity, 8f)
            addView(content)
        }
        val pw = PopupWindow(wrap, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT)); isOutsideTouchable = true; elevation = UiKit.dpF(this@EditorActivity, 8f)
        }
        activePopup = pw
        pw.showAsDropDown(anchor, -UiKit.dp(this, 40f), UiKit.dp(this, 6f))
    }

    private fun customToolColor() {
        val ts=curTools
        val k=inkIndex()
        if(!hasOwnPalette()) return showColorPalettePopup(k,ts.activeColorSlot[k])
        val current=when(ts.tool) { Tool.TAPE -> ts.tapeColor; Tool.LASER -> ts.laserColor; else -> ts.textColor }
        InkColors.show(this,current,canvas) { col ->
            when(ts.tool) { Tool.TAPE -> ts.tapeColor=col; Tool.LASER -> ts.laserColor=col; else -> ts.textColor=col }
            applyActiveToolChange();saveToolPrefs();updateToolUi()
        }
    }

    private fun showColorPalettePopup(kindIdx:Int,slot:Int) {
        val ts=curTools
        InkColors.show(this,ts.colorSlots[kindIdx][slot],canvas) { c ->
            ts.colorSlots[kindIdx][slot]=c;ts.activeColorSlot[kindIdx]=slot
            applyActiveToolChange();saveToolPrefs();updateToolUi()
        }
    }

    private fun showWidthSliderPopup(kindIdx: Int, slot: Int, anchor: View) {
        val ts = curTools
        val isHl = kindIdx == 2; val minW = if (isHl) 6f else 0.5f; val maxW = if (isHl) 38f else 10f
        val cur = ts.widthSlots[kindIdx][slot]
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; minimumWidth = UiKit.dp(this@EditorActivity, 220f) }
        val lbl = TextView(this).apply { text = "粗细：${String.format(java.util.Locale.getDefault(), "%.1f", cur)} pt"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon)) }
        val sb = SeekBar(this).apply {
            max = 100; progress = (((cur - minW) / (maxW - minW)) * 100f).roundToInt().coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { val w = minW + (maxW - minW) * (p / 100f); ts.widthSlots[kindIdx][slot] = w; lbl.text = "粗细：${String.format(java.util.Locale.getDefault(), "%.1f", w)} pt"; applyActiveToolChange(); updateToolUi() }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { saveToolPrefs() }
            })
        }
        box.addView(lbl); box.addView(sb, LinearLayout.LayoutParams(UiKit.dp(this, 220f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiKit.dp(this@EditorActivity, 6f) })
        showPopupCard(anchor, box)
    }

    private fun showStrokeSettingsPopup(t: Tool, anchor: View) {
        val ts = curTools
        val k = when (t) { Tool.PEN -> 0; Tool.PENCIL -> 1; Tool.BALLPOINT -> 3; else -> 2 }
        val name = when (t) { Tool.PEN -> "钢笔设置"; Tool.PENCIL -> "铅笔设置"; Tool.BALLPOINT -> "圆珠笔设置"; else -> "荧光笔设置" }
        val isHl = k == 2; val minW = if (isHl) 6f else 0.5f; val maxW = if (isHl) 38f else 10f; val slot = ts.activeWidthSlot[k]
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; minimumWidth = UiKit.dp(this@EditorActivity, 250f) }
        box.addView(TextView(this).apply { text = name; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon)); paint.isFakeBoldText = true; setPadding(0, 0, 0, UiKit.dp(this@EditorActivity, 8f)) })
        val lbl = TextView(this).apply { text = "当前粗细：${String.format(java.util.Locale.getDefault(), "%.1f", ts.widthSlots[k][slot])} pt"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon_dim)) }
        val sb = SeekBar(this).apply {
            max = 100; progress = (((ts.widthSlots[k][slot] - minW) / (maxW - minW)) * 100f).roundToInt().coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { val w = minW + (maxW - minW) * (p / 100f); ts.widthSlots[k][slot] = w; lbl.text = "当前粗细：${String.format(java.util.Locale.getDefault(), "%.1f", w)} pt"; applyActiveToolChange(); updateToolUi() }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { saveToolPrefs() }
            })
        }
        box.addView(lbl)
        box.addView(sb)
        box.addView(command("压感与笔触", R.drawable.ic_tune) {
            activePopup?.dismiss()
            PenFeelDialog(this, StrokeKind.entries[k]).show()
        }.apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            background = UiKit.rippleRound(context, UiKit.color(context, R.color.tool_sel), 12f)
        })
        showPopupCard(anchor, box)
    }

    private fun showTapePopup(anchor: View) {
        val ts = curTools
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; minimumWidth = UiKit.dp(this@EditorActivity, 250f) }
        box.addView(TextView(this).apply { text = "记忆遮挡胶带"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon)); paint.isFakeBoldText = true; setPadding(0, 0, 0, UiKit.dp(this@EditorActivity, 8f)) })
        val lbl = TextView(this).apply { text = "胶带宽度：${ts.tapeThickness.roundToInt()} pt"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon_dim)) }
        val sb = SeekBar(this).apply {
            max = 36; progress = (ts.tapeThickness - 8f).roundToInt().coerceIn(0, 36)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { ts.tapeThickness = (p + 8).toFloat(); lbl.text = "胶带宽度：${ts.tapeThickness.roundToInt()} pt"; applyActiveToolChange() }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { saveToolPrefs() }
            })
        }
        box.addView(lbl); box.addView(sb)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, UiKit.dp(this@EditorActivity, 10f), 0, 0) }
        row.addView(UiKit.pillText(this, "本页全部展开") { canvas.setAllTapesRevealed(true); activePopup?.dismiss() }.apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(this@EditorActivity, 6f) } })
        row.addView(UiKit.pillText(this, "本页全部遮挡") { canvas.setAllTapesRevealed(false); activePopup?.dismiss() }.apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        box.addView(row); showPopupCard(anchor, box)
    }

    private fun showLaserPopup(anchor: View) {
        val ts = curTools
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(this).apply { text = "激光笔颜色"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon_dim)); setPadding(0, 0, 0, UiKit.dp(this@EditorActivity, 8f)) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        laserPalette.forEach { col ->
            row.addView(ColorDotView(this, 34f).apply {
                dotColor = col; isPicked = ts.laserColor == col
                setOnClickListener { ts.laserColor = col; applyActiveToolChange(); saveToolPrefs(); updateToolUi(); activePopup?.dismiss() }
            })
        }
        box.addView(row); showPopupCard(anchor, box)
    }

    private fun showEraserPopup(anchor: View) {
        val ts = curTools
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; minimumWidth = UiKit.dp(this@EditorActivity, 240f) }
        box.addView(TextView(this).apply { text = "橡皮擦设置"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon)); paint.isFakeBoldText = true; setPadding(0, 0, 0, UiKit.dp(this@EditorActivity, 8f)) })
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lateinit var strokeBtn: TextView; lateinit var pixelBtn: TextView
        fun styleModeBtns() {
            val whole = !ts.eraserPartial
            strokeBtn.background = UiKit.rippleRound(this, if (whole) UiKit.color(this, R.color.tool_sel) else Color.TRANSPARENT, 8f, UiKit.color(this, R.color.bar_line), 1f)
            strokeBtn.setTextColor(if (whole) UiKit.color(this, R.color.brand) else UiKit.color(this, R.color.icon))
            pixelBtn.background = UiKit.rippleRound(this, if (!whole) UiKit.color(this, R.color.tool_sel) else Color.TRANSPARENT, 8f, UiKit.color(this, R.color.bar_line), 1f)
            pixelBtn.setTextColor(if (!whole) UiKit.color(this, R.color.brand) else UiKit.color(this, R.color.icon))
        }
        strokeBtn = TextView(this).apply {
            text = "按笔画擦"; gravity = Gravity.CENTER; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 8f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(this@EditorActivity, 6f) }
            setOnClickListener { ts.eraserPartial = false; applyActiveToolChange(); saveToolPrefs(); styleModeBtns() }
        }
        pixelBtn = TextView(this).apply {
            text = "按像素擦"; gravity = Gravity.CENTER; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 8f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { ts.eraserPartial = true; applyActiveToolChange(); saveToolPrefs(); styleModeBtns() }
        }
        styleModeBtns(); modeRow.addView(strokeBtn); modeRow.addView(pixelBtn); box.addView(modeRow)
        val sizeLbl = TextView(this).apply { text = "橡皮大小：${ts.eraserSizeDp.roundToInt()} dp"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon_dim)); setPadding(0, UiKit.dp(this@EditorActivity, 10f), 0, 2) }
        val sb = SeekBar(this).apply {
            max = 60; progress = (ts.eraserSizeDp - 4f).roundToInt().coerceIn(0, 60)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { ts.eraserSizeDp = (p + 4).toFloat(); sizeLbl.text = "橡皮大小：${ts.eraserSizeDp.roundToInt()} dp"; applyActiveToolChange() }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { saveToolPrefs() }
            })
        }
        box.addView(sizeLbl); box.addView(sb)
        box.addView(TextView(this).apply {
            text = "清空当前页所有笔迹"; gravity = Gravity.CENTER; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(0xFFDC2626.toInt())
            setPadding(0, UiKit.dp(this@EditorActivity, 10f), 0, UiKit.dp(this@EditorActivity, 6f))
            background = UiKit.rippleRound(this@EditorActivity, Color.TRANSPARENT, 8f)
            setOnClickListener { activePopup?.dismiss(); confirmClearPage() }
        })
        showPopupCard(anchor, box)
    }

    private fun showRecolorPopup() {
        InkColors.show(this, curTools.textColor,canvas) { canvas.recolorSelection(it) }
    }

    private fun toggleBookmark() {
        val on = canvas.toggleBookmark(canvas.currentPageIndex())
        updateBookmarkIcon()
        toast(if (on) "已加入书签，长按可命名" else "已取消书签")
    }

    private fun appendPage() {
        canvas.addPageAfter(canvas.currentPageIndex())
        toast("已添加新页面")
    }

    internal fun startStudyCrop() = setCropMode(true)

    internal fun showWorkbook(book: Notebook, page: Int, changed: Boolean, focus: Boolean) {
        val panes = currentPanes().filter { it.id == book.id }
        if (panes.isEmpty()) {
            if (!focus) return
            openCreated(book.id)
            val target = leftPane
            target.canvas.post {
                if (leftPane === target && target.id == book.id) target.canvas.scrollToPage(page)
            }
        } else {
            if (changed) for (pane in panes) {
                pane.loadedGeneration = Repo.bookGeneration(book.id)
                pane.canvas.replaceSavedContent(book, if (focus) page else null)
                pane.savedPage = book.lastPage
            }
            if (!focus) return
            val pane = panes.firstOrNull { !it.isReadOnlyRef } ?: panes.first()
            setActivePane(pane)
            pane.canvas.scrollToPage(page)
        }
    }

    internal fun openStudyBook(id: String) = currentPanes().firstOrNull { it.id==id && !it.isReadOnlyRef }?.notebook
    internal fun saveStudyBook(book: Notebook): Boolean {
        val pane = currentPanes().firstOrNull { it.notebook === book } ?: return false
        pane.dirty = true
        return savePaneSyncAndCover(pane)
    }

    private fun openCommands(menu: NotebookMenu, anchor: View) {
        activePopup?.dismiss()
        val pane = activePane
        val cv = pane.canvas
        val book = pane.notebook
        val index = cv.currentPageIndex()
        val page = book.pages[index]
        val paged = !cv.isInfinite
        val pdf = book.pdfFile != null
        activePopup = anchor.panel {
            when (menu) {
                NotebookMenu.FILE -> {
                    section(if (splitKind == SplitKind.NONE) "当前笔记" else "当前笔记 · ${book.title}")
                    item("重命名", R.drawable.ic_pen) { promptRename(pane) }
                    item("历史版本", R.drawable.ic_history, "预览、恢复或另存为副本") { history() }
                    section("保存到本地")
                    item("整本 PDF", R.drawable.ic_pdf) {
                        pendingSavePdfAll = true
                        exportBookId = book.id
                        createPdfDoc.launch(Exporter.safeFileName(book.title, "pdf"))
                    }
                    if (paged) item("指定页 PDF", R.drawable.ic_leaf, "选择页码或连续范围") { chooseRange() }
                    item("当前页 PNG", R.drawable.ic_image) {
                        pendingSavePngPage = index
                        createPngDoc.launch(Exporter.safeFileName("${book.title}_p${index + 1}", "png"))
                    }
                    section("分享")
                    item("分享整本 PDF", R.drawable.ic_share) { sharePdf(allPages = true) }
                    item("分享当前页图片", R.drawable.ic_upload) { sharePng(index) }
                }
                NotebookMenu.INSERT -> {
                    section("添加内容")
                    item("图片", R.drawable.ic_image) { pickImage.launch("image/*") }
                    item("拍照扫描", R.drawable.ic_scan, "拍照后可手动调整边界") { requestScan() }
                    item("粘贴系统剪贴板", R.drawable.ic_clip, "粘贴外部文字或图片") { pasteSystem() }
                    section("整理笔记")
                    item("框选摘录", R.drawable.ic_crop, "框选页面内容，确认后插入") { setCropMode(true) }
                    item("插入空白", R.drawable.ic_space, "在两行之间拖动，调整间距") { gapMode() }
                }
                NotebookMenu.PAGE -> {
                    if (paged) {
                        section("页面与书签")
                        item("页面总览", R.drawable.ic_tiles, "缩略图、书签与页面排序") { openPageOverview() }
                        item("在本页后加页", R.drawable.ic_add_sheet) { appendPage() }
                        item(if (page.bookmarked) "取消书签" else "添加书签", R.drawable.ic_mark) { toggleBookmark() }
                        item("编辑书签名称", R.drawable.ic_edit_doc) { promptBookmarkLabel(index) }
                    }
                    val target = if (paged) "当前页" else "画布"
                    section(if (splitKind == SplitKind.NONE) target else "$target · ${book.title}")
                    item("纸张模板与颜色", R.drawable.ic_palette) { showPageStyleDialog(pane, index) }
                    if (paged) item("扩展页边留白", R.drawable.ic_margin) { showMarginDialog(index) }
                    item("书写图层", R.drawable.ic_stack) { layers() }
                    item("标题、标签与摘要", R.drawable.ic_text) {
                        Knowledge.prompt(this@EditorActivity, "页面摘要与 #标签", page.notes) {
                            page.notes = it
                            pane.dirty = true
                            scheduleSave()
                        }
                    }
                    if (paged) item("复制当前页", R.drawable.ic_copy) { cv.duplicatePage(index) }
                    section("清理")
                    item("清空当前页", R.drawable.ic_eraser, danger = true) { confirmClearPage() }
                    if (paged) item("删除当前页", R.drawable.ic_delete, danger = true) { confirmDeletePage(index) }
                }
                NotebookMenu.READ -> {
                    section("查阅")
                    item("在文档中搜索", R.drawable.ic_search) {
                        if (savePaneSyncAndCover(pane)) ContentSearch.dialog(this@EditorActivity, "", book.id) { focusRef(pane, it) }
                    }
                    if (pdf) {
                        item("PDF 目录", R.drawable.ic_list) { PdfReader.outline(this@EditorActivity, book) { cv.scrollToPage(it) } }
                        if (page.pdfIndex >= 0) item("选取本页文字与高亮", R.drawable.ic_highlighter) {
                            PdfReader.choose(this@EditorActivity, book, index) { lines ->
                                cv.highlightLines(index, lines, curTools.colorSlots[2][curTools.activeColorSlot[2]])
                            }
                        }
                    }
                    item("查看本页被引用的位置", R.drawable.ic_link) {
                        if (savePaneSyncAndCover(pane)) Knowledge.backlinks(this@EditorActivity, book.id, page.id)
                    }
                    if (paged) {
                        section("翻页方式")
                        for (mode in LayoutMode.entries) item(mode.label, R.drawable.ic_leaf, selected = book.layoutMode == mode) {
                            cv.setLayoutMode(mode)
                            refreshTopBarForActivePane()
                        }
                    }
                    section("视图")
                    item(if (paged) "重置缩放" else "适配全部内容", R.drawable.ic_focus) {
                        if (paged) cv.zoomToFit() else cv.fitInfiniteContent()
                    }
                    item("全屏专注", R.drawable.ic_fullscreen) { setFullscreen(true) }
                }
                NotebookMenu.STUDY -> {
                    section("当前文档")
                    if (pdf) item("PDF 批注汇总", R.drawable.ic_highlighter, "筛选重点，生成笔记或导出") {
                        if (currentPanes().all { savePaneSyncAndCover(it) }) {
                            AnnotationSummary.show(this@EditorActivity, snapshotNotebook(pane), cv::focusPage, ::openCreated)
                        }
                    }
                    if (paged) item("试卷练习", R.drawable.ic_study, "重新作答或对照历史答案") {
                        if (savePaneSyncAndCover(pane)) {
                            Practice.show(this@EditorActivity, snapshotNotebook(pane), index, ::openCreated) { id ->
                                if (pane === leftPane) openRightNotebook(id) else openCreated(id)
                            }
                        }
                    }
                    section("书架")
                    item("错题本", R.drawable.ic_note_wrong, "重做错题、查看解析与导出") {
                        if (currentPanes().all { savePaneSyncAndCover(it) }) Study.show(this@EditorActivity,Study.Kind.WRONG)
                    }
                    item("复习卡片", R.drawable.ic_note_cards, "今日复习与随机复习") {
                        if (currentPanes().all { savePaneSyncAndCover(it) }) Study.show(this@EditorActivity,Study.Kind.REVIEW)
                    }
                }
            }
        }
    }

    private fun openPageOverview() {
        activeOverviewDialog?.dismiss()
        var dlg: PageOverviewDialog? = null
        dlg = PageOverviewDialog(this, notebook, nbDir, pdfPages, { canvas.currentPageIndex() }, object : PageOverviewDialog.Callbacks {
            override fun onJumpToPage(index: Int) { canvas.scrollToPage(index) }
            override fun onAddPageAfter(index: Int) { canvas.addPageAfter(index) }
            override fun onDuplicatePage(index: Int) { canvas.duplicatePage(index) }
            override fun onDeletePage(index: Int) { if (checkpoint("删页前")) canvas.deletePage(index) }
            override fun onMovePage(from: Int, to: Int) { canvas.movePage(from, to) }
            override fun onStylePage(index: Int) { showPageStyleDialog(activePane, index) { dlg?.refresh() } }
            override fun onMarginPage(index: Int) { showMarginDialog(index) { dlg?.refresh() } }
            override fun onToggleBookmark(index: Int) { canvas.toggleBookmark(index); updateBookmarkIcon() }
            override fun onExportPagePng(index: Int) { sharePng(index) }
        })
        dlg.onDialogDismissed = { if (activeOverviewDialog === dlg) activeOverviewDialog = null }
        activeOverviewDialog = dlg
        dlg.show()
    }

    private fun showMarginDialog(pageIndex: Int, onDone: (() -> Unit)? = null) {
        val page = notebook.pages.getOrNull(pageIndex) ?: return
        val cw = page.contentWidth; val ch = page.contentHeight
        var leftPct = ((page.marginLeft / cw) * 100f).roundToInt().coerceIn(0, 120)
        var rightPct = ((page.marginRight / cw) * 100f).roundToInt().coerceIn(0, 120)
        var topPct = ((page.marginTop / ch) * 100f).roundToInt().coerceIn(0, 120)
        var bottomPct = ((page.marginBottom / ch) * 100f).roundToInt().coerceIn(0, 120)
        var chosenTpl = page.template; var chosenBg = page.bgColor

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(UiKit.dp(this@EditorActivity, 20f), UiKit.dp(this@EditorActivity, 10f), UiKit.dp(this@EditorActivity, 20f), UiKit.dp(this@EditorActivity, 6f)) }
        box.addView(TextView(this).apply { text = "扩展页边空白区域，方便在 PDF / Word / PPT 书页旁做批注（已有笔迹自动对齐不偏移）"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon_dim)); setPadding(0, 0, 0, UiKit.dp(this@EditorActivity, 10f)) })

        lateinit var sbL: SeekBar; lateinit var sbR: SeekBar; lateinit var sbT: SeekBar; lateinit var sbB: SeekBar
        lateinit var tvL: TextView; lateinit var tvR: TextView; lateinit var tvT: TextView; lateinit var tvB: TextView
        fun syncSliders() {
            sbL.progress = leftPct; tvL.text = "左侧留白：+$leftPct%"; sbR.progress = rightPct; tvR.text = "右侧留白：+$rightPct%"
            sbT.progress = topPct; tvT.text = "顶部留白：+$topPct%"; sbB.progress = bottomPct; tvB.text = "底部留白：+$bottomPct%"
        }

        val presets = listOf("无留白" to intArrayOf(0, 0, 0, 0), "右侧笔记 +45%" to intArrayOf(0, 45, 0, 0), "右侧宽栏 +85%" to intArrayOf(0, 85, 0, 0), "左右双侧 +30%" to intArrayOf(30, 30, 0, 0), "底部演算 +45%" to intArrayOf(0, 0, 0, 45))
        val presetScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val tplBtns = ArrayList<TextView>(); val tplOptions = listOf(Template.BLANK, Template.LINED, Template.GRID, Template.DOTTED)
        fun styleTpls() {
            tplOptions.forEachIndexed { i, t ->
                val sel = t == chosenTpl
                tplBtns[i].background = UiKit.rippleRound(this, if (sel) UiKit.color(this, R.color.tool_sel) else Color.TRANSPARENT, 8f, if (sel) UiKit.color(this, R.color.brand) else UiKit.color(this, R.color.bar_line), 1f)
                tplBtns[i].setTextColor(if (sel) UiKit.color(this, R.color.brand) else UiKit.color(this, R.color.icon))
            }
        }
        presets.forEach { (lbl, vals) ->
            presetRow.addView(UiKit.pillText(this, lbl) {
                leftPct = vals[0]; rightPct = vals[1]; topPct = vals[2]; bottomPct = vals[3]
                if (vals.any { it > 0 } && chosenTpl == Template.BLANK) { chosenTpl = Template.LINED; styleTpls() }
                syncSliders()
            }.apply { elevation = 0f; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(this@EditorActivity, 6f) } })
        }
        presetScroll.addView(presetRow); box.addView(presetScroll)

        fun addSlider(label: String, init: Int, onSet: (Int) -> Unit): Pair<TextView, SeekBar> {
            val tv = TextView(this).apply { text = "$label：+$init%"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon)); setPadding(0, UiKit.dp(this@EditorActivity, 8f), 0, 0) }
            val sb = SeekBar(this).apply {
                max = 120; progress = init
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { onSet(p); tv.text = "$label：+$p%" }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            box.addView(tv); box.addView(sb); return tv to sb
        }
        addSlider("右侧留白", rightPct) { rightPct = it }.also { tvR = it.first; sbR = it.second }
        addSlider("左侧留白", leftPct) { leftPct = it }.also { tvL = it.first; sbL = it.second }
        addSlider("顶部留白", topPct) { topPct = it }.also { tvT = it.first; sbT = it.second }
        addSlider("底部留白", bottomPct) { bottomPct = it }.also { tvB = it.first; sbB = it.second }

        box.addView(TextView(this).apply { text = "留白区域底纹"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon)); paint.isFakeBoldText = true; setPadding(0, UiKit.dp(this@EditorActivity, 10f), 0, UiKit.dp(this@EditorActivity, 6f)) })
        val tplRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tplOptions.forEachIndexed { idx, t ->
            val b = TextView(this).apply {
                text = t.label; gravity = Gravity.CENTER; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 8f))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = if (idx < tplOptions.lastIndex) UiKit.dp(this@EditorActivity, 6f) else 0 }
                setOnClickListener { chosenTpl = t; styleTpls() }
            }
            tplBtns.add(b); tplRow.addView(b)
        }
        styleTpls(); box.addView(tplRow)

        box.addView(TextView(this).apply { text = "留白纸张底色"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon)); paint.isFakeBoldText = true; setPadding(0, UiKit.dp(this@EditorActivity, 10f), 0, UiKit.dp(this@EditorActivity, 6f)) })
        val bgRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val bgDots = ArrayList<ColorDotView>()
        UiKit.PAPER_COLORS.forEach { (col, lbl) ->
            val w = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
            val dot = ColorDotView(this, 32f).apply {
                dotColor = col; isPicked = col == chosenBg
                setOnClickListener { chosenBg = col; bgDots.forEach { d -> d.isPicked = d.dotColor == chosenBg } }
            }
            bgDots.add(dot); w.addView(dot)
            w.addView(TextView(this).apply { text = lbl; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon_dim)) })
            bgRow.addView(w)
        }
        box.addView(bgRow)

        AlertDialog.Builder(this)
            .setTitle("扩展页边留白（第 ${pageIndex + 1} 页）")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("应用到全部页面") { _, _ -> if (!checkpoint("批量改留白前")) return@setPositiveButton; canvas.setPageMargins(notebook.pages.indices.toList(), leftPct / 100f, rightPct / 100f, topPct / 100f, bottomPct / 100f, chosenTpl, chosenBg); onDone?.invoke(); toast("已为全部页面应用留白设置") }
            .setNeutralButton("仅当前页") { _, _ -> canvas.setPageMargins(listOf(pageIndex), leftPct / 100f, rightPct / 100f, topPct / 100f, bottomPct / 100f, chosenTpl, chosenBg); onDone?.invoke(); toast("已为第 ${pageIndex + 1} 页应用留白") }
            .setNegativeButton("取消", null).show()
    }

    private fun promptBookmarkLabel(pageIndex: Int) {
        val page = notebook.pages.getOrNull(pageIndex) ?: return
        val edit = EditText(this).apply { setText(page.bookmarkLabel); hint = "例如：第三章 重点定理推导"; isSingleLine = true; setSelection(text.length) }
        val wrap = FrameLayout(this).apply { setPadding(UiKit.dp(this@EditorActivity, 20f), UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 20f), 0); addView(edit) }
        AlertDialog.Builder(this).setTitle("第 ${pageIndex + 1} 页书签名称").setView(wrap)
            .setPositiveButton("保存书签") { _, _ -> canvas.toggleBookmark(pageIndex, edit.text.toString().trim()); updateBookmarkIcon(); toast("书签已保存") }
            .setNegativeButton("取消", null).show()
    }

    private fun showPageStyleDialog(pane: DocPane, pageIndex: Int = pane.canvas.currentPageIndex(), onDone: (() -> Unit)? = null) {
        val targetNb = pane.notebook
        val targetCanvas = pane.canvas
        val page = targetNb.pages.getOrNull(pageIndex) ?: return
        var chosenTpl = page.template; var chosenBg = page.bgColor
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(UiKit.dp(this@EditorActivity, 20f), UiKit.dp(this@EditorActivity, 14f), UiKit.dp(this@EditorActivity, 20f), UiKit.dp(this@EditorActivity, 8f)) }
        box.addView(TextView(this).apply { text = if (targetCanvas.isInfinite) "画布底纹" else "纸张模板"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon)); paint.isFakeBoldText = true })
        val tplBtns = ArrayList<TextView>()
        val tpls = if (targetCanvas.isInfinite) listOf(Template.BLANK, Template.LINED, Template.GRID, Template.DOTTED) else Template.entries
        if (chosenTpl !in tpls) chosenTpl = tpls.first()
        fun refreshTpls() {
            tpls.forEachIndexed { i, t ->
                val sel = t == chosenTpl
                tplBtns[i].background = UiKit.rippleRound(this, if (sel) UiKit.color(this, R.color.tool_sel) else Color.TRANSPARENT, 8f, if (sel) UiKit.color(this, R.color.brand) else UiKit.color(this, R.color.bar_line), if (sel) 1.5f else 1f)
                tplBtns[i].setTextColor(if (sel) UiKit.color(this, R.color.brand) else UiKit.color(this, R.color.icon))
            }
        }
        val cols = if (tpls.size == 4) 2 else 3
        var row: LinearLayout? = null
        tpls.forEachIndexed { idx, t ->
            if (idx % cols == 0) { row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, UiKit.dp(this@EditorActivity, 6f), 0, 0) }; box.addView(row) }
            val b = TextView(this).apply {
                text = t.label; gravity = Gravity.CENTER; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 10f), UiKit.dp(this@EditorActivity, 8f), UiKit.dp(this@EditorActivity, 10f))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = if (idx % cols < cols - 1) UiKit.dp(this@EditorActivity, 6f) else 0 }
                setOnClickListener { chosenTpl = t; refreshTpls() }
            }
            tplBtns.add(b); row!!.addView(b)
        }
        refreshTpls()

        box.addView(TextView(this).apply { text = "纸张底色"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon)); paint.isFakeBoldText = true; setPadding(0, UiKit.dp(this@EditorActivity, 14f), 0, UiKit.dp(this@EditorActivity, 6f)) })
        val bgRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val bgDots = ArrayList<ColorDotView>()
        UiKit.PAPER_COLORS.forEach { (col, label) ->
            val colWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
            val dot = ColorDotView(this, 36f).apply { dotColor = col; isPicked = col == chosenBg; setOnClickListener { chosenBg = col; bgDots.forEach { d -> d.isPicked = d.dotColor == chosenBg } } }
            bgDots.add(dot); colWrap.addView(dot)
            colWrap.addView(TextView(this).apply { text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon_dim)) })
            bgRow.addView(colWrap)
        }
        box.addView(bgRow)
        val custom=UiKit.pillText(this,"自定义底色") {}
        custom.setOnClickListener { InkColors.show(this,chosenBg,null) { c->
            chosenBg=c or -0x1000000;custom.text="底色 #%06X".format(chosenBg and 0xffffff)
        } }
        box.addView(custom)

        val dlg = AlertDialog.Builder(this).setTitle(if (targetCanvas.isInfinite) "画布底纹与底色" else "更换纸张样式（第 ${pageIndex + 1} 页）").setView(box)
            .setPositiveButton("应用") { _, _ ->
                targetCanvas.setPageStyle(listOf(pageIndex), chosenTpl, chosenBg)
                onDone?.invoke()
            }
            .setNegativeButton("取消", null)
        if (!targetCanvas.isInfinite && targetNb.pages.size > 1) {
            dlg.setNeutralButton("应用到全部页面") { _, _ ->
                if (!checkpoint("批量改纸张前", pane)) return@setNeutralButton
                targetCanvas.setPageStyle(targetNb.pages.indices.toList(), chosenTpl, chosenBg)
                onDone?.invoke()
            }
        }
        dlg.show()
    }

    private fun showTextDialog(pageIndex: Int, existing: TextItem?, x: Float, y: Float) {
        val ts = curTools
        val pageBg = notebook.pages.getOrNull(pageIndex)?.bgColor ?: Page.PAPER_WHITE
        val darkPaper = com.inknote.app.ink.PageRenderer.isDark(pageBg)
        var fSize = existing?.fontSize ?: ts.textSize
        var col = existing?.color ?: ts.textColor
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(UiKit.dp(this@EditorActivity, 20f), UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 20f), UiKit.dp(this@EditorActivity, 4f)) }
        val edit = EditText(this).apply {
            setText(existing?.text ?: ""); hint = "输入文字..."; minLines = 3; maxLines = 8; gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setTextColor(col)
            setHintTextColor(if (darkPaper) 0x88FFFFFF.toInt() else 0x8864748B.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, fSize.coerceIn(12f, 30f))
            setPadding(UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 10f), UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 10f))
            background = UiKit.roundBg(pageBg, UiKit.dpF(this@EditorActivity, 10f), UiKit.color(this@EditorActivity, R.color.bar_line), UiKit.dp(this@EditorActivity, 1f))
        }
        box.addView(edit)
        val sizeLbl = TextView(this).apply { text = "字号：${fSize.roundToInt()} pt"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(UiKit.color(this@EditorActivity, R.color.icon_dim)); setPadding(0, UiKit.dp(this@EditorActivity, 8f), 0, 2) }
        val sb = SeekBar(this).apply {
            max = 36; progress = (fSize - 10f).roundToInt().coerceIn(0, 36)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { fSize = (p + 10).toFloat(); sizeLbl.text = "字号：${fSize.roundToInt()} pt"; edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, fSize.coerceIn(12f, 30f)) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        box.addView(sizeLbl); box.addView(sb)
        val dots = ArrayList<ColorDotView>()
        var colorRow: LinearLayout? = null
        UiKit.INK_COLORS.forEachIndexed { idx, c ->
            if (idx % 6 == 0) {
                colorRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, UiKit.dp(this@EditorActivity, if (idx == 0) 8f else 4f), 0, 0)
                }
                box.addView(colorRow)
            }
            val dot = ColorDotView(this, 30f).apply {
                dotColor = c; isPicked = c == col
                setOnClickListener { col = c; edit.setTextColor(c); dots.forEachIndexed { i, d -> d.isPicked = UiKit.INK_COLORS[i] == col } }
            }
            dots.add(dot); colorRow!!.addView(dot)
        }
        box.addView(UiKit.pillText(this,"更多颜色") { InkColors.show(this,col,null) { chosen ->
            col=chosen;edit.setTextColor(chosen);dots.forEach { d->d.isPicked=d.dotColor==chosen }
        } })
        val builder = AlertDialog.Builder(this).setTitle(if (existing == null) "插入文本框" else "编辑文本框").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("确定") { _, _ ->
                val txt = edit.text.toString().trimEnd()
                ts.textSize = fSize; ts.textColor = col; applyActiveToolChange(); saveToolPrefs()
                if (txt.isEmpty()) { if (existing != null) canvas.putText(pageIndex, existing, null) }
                else {
                    val page = notebook.pages.getOrNull(pageIndex)
                    val boxW = existing?.boxWidth ?: if (canvas.isInfinite) 300f else ((page?.width ?: Page.A4_W) - x - 28f).coerceIn(160f, 360f)
                    canvas.putText(pageIndex, existing, TextItem(txt, existing?.x ?: x, existing?.y ?: y, boxW, fSize, col))
                }
            }.setNegativeButton("取消", null)
        if (existing != null) builder.setNeutralButton("删除") { _, _ -> canvas.putText(pageIndex, existing, null) }
        builder.show()
    }

    private fun promptRename(pane: DocPane) {
        if (activePane !== pane) setActivePane(pane)
        val edit = EditText(this).apply { setText(pane.notebook.title); setSelection(text.length); isSingleLine = true }
        val wrap = FrameLayout(this).apply { setPadding(UiKit.dp(this@EditorActivity, 20f), UiKit.dp(this@EditorActivity, 12f), UiKit.dp(this@EditorActivity, 20f), 0); addView(edit) }
        AlertDialog.Builder(this).setTitle("重命名笔记本").setView(wrap)
            .setPositiveButton("保存") { _, _ ->
                val name = edit.text.toString().trim()
                if (name.isNotEmpty()) {
                    pane.notebook.title = name
                    if (leftPane === pane) titleTv.text = name
                    if (rightPane === pane) rightHeaderTitle.text = name
                    else if (pane === leftPane && splitKind == SplitKind.SAME_DOC_REF) rightHeaderTitle.text = "$name（对照只读）"
                    Repo.rename(pane.id, name); pane.dirty = true; scheduleSave(); rebuildTabBar()
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun checkpoint(reason: String, pane: DocPane = activePane): Boolean {
        if (pane.isReadOnlyRef || !savePaneSyncAndCover(pane)) return false
        return try { Versions.capture(pane.id, reason); true }
        catch (e: Exception) { toast("未能保留历史版本，已取消操作"); false }
    }

    private fun openCreated(id: String) {
        if (rightPane?.id == id || splitKind == SplitKind.SAME_DOC_REF) closeSplitPane(clearMemory = false)
        if (!loadLeftNotebook(id)) { toast("已保存到书架，请从书架打开"); return }
        rebuildTabBar()
    }

    private fun history() {
        val pane = activePane
        if (!savePaneSyncAndCover(pane)) return
        HistoryDialog.show(this, pane.notebook, pane.canvas.currentPageIndex(), { restored ->
            for (target in listOfNotNull(leftPane, rightPane).filter { it.id == restored.id }) {
                target.loadedGeneration = Repo.bookGeneration(target.id)
                target.savedPage = restored.lastPage
                target.coverPending = true
                target.canvas.replaceSavedContent(restored, restored.lastPage)
            }
            Repo.coverFile(restored.id).delete()
            refreshTopBarForActivePane(); toast("已恢复，原内容已存入历史版本")
        }, ::openCreated)
    }

    private var cancelGap: (() -> Unit)? = null
    @SuppressLint("ClickableViewAccessibility")
    private fun gapMode() {
        if (cancelGap != null || canvas.readOnly) return
        if (cropMode) setCropMode(false)
        val cv = canvas
        val root = findViewById<FrameLayout>(android.R.id.content)
        val cover = FrameLayout(this)
        val hint = TextView(this).apply {
            text = if (cv.isInfinite || notebook.pdfFile == null) "在两行之间下拖加空白，上拖收紧" else "在 PDF 页边留白中上下拖动"
            textSize = 14f; setTextColor(UiKit.color(context, R.color.icon))
        }
        fun exit(commit: Boolean) {
            if (commit && !checkpoint("调整空白前")) return
            cv.onGapReady = null; cv.endGap(commit); cancelGap = null; root.removeView(cover)
        }
        val apply = pill("确认") { exit(true) }.apply { isEnabled = false; alpha = 0.4f }
        val controls = row().apply {
            isClickable = true
            setBackgroundColor(UiKit.color(context, R.color.bar))
            val pad = UiKit.dp(context, 8f); setPadding(pad, pad, pad, pad)
            addView(pill("取消") { exit(false) }); addView(hint, LinearLayout.LayoutParams(0, -2, 1f))
            hint.gravity = Gravity.CENTER; addView(apply)
        }
        cover.addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            topMargin = androidx.core.view.ViewCompat.getRootWindowInsets(root)?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: 0
        })
        val xy = IntArray(2)
        var outside = false
        cover.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) outside = false
            if (outside) return@setOnTouchListener true
            cv.getLocationOnScreen(xy)
            val local = MotionEvent.obtain(event)
            local.offsetLocation(event.rawX - xy[0] - event.x, event.rawY - xy[1] - event.y)
            try {
                if (event.actionMasked == MotionEvent.ACTION_DOWN &&
                    (local.x !in 0f..cv.width.toFloat() || local.y !in 0f..cv.height.toFloat())) {
                    outside = true; hint.text = "请在当前画布内拖动"; true
                } else cv.onTouchEvent(local)
            } finally { local.recycle() }
        }
        cv.onGapReady = { label, valid ->
            hint.text = label; apply.isEnabled = valid; apply.alpha = if (valid) 1f else 0.4f
        }
        cancelGap = { exit(false) }; cv.beginGap(); root.addView(cover, FrameLayout.LayoutParams(-1, -1))
    }

    private fun confirmClearPage() {
        AlertDialog.Builder(this).setTitle("清空当前页？").setMessage("清空后可通过撤销恢复。")
            .setPositiveButton("清空") { _, _ -> if (checkpoint("清空前")) canvas.clearPage(canvas.currentPageIndex()) }.setNegativeButton("取消", null).show()
    }

    private fun confirmDeletePage(idx: Int) {
        AlertDialog.Builder(this).setTitle("删除第 ${idx + 1} 页？").setMessage("删除后可通过撤销恢复。")
            .setPositiveButton("删除") { _, _ -> if (checkpoint("删页前")) canvas.deletePage(idx) }.setNegativeButton("取消", null).show()
    }

    private fun applyDock() {
        val root=stageOverlayHost.parent as LinearLayout
        val dock=Prefs.getInt("toolDock",0).coerceIn(0,4)
        (toolBarWrap.parent as? ViewGroup)?.removeView(toolBarWrap)
        root.removeView(toolDivider)
        toolBarWrap.translationX=0f
        toolBarWrap.translationY=0f
        toolBarWrap.elevation=0f
        toolBarWrap.configure(dock)
        when(dock) {
            0 -> {
                root.addView(toolDivider,root.indexOfChild(stageOverlayHost))
                root.addView(toolBarWrap,root.indexOfChild(toolDivider),LinearLayout.LayoutParams(-1,-2))
            }
            1 -> {
                root.addView(toolDivider)
                root.addView(toolBarWrap,LinearLayout.LayoutParams(-1,-2))
            }
            else -> {
                val gravity=when(dock) {
                    3 -> Gravity.CENTER_VERTICAL or Gravity.LEFT
                    4 -> Gravity.CENTER_VERTICAL or Gravity.RIGHT
                    else -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
                }
                val gap=UiKit.dp(this,8f)
                stageOverlayHost.addView(toolBarWrap,FrameLayout.LayoutParams(-2,-2,gravity).apply {
                    setMargins(gap,gap,gap,gap)
                })
                toolBarWrap.elevation=UiKit.dpF(this,6f)
            }
        }
        updateRackVisibility()
    }
    private fun toolOrder() = orderedTools()
    private fun arrangeTools() {
        toolBarWrap.pens.removeAllViews()
        toolOrder().filterNot { it in listOf(Tool.TEXT, Tool.HAND, Tool.LASSO) }.forEach {
            toolBarWrap.pens.addView(toolBtns.getValue(it).apply { iconOnly = true })
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun dragHandle(): View {
        var offset = 0f
        var dx = 0f
        return command("⠿") {}.apply {
            setPadding(0,0,0,0)
            contentDescription = "拖动工具栏"
            setOnTouchListener { v, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        v.parent.requestDisallowInterceptTouchEvent(true)
                        dx = e.rawX - toolBarWrap.x
                        offset = e.rawY - toolBarWrap.y
                    }
                    MotionEvent.ACTION_MOVE -> {
                        toolBarWrap.x = (e.rawX - dx).coerceIn(0f, maxOf(0, stageOverlayHost.width-toolBarWrap.width).toFloat())
                        toolBarWrap.y = (e.rawY - offset).coerceIn(0f, maxOf(0, stageOverlayHost.height-toolBarWrap.height).toFloat())
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.parent.requestDisallowInterceptTouchEvent(false)
                }
                true
            }
        }
    }

    private fun openPenCase(anchor: View) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val columns = ((resources.configuration.screenWidthDp - 54) / 48).coerceIn(3, 5)
        toolOrder().chunked(columns).forEach { group ->
            val row = row()
            group.forEach { tool ->
                val ref = toolBtns.getValue(tool)
                row.addView(ToolButtonView(this, ref.glyph) {
                    activePopup?.dismiss()
                    onToolClicked(tool, anchor)
                }.apply {
                    accentColor = ref.accentColor
                    isPicked = ref.isPicked
                })
            }
            box.addView(row)
        }
        box.addView(command("调整笔盒与工具栏", R.drawable.ic_tune) {
            activePopup?.dismiss()
            openEditorPreferences(SettingsPage.RACK)
        })
        showPopupCard(anchor, box)
    }

    private fun openInkOptions(anchor: View) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        colorDots.chunked(4).forEachIndexed { line, dots ->
            val row = row()
            dots.forEachIndexed { i, dot ->
                row.addView(ColorDotView(this, 36f).apply {
                    isPicked = dot.isPicked
                    dotColor = dot.dotColor
                    contentDescription = dot.contentDescription
                    setOnClickListener { activePopup?.dismiss(); onColorSlotClicked(line * 4 + i) }
                    setOnLongClickListener { activePopup?.dismiss(); dot.performLongClick() }
                })
            }
            box.addView(row)
        }
        run {
            val row = row()
            widthDots.forEachIndexed { i, dot ->
                row.addView(WidthDotView(this, 32f).apply {
                    isPicked = dot.isPicked
                    dotColor = dot.dotColor
                    radiusFraction = dot.radiusFraction
                    contentDescription = dot.contentDescription
                    tooltipText = dot.tooltipText
                    setOnClickListener { activePopup?.dismiss(); onWidthSlotClicked(i, anchor) }
                })
            }
            box.addView(row)
        }
        box.addView(command("自定义颜色", R.drawable.ic_palette) { activePopup?.dismiss(); customToolColor() })
        showPopupCard(anchor, box)
    }

    private fun layers() {
        val pane=activePane
        val p=notebook.pages[canvas.currentPageIndex()]
        val state=Knowledge.meta(p.layerState)
        val group=state.optJSONObject("layers") ?: org.json.JSONObject()
        if(!group.has("base")) group.put("base",org.json.JSONObject().put("name","默认层"))
        p.refreshLayers()
        fun update(active:String) {
            state.put("layers",group).put("current",active)
            p.layerState=state.toString()
            p.refreshLayers();p.touch()
            pane.canvas.clearSelection();pane.canvas.invalidate()
            pane.dirty=true;scheduleSave()
        }
        val ids=group.keys().asSequence().filterNot { it==SolutionSheet.LAYER }.toList()
        val labels=ids.map {
            val obj=group.getJSONObject(it)
            (if(p.currentLayer==it) "✓ " else "")+obj.getString("name")+
                (if(obj.optBoolean("hidden")) " · 已隐藏" else "")+
                (if(obj.optBoolean("locked")) " · 已锁定" else "")
        }+"＋ 新建书写图层"
        AlertDialog.Builder(this).setTitle("本页图层 · PDF 底图固定").setItems(labels.toTypedArray()) { _,i->
            if(i==ids.size) {
                Knowledge.prompt(this,"图层名","图层 "+(i+1)) { title->
                    if(title.isNotBlank()) {
                        val id=newId()
                        group.put(id,org.json.JSONObject().put("name",title))
                        update(id)
                    }
                }
            } else {
                val id=ids[i];val obj=group.getJSONObject(id)
                val opts=arrayOf("切换到此层",if(obj.optBoolean("hidden")) "显示" else "隐藏",if(obj.optBoolean("locked")) "解锁" else "锁定","重命名")
                AlertDialog.Builder(this).setTitle(obj.getString("name")).setItems(opts) { _,which->
                    when(which) {
                        0->{obj.put("hidden",false).put("locked",false);update(id)}
                        3->Knowledge.prompt(this,"图层名",obj.getString("name")) { title->
                            if(title.isNotBlank()) {obj.put("name",title);update(p.currentLayer)}
                        }
                        else->{
                            val field=if(which==1) "hidden" else "locked"
                            val other=ids.firstOrNull { key ->
                                val o=group.getJSONObject(key)
                                key!=id && !o.optBoolean("hidden") && !o.optBoolean("locked")
                            }
                            if(id==p.currentLayer && other==null) toast("请先新建或解锁其他书写层")
                            else {
                                obj.put(field,!obj.optBoolean(field))
                                update(if(id==p.currentLayer) other!! else p.currentLayer)
                            }
                        }
                    }
                }.show()
            }
        }.show()
    }

    private fun openEditorPreferences(page: SettingsPage = SettingsPage.LOOK) {
        activePopup?.dismiss()
        val slots = curTools.colorSlots[inkIndex()]
        showPreferences(page, slots) { changed ->
            when (changed) {
                PreferenceChange.INPUT -> updateInputMode()
                PreferenceChange.DOCK -> applyDock()
                PreferenceChange.RACK -> updateRackVisibility()
                PreferenceChange.ORDER -> arrangeTools()
                PreferenceChange.INK -> {
                    applyActiveToolChange()
                    saveToolPrefs()
                    updateToolUi()
                }
                PreferenceChange.SPLIT -> {
                    if (!Prefs.splitIndependentTools) syncToolToOtherPane(activePane)
                    if (Prefs.rememberSplitState) persistCurrentSplitMemory()
                }
                PreferenceChange.SYNC -> {
                    topBar.syncState = if (autoSync) "待同步" else "手动同步"
                    scheduleLive(600)
                }
            }
        }
    }

    private fun updateRackVisibility() {
        val show = !fullscreen && !Prefs.rackHidden
        toolBarWrap.visibility = if (show) View.VISIBLE else View.GONE
        toolDivider.visibility = if (show && Prefs.getInt("toolDock",0)<2) View.VISIBLE else View.GONE
        topBar.setFolded(Prefs.rackHidden, Prefs.getInt("toolDock",0))
        if (::activePane.isInitialized) {
            pastePill.visibility = View.GONE
            stageOverlayHost.post {
                if (!isDestroyed) {
                    val cv = activePane.canvas
                    cv.selection?.let { cv.listener?.onSelectionChanged(cv.selectionScreenRect(it)) }
                }
            }
        }
    }

    private fun setFullscreen(enable: Boolean) {
        fullscreen = enable
        val vis = if (enable) View.GONE else View.VISIBLE
        updateTabVisibility()
        topBar.visibility = vis; topDivider.visibility = vis
        updateRackVisibility()
        exitFsBtn.visibility = if (enable) View.VISIBLE else View.GONE
        val ctrl = WindowCompat.getInsetsController(window, window.decorView)
        ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (enable) ctrl.hide(WindowInsetsCompat.Type.systemBars()) else ctrl.show(WindowInsetsCompat.Type.systemBars())
    }

    // ========================================================================= Image Import & Export

    private fun chooseRange() {
        val input=EditText(this).apply { hint="例如 3-8，12，16-18";isSingleLine=true }
        val count=notebook.pages.size
        val dlg=AlertDialog.Builder(this).setTitle("导出指定页 · 共 $count 页").setView(input)
            .setPositiveButton("选择位置",null).setNegativeButton("取消",null).show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val range=runCatching { Exporter.parsePages(input.text.toString(),count) }.getOrNull()
            if(range==null) { input.error="请输入 1 到 $count 的页码或连续范围";return@setOnClickListener }
            pendingRange=range;exportBookId=notebook.id;dlg.dismiss()
            createPdfDoc.launch(Exporter.safeFileName(notebook.title+"_选页","pdf"))
        }
    }

    private fun pasteSystem() {
        val cm=getSystemService(android.content.ClipboardManager::class.java)
        val clip=cm.primaryClip
        if(clip==null || clip.itemCount==0) { toast("剪贴板为空");return }
        val item=clip.getItemAt(0)
        val u=item.uri
        if(u!=null && (clip.description.hasMimeType("image/*") || runCatching { contentResolver.getType(u)?.startsWith("image/")==true }.getOrDefault(false))) {
            importImageUri(u);return
        }
        val text=item.text?.toString() ?: u?.toString()
        if(text.isNullOrBlank()) toast("请先复制图片或文字")
        else canvas.pasteText(text,curTools.textSize,curTools.textColor)
    }

    private val photoResult=registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val path=pendingScan
        pendingScan=null
        if(path!=null) {
            val file=File(cacheDir,"export/$path")
            if(ok) editPhoto(file,null,-1) else file.delete()
        }
    }
    private val cameraPermission=registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if(allowed) takePhoto() else toast("拍照需要相机权限")
    }
    private fun requestScan() { cameraPermission.launch(android.Manifest.permission.CAMERA) }
    private fun takePhoto() {
        try {
            val f=File.createTempFile("photo_",".jpg",File(cacheDir,"export").apply { mkdirs() })
            pendingScan=f.name
            photoResult.launch(androidx.core.content.FileProvider.getUriForFile(this,packageName+".files",f))
        } catch(_:Exception) { toast("无法启动相机") }
    }
    // A decode, scan or crop can finish after the user starts writing, switches
    // panes or turns a page. Only the newly created file belongs to this request.
    private inner class ImageDestination(
        val pane: DocPane,
        index: Int = pane.canvas.currentPageIndex(),
        val original: ImageItem? = null,
    ) {
        private val cv = pane.canvas
        private val page = pane.notebook.pages.getOrNull(index)
        private val version = page?.version
        private val tool = cv.tool
        private val selection = cv.selection
        private var waited = false

        fun place(file: File, w: Int, h: Int, meta: String = "") {
            if (isFinishing || isDestroyed || savedForExit || pane !in currentPanes() || pane.id in deletedDraftIds) {
                file.delete()
                if (pendingExcerpts.remove(this) && !isFinishing && !isDestroyed) toast("目标笔记已关闭，摘录未插入")
                return
            }
            if (cv.inputInProgress) {
                waited = true
                App.main.postDelayed({ place(file, w, h, meta) }, 60)
                return
            }
            val excerpt = pendingExcerpts.remove(this)
            val pi = pane.notebook.pages.indexOfFirst { it.id == page?.id }
            val select = !waited && foreground && pane === activePane && pi >= 0 &&
                (pi == cv.currentPageIndex() || (excerpt && cv.isPageVisible(pi))) &&
                page != null && page === pane.notebook.pages.getOrNull(pi) && page.version == version &&
                tool == cv.tool && selection === cv.selection && !cropMode &&
                currentPanes().none { it.canvas.inputInProgress }
            val placed = when {
                pi < 0 || pane.isReadOnlyRef || w <= 0 || h <= 0 -> false
                original == null -> cv.insertImage(file.name, w, h, meta, pi, select)
                else -> {
                    val b = original.rect
                    val s = minOf(b.width() / w, b.height() / h)
                    val rect = RectF(0f, 0f, w * s, h * s)
                    rect.offset(b.centerX() - rect.centerX(), b.centerY() - rect.centerY())
                    cv.replaceItem(pi, original, ImageItem(file.name, rect))
                }
            }
            if (!placed) {
                file.delete()
                if (excerpt) toast("摘录未插入，请检查目标页面和图层是否可编辑")
                else if (pi < 0 || original != null) toast("原页面或图片已变更，请重试")
            } else {
                if (!foreground) savePaneAsync(pane)
                if (excerpt && !select) {
                    toast(if (cv.isInfinite) "摘录已插入「${pane.notebook.title}」画布"
                        else "摘录已插入「${pane.notebook.title}」第 ${pi + 1} 页")
                } else if (original == null && meta.isEmpty()) {
                    toast(if (select) "图片已插入，可拖动或缩放角点调整位置" else "图片已插入第 ${pi + 1} 页")
                }
            }
        }
    }

    private fun editPhoto(file:File,old:ImageItem?,pi:Int) {
        val pane=activePane
        val destination = ImageDestination(pane, if (old == null) pane.canvas.currentPageIndex() else pi, old)
        App.bg {
            val bmp=runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder,info,_ ->
                    val ratio=minOf(1f,2600f/maxOf(info.size.width,info.size.height))
                    decoder.setTargetSize(maxOf(1,(info.size.width*ratio).toInt()),maxOf(1,(info.size.height*ratio).toInt()))
                    decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
            if(old==null) file.delete()
            App.ui {
                if(isFinishing || isDestroyed || pane!==activePane) return@ui
                if(bmp==null) { toast("无法读取图片");return@ui }
                ScanSheet(this,bmp,old==null).open(pane.dir) { name,w,h ->
                    destination.place(File(pane.dir, name), w, h)
                }
            }
        }
    }
    private fun focusRef(pane:DocPane,ref:org.json.JSONObject) {
        val id=ref.optString("page")
        if(id.isEmpty()) return
        pane.canvas.focusPage(id,ref.optString("region").takeIf { it.isNotEmpty() }?.let { val parts=it.split(",").mapNotNull(String::toFloatOrNull)
            if(parts.size==4 && parts.all { n->n.isFinite() }) RectF(parts[0],parts[1],parts[2],parts[3]) else null })
    }

    private fun followRef(ref:org.json.JSONObject) {
        val id=ref.optString("doc")
        when(id) {
            leftPane.id -> focusRef(leftPane,ref)
            rightPane?.id -> rightPane?.let { focusRef(it,ref) }
            else -> {
                if(!savePaneSyncAndCover(activePane)) return
                if(Repo.getActive(id)?.type==EntryType.NOTEBOOK && openRightNotebook(id)) {
                    rightPane?.let { p-> p.canvas.post { focusRef(p,ref) } }
                } else Knowledge.open(this,ref)
            }
        }
    }

    private fun wrongLabel(items: List<PageItem>) =
        if (items.any { it.meta.isNotEmpty() && Study.record(Knowledge.meta(it.meta), Study.Kind.WRONG) != null })
            "编辑错题" else "加入错题本"

    private fun cardLabel(items: List<PageItem>) =
        if (items.any { it.meta.isNotEmpty() && Study.record(Knowledge.meta(it.meta), Study.Kind.REVIEW) != null })
            "编辑复习卡片" else "制作复习卡片"

    private fun editStudySelection(kind: Study.Kind) {
        val pane = activePane
        val sel = pane.canvas.selection ?: return
        val page = pane.notebook.pages.getOrNull(sel.page) ?: return
        val anchor = sel.items.firstOrNull { it.meta.isNotEmpty() && Study.record(Knowledge.meta(it.meta), kind) != null }
            ?: sel.items.firstOrNull { it is ImageItem && Knowledge.meta(it.meta).has("source") } ?: sel.items.first()
        val meta = Knowledge.meta(anchor.meta)
        val initial = (anchor as? TextItem)?.text?.takeIf { kind==Study.Kind.WRONG } ?: page.bookmarkLabel.ifEmpty {
            pane.notebook.title + " · 第 " + (sel.page + 1) + " 页"
        }
        Study.edit(this, meta, kind, initial) { value, practice ->
            val updated = Knowledge.meta(value)
            val record = updated.optJSONObject(kind.key)
            if (record != null && !record.has("origin")) {
                record.put("origin", meta.optJSONObject("source")?.optString("doc")?.ifEmpty { null } ?: pane.id)
            }
            if (record != null && sel.items.size > 1 && Study.record(meta, kind) == null) {
                record.put("members", org.json.JSONArray(sel.items.map { it.uid }))
            }
            if (pane !in currentPanes() || page.items.none { it === anchor } || !page.canEdit(anchor)) {
                toast("选区已改变，请重新选择")
                return@edit
            }
            pane.canvas.setMeta(sel.page, anchor, updated.toString())
            if (record != null && (practice || kind==Study.Kind.WRONG)) {
                if (!currentPanes().all { savePaneSyncAndCover(it) }) return@edit
                Study.practice(this, kind, pane.id, page.id, anchor.uid, practice)
            } else toast(if (record == null) "已移出${kind.label}" else "已保存到${kind.label}")
        }
    }

    private fun selectionMenu(anchor: View) {
        val selection = canvas.selection ?: return
        val item = selection.items.singleOrNull()
        val pane = activePane
        val page = notebook.pages[selection.page]
        val first = selection.items.first()
        val meta = Knowledge.meta(first.meta)
        fun store(key: String, value: org.json.JSONObject?) {
            if (value == null) meta.remove(key) else meta.put(key, value)
            pane.canvas.setMeta(selection.page, first, meta.toString())
        }
        activePopup = anchor.panel {
            val hidden = selCutBtn.visibility == View.GONE || selDuplicateBtn.visibility == View.GONE ||
                (selColorBtn.visibility == View.GONE && selection.items.any { it !is ImageItem })
            if (hidden || item is TextItem || item is ImageItem) {
                section("选中内容")
                if (selCutBtn.visibility == View.GONE) item("剪切", R.drawable.ic_crop) { canvas.cutSelection() }
                if (selDuplicateBtn.visibility == View.GONE) item("再制", R.drawable.ic_copy) { canvas.duplicateSelection() }
                if (selColorBtn.visibility == View.GONE && selection.items.any { it !is ImageItem })
                    item("改色", R.drawable.ic_palette) { showRecolorPopup() }
                if (item is TextItem || item is ImageItem) item("复制到系统剪贴板", R.drawable.ic_clip) {
                    val cm = getSystemService(android.content.ClipboardManager::class.java)
                    when (item) {
                        is TextItem -> cm.setPrimaryClip(android.content.ClipData.newPlainText("墨记", item.text))
                        is ImageItem -> cm.setPrimaryClip(android.content.ClipData.newUri(contentResolver, "墨记",
                            androidx.core.content.FileProvider.getUriForFile(this@EditorActivity,
                                packageName + ".files", File(nbDir, item.fileName))))
                        else -> Unit
                    }
                }
            }
            if (item != null && (meta.has("source") || meta.has("inkLink"))) {
                section("已有来源与关联")
                for (key in listOf("source", "inkLink")) {
                    val ref = meta.optJSONObject(key) ?: continue
                    val label = if (key == "source") "原文" else "关联位置"
                    item("打开$label", R.drawable.ic_link, Repo.getActive(ref.optString("doc"))?.name ?: "已移除") { followRef(ref) }
                    item(if (key == "source") "解除原文关联" else "解除关联", R.drawable.ic_close) { store(key, null) }
                }
            }
            section("学习")
            item(wrongLabel(selection.items), R.drawable.ic_edit_doc) { editStudySelection(Study.Kind.WRONG) }
            item(cardLabel(selection.items), R.drawable.ic_study) { editStudySelection(Study.Kind.REVIEW) }
            section("关联资料")
            item("关联笔记、导图或 Markdown", R.drawable.ic_link) {
                Knowledge.choose(this@EditorActivity) { store("inkLink", it) }
            }
            item("添加到思维导图", R.drawable.ic_map) {
                val title = (item as? TextItem)?.text?.take(64) ?: notebook.title + " · 第 " + (selection.page + 1) + " 页"
                Knowledge.addNode(this@EditorActivity, Knowledge.ref(pane.id, page.id, selection.bounds), title) {
                    store("inkLink", it)
                    toast("已添加节点并关联")
                }
            }
        }
    }

    private fun importImageUri(uri: Uri) {
        val target = activePane
        val destination = ImageDestination(target)
        App.bg {
            var out: File? = null
            var bmp: Bitmap? = null
            try {
                val source = ImageDecoder.createSource(contentResolver, uri)
                bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val factor = minOf(1f, 2048f / maxOf(info.size.width, info.size.height))
                    if (factor < 1f) {
                        decoder.setTargetSize(
                            (info.size.width * factor).toInt().coerceAtLeast(1),
                            (info.size.height * factor).toInt().coerceAtLeast(1),
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                val fname = "img_${newId()}.png"
                val outputFile = File(target.dir, fname)
                out = outputFile
                if (!target.dir.exists() && !target.dir.mkdirs()) throw java.io.IOException("\u65e0\u6cd5\u521b\u5efa\u7b14\u8bb0\u56fe\u7247\u76ee\u5f55")
                FileOutputStream(outputFile).use {
                    if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) throw java.io.IOException("\u56fe\u7247\u5199\u5165\u5931\u8d25")
                }
                val w = bmp.width; val h = bmp.height
                bmp.recycle()
                bmp = null
                App.ui { destination.place(outputFile, w, h) }
            } catch (t: Throwable) {
                bmp?.takeUnless { it.isRecycled }?.recycle()
                out?.delete()
                t.printStackTrace()
                App.ui { if (!isFinishing && !isDestroyed) toast("\u63d2\u5165\u56fe\u7247\u5931\u8d25\uff1a${t.message ?: "\u683c\u5f0f\u4e0d\u652f\u6301"}") }
            }
        }
    }

    private fun sharePdf(allPages: Boolean) {
        val pane = activePane
        val snap = if (allPages) pane.canvas.snapshotPages() else listOfNotNull(pane.canvas.snapshotPage(pane.canvas.currentPageIndex()))
        if (snap.isEmpty()) return
        val title = pane.notebook.title
        val dir = pane.dir
        val pdfFile = pane.notebook.pdfFile?.let { File(dir, it) }?.takeIf { it.exists() }
        toast("正在生成 PDF…")
        App.bg {
            val localPdf = pdfFile?.let { try { PdfPages(it) } catch (_: Exception) { null } }
            try {
                val f = Exporter.exportPdfToFile(this, title, snap, dir, localPdf)
                App.ui { if (!isFinishing && !isDestroyed) Exporter.shareFile(this, f, "application/pdf", "分享 PDF 笔记") }
            } catch (e: Exception) { e.printStackTrace(); App.ui { if (!isFinishing && !isDestroyed) toast("导出 PDF 失败：${e.message}") } }
            finally { localPdf?.close() }
        }
    }

    private fun sharePng(pageIndex: Int) {
        val pane = activePane
        val snap = pane.canvas.snapshotPage(pageIndex) ?: return
        val title = "${pane.notebook.title}_p${pageIndex + 1}"
        val dir = pane.dir
        val pdfFile = pane.notebook.pdfFile?.let { File(dir, it) }?.takeIf { it.exists() }
        toast("正在生成高清 PNG…")
        App.bg {
            val localPdf = pdfFile?.let { try { PdfPages(it) } catch (_: Exception) { null } }
            try {
                val f = Exporter.exportPngToFile(this, title, snap, dir, localPdf)
                App.ui { if (!isFinishing && !isDestroyed) Exporter.shareFile(this, f, "image/png", "分享页面图片") }
            } catch (e: Exception) { e.printStackTrace(); App.ui { if (!isFinishing && !isDestroyed) toast("导出 PNG 失败：${e.message}") } }
            finally { localPdf?.close() }
        }
    }

    private fun savePdfToUri(uri: Uri, allPages: Boolean) {
        val pane = when (exportBookId) {
            null, activePane.id -> activePane
            leftPane.id -> leftPane
            else -> rightPane?.takeIf { it.id==exportBookId } ?: run {
                toast("请重新打开要导出的笔记");return
            }
        }
        val snap = pendingRange?.map { pane.canvas.snapshotPage(it) }?.filterNotNull() ?: if (allPages) pane.canvas.snapshotPages() else listOfNotNull(pane.canvas.snapshotPage(pane.canvas.currentPageIndex()))
        if (snap.isEmpty()) return
        val dir = pane.dir
        val pdfFile = pane.notebook.pdfFile?.let { File(dir, it) }?.takeIf { it.exists() }
        toast("正在保存 PDF…")
        App.bg {
            val localPdf = pdfFile?.let { try { PdfPages(it) } catch (_: Exception) { null } }
            try {
                val out = contentResolver.openOutputStream(uri) ?: throw java.io.IOException("无法写入目标文件")
                out.use { Exporter.exportPdf(snap, dir, localPdf, it) }
                App.ui { if (!isFinishing && !isDestroyed) toast("PDF 已保存") }
            } catch (e: Exception) { e.printStackTrace(); App.ui { if (!isFinishing && !isDestroyed) toast("保存 PDF 失败") } }
            finally { localPdf?.close() }
        }
    }

    private fun savePngToUri(uri: Uri, pageIndex: Int) {
        val pane = activePane
        val snap = pane.canvas.snapshotPage(pageIndex) ?: return
        val dir = pane.dir
        val pdfFile = pane.notebook.pdfFile?.let { File(dir, it) }?.takeIf { it.exists() }
        toast("正在保存 PNG…")
        App.bg {
            val localPdf = pdfFile?.let { try { PdfPages(it) } catch (_: Exception) { null } }
            try {
                val bmp = Exporter.renderPageBitmap(snap, dir, localPdf, 1800)
                try {
                    val out = contentResolver.openOutputStream(uri) ?: throw java.io.IOException("无法写入目标文件")
                    out.use { Exporter.writePng(bmp, it) }
                } finally { bmp.recycle() }
                App.ui { if (!isFinishing && !isDestroyed) toast("PNG 图片已保存") }
            } catch (e: Exception) { e.printStackTrace(); App.ui { if (!isFinishing && !isDestroyed) toast("保存 PNG 失败") } }
            finally { localPdf?.close() }
        }
    }

    // ========================================================================= Save & Prefs

    private fun scheduleSave() {
        if (LanSync.paired && autoSync) {
            if (topBar.syncState != "待同步") topBar.syncState = "待同步"
            scheduleLive(1750)
        }
        // Normal pauses save promptly. Continuous handwriting must not push
        // the pending save back indefinitely, even across two active panes.
        val now = android.os.SystemClock.uptimeMillis()
        if (saveBy == 0L) saveBy = now + 12_000L
        App.main.removeCallbacks(autoSaveRunnable)
        App.main.postAtTime(autoSaveRunnable, minOf(now + 1200L, saveBy))
    }

    private fun snapshotNotebook(pane: DocPane): Notebook {
        val pages = ArrayList(pane.canvas.snapshotPages())
        return Notebook(pane.notebook.id, pane.notebook.title, pages, pane.notebook.pdfFile, pane.notebook.lastPage, pane.notebook.layoutMode)
    }

    private fun savePaneAsync(pane: DocPane) {
        if (!pane.dirty || pane.isReadOnlyRef || pane.id in deletedDraftIds) return
        if (pane.pendingSaveSeq != null) {
            scheduleSave()
            return
        }
        pane.dirty = false
        val snap = snapshotNotebook(pane)
        val seq = Repo.nextSaveSeq(snap.id)
        pane.pendingSaveSeq = seq
        App.saveBg {
            val saved = try {
                Repo.saveNotebookBytesOrdered(snap.id, NotebookSerializer.write(snap), seq, requireActiveEntry = true)
                    .also { if (it) Repo.touch(snap.id) }
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
            App.ui {
                if (pane.pendingSaveSeq == seq) {
                    pane.pendingSaveSeq = null
                    if (saved) {
                        pane.savedPage = snap.lastPage
                        pane.coverPending = true
                    } else {
                        pane.dirty = true
                        if (!isFinishing && !isDestroyed) toast("自动保存失败，请重试")
                    }
                }
            }
        }
    }

    private fun savePaneSyncAndCover(pane: DocPane): Boolean {
        if (pane.isReadOnlyRef || pane.id in deletedDraftIds) return true
        if (pane.loadedGeneration != Repo.bookGeneration(pane.id)) return !pane.dirty && pane.pendingSaveSeq == null
        val wasDirty = pane.dirty || pane.pendingSaveSeq != null
        if (!wasDirty && pane.savedPage == pane.notebook.lastPage) {
            // Opening search, study, split or an export dialog must not
            // serialize an unchanged notebook or invalidate live sync.
            if (pane.coverPending) pane.canvas.snapshotPage(0)?.let { updateCover(pane, it) }
            return true
        }
        val snap = snapshotNotebook(pane)
        pane.pendingSaveSeq = null
        val seq = Repo.nextSaveSeq(snap.id)
        try {
            val bytes = NotebookSerializer.write(snap)
            check(Repo.saveNotebookBytesOrdered(snap.id, bytes, seq, requireActiveEntry = true)) { "文档已移除或已有更新" }
            if (wasDirty) Repo.touch(snap.id)
            pane.savedPage = snap.lastPage
            pane.dirty = false
        } catch (e: Exception) {
            e.printStackTrace()
            pane.dirty = true
            toast("保存失败：${e.message}")
            return false
        }
        if (wasDirty || pane.coverPending) snap.pages.firstOrNull()?.let { updateCover(pane, it) }
        return true
    }

    private fun updateCover(pane: DocPane, first: Page) {
        pane.coverPending = false
        val id = pane.id
        val dir = pane.dir
        val pdf = pane.notebook.pdfFile?.let { File(dir, it) }
        App.bg { if (Repo.get(id) != null) Exporter.saveCover(id, first, dir, pdf) }
    }

    private fun loadToolPrefs() {
        val ts = defaultToolState
        for (k in 0..3) {
            ts.activeColorSlot[k] = Prefs.getInt("cSlot_$k", ts.activeColorSlot[k]).coerceIn(0, 7)
            ts.activeWidthSlot[k] = Prefs.getInt("w5Slot_$k", ts.activeWidthSlot[k]).coerceIn(0, WIDTH_SLOT_COUNT - 1)
            for (i in 0..7) ts.colorSlots[k][i] = Prefs.getInt("c_${k}_$i", ts.colorSlots[k][i])
            for (i in 0 until WIDTH_SLOT_COUNT) ts.widthSlots[k][i] = Prefs.getFloat("w5_${k}_$i", ts.widthSlots[k][i])
        }
        ts.eraserPartial = Prefs.getInt("eraserPartial", 1) == 1
        ts.eraserSizeDp = Prefs.getFloat("eraserSize", 20f)
        ts.textSize = Prefs.getFloat("textSize", 18f)
        ts.textColor = Prefs.getInt("textColor", 0xFF1F2430.toInt())
        ts.tapeColor = Prefs.getInt("tapeColor", 0xFFF59E0B.toInt())
        ts.tapeThickness = Prefs.getFloat("tapeWidth", 18f)
        ts.laserColor = Prefs.getInt("laserColor", 0xFFEF4444.toInt())
    }

    private fun saveToolPrefs() {
        val ts = curTools
        defaultToolState.copyFrom(ts)
        Prefs.editTools {
            for (k in 0..3) {
                putInt("cSlot_$k", ts.activeColorSlot[k]); putInt("w5Slot_$k", ts.activeWidthSlot[k])
                for (i in 0..7) putInt("c_${k}_$i", ts.colorSlots[k][i])
                for (i in 0 until WIDTH_SLOT_COUNT) putFloat("w5_${k}_$i", ts.widthSlots[k][i])
            }
            putInt("eraserPartial", if (ts.eraserPartial) 1 else 0); putFloat("eraserSize", ts.eraserSizeDp)
            putFloat("textSize", ts.textSize); putInt("textColor", ts.textColor)
            putInt("tapeColor", ts.tapeColor); putFloat("tapeWidth", ts.tapeThickness); putInt("laserColor", ts.laserColor)
        }
    }

    private fun applyToolStateToCanvas(cv: InkCanvasView, ts: PaneToolState) {
        cv.tool = ts.tool
        for (k in 0..3) { cv.strokeColor[k] = ts.colorSlots[k][ts.activeColorSlot[k]]; cv.strokeWidth[k] = ts.widthSlots[k][ts.activeWidthSlot[k]] }
        cv.eraserPartial = ts.eraserPartial; cv.eraserSizeDp = ts.eraserSizeDp
        cv.textSize = ts.textSize; cv.textColor = ts.textColor
        cv.tapeColor = ts.tapeColor; cv.tapeThickness = ts.tapeThickness; cv.laserColor = ts.laserColor
    }

    private fun applyActiveToolChange() {
        if (!::activePane.isInitialized) return
        applyToolStateToCanvas(activePane.canvas, activePane.toolState)
        if (!Prefs.splitIndependentTools) syncToolToOtherPane(activePane)
    }

    private fun syncToolToOtherPane(source: DocPane) {
        val other = if (source === leftPane) rightPane else leftPane
        if (other != null && !other.isReadOnlyRef) {
            other.toolState.copyFrom(source.toolState)
            applyToolStateToCanvas(other.canvas, other.toolState)
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
