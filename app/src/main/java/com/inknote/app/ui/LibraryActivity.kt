package com.inknote.app.ui

import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.inknote.app.App
import com.inknote.app.Prefs
import com.inknote.app.R
import com.inknote.app.data.Exporter
import com.inknote.app.data.XMindParser
import com.inknote.app.data.OfficeImporter
import com.inknote.app.data.Repo
import com.inknote.app.data.LanSync
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.inknote.app.model.*
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.text.TextContentRenderer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Future

private object ShelfMarkdown {
    private val extensions = listOf(TablesExtension.create())
    private val parser = Parser.builder().extensions(extensions).build()
    private val renderer = TextContentRenderer.builder().extensions(extensions).build()

    fun preview(source: String): String = renderer.render(parser.parse(source))
        .lineSequence().map { it.trim() }.filter { it.isNotEmpty() && it != "***" }
        .take(8).joinToString("\n").take(1024)
}

class LibraryActivity : AppearanceActivity() {

    private enum class NavTab(val label: String) {
        ALL("全部文档"),
        RECENT("最近编辑"),
        STARRED("星标收藏"),
        PDF("文档批注"),
        XMIND("思维导图"),
        MARKDOWN("Markdown"),
        TRASH("回收站"),
    }

    private enum class SortBy(val label: String) {
        MODIFIED("最近修改"),
        NAME("按名称"),
        TYPE("按类型"),
        SIZE("按大小"),
    }

    private enum class ShelfUpdate { SELECTION, SIZE }

    private var activeTab = NavTab.ALL
    private var currentFolderId: String? = null
    private var locatedId: String? = null
    private val clearLocation = Runnable {
        val index = currentVisibleItems.indexOfFirst { it.id == locatedId }
        locatedId = null
        if (index >= 0) adapter.notifyItemChanged(index)
    }
    private var searchQuery: String = ""
    private var sortBy: SortBy = SortBy.MODIFIED
    private var isListMode: Boolean = false
    private var selectMode: Boolean = false
    private val selectedIds = LinkedHashSet<String>()
    private var currentVisibleItems: List<LibEntry> = emptyList()
    private val sizeCache = HashMap<String, Long>()
    @Volatile private var sizeLoadGen = 0
    private val mdSnippetCache = LruCache<String, String>(128)
    private val pendingSnippets = HashMap<String, TextView>()
    private val pendingCovers = HashMap<ImageView, Future<*>>()

    private lateinit var sidebar: ScrollView
    private lateinit var sidebarDivider: View
    private val navViews = LinkedHashMap<NavTab, Pair<LinearLayout, TextView>>()
    private lateinit var sidebarFolderList: LinearLayout

    private lateinit var narrowNavBtn: ImageButton
    private lateinit var backBtn: ImageButton
    private lateinit var breadcrumbBox: LinearLayout
    private lateinit var searchEt: EditText
    private lateinit var clearSearchBtn: ImageButton
    private lateinit var actions: ShelfActions
    private lateinit var batchBar: LinearLayout
    private lateinit var batchSelectAllBtn: TextView
    private lateinit var batchCountTv: TextView
    private lateinit var batchMoveBtn: TextView
    private lateinit var batchStarBtn: TextView
    private lateinit var batchDeleteBtn: TextView
    private lateinit var batchRestoreBtn: TextView
    private lateinit var batchPermDeleteBtn: TextView
    private lateinit var trashBanner: LinearLayout
    private lateinit var trashEmptyBtn: TextView
    private lateinit var rv: RecyclerView
    private lateinit var emptyBox: LinearLayout
    private lateinit var emptyTitle: TextView
    private lateinit var emptySub: TextView
    private lateinit var gridLayoutManager: GridLayoutManager
    private lateinit var adapter: ShelfAdapter

    private val coverCache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    private val dateFmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    private val fullDateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    private val pickDoc = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        importDocuments(uris)
    }

    private val pickMd = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        importDocuments(uris, markdownOnly = true)
    }

    private val exportBackupDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) runExportBackupZip(uri)
    }

    private val importBackupDoc = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) confirmImportBackupZip(uri)
    }
    private val backupTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        incrementalBackup().selectTree(uri)
    }
    private fun incrementalBackup(): BackupPanel = BackupPanel(this, { backupTree.launch(null) }, ::refreshShelf)

    private var incomingIntentHandled = false
    private val openNotebook = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.data?.getBooleanExtra(EditorActivity.EXTRA_RETURN_TO_WRONG_BOOKS,false)==true)
            Study.show(this,Study.Kind.WRONG)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        incomingIntentHandled = savedInstanceState?.getBoolean("incomingIntentHandled", false) ?: false
        isListMode = Prefs.getInt("shelfListMode", 0) == 1
        seedSampleIfFirstLaunch()
        buildUi()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (selectMode) { cancelSelection(); return }
                if (searchQuery.isNotEmpty()) { searchEt.setText(""); return }
                val cur = currentFolderId
                if (cur != null) {
                    currentFolderId = Repo.get(cur)?.parentId
                    refreshShelf()
                } else if (activeTab != NavTab.ALL) {
                    activeTab = NavTab.ALL
                    refreshShelf()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
        if (!incomingIntentHandled) handleIncomingIntent(intent)
        savedInstanceState?.getString("studyHome")?.let { name ->
            Study.Kind.entries.find { it.name==name }?.let { Study.show(this,it) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("incomingIntentHandled", incomingIntentHandled)
        studyHome?.takeIf { it.isShowing }?.let { outState.putString("studyHome",it.kind.name) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingIntentHandled = false
        handleIncomingIntent(intent)
    }

    @Volatile private var onShelf=false
    private val pairScan=registerForActivityResult(ScanContract()) { result ->
        result.contents?.let { code ->
            AlertDialog.Builder(this).setTitle("与这台电脑同步？")
                .setMessage("只扫描你自己电脑上墨记显示的配对码。配对后，两端会交换整份书架，包括回收站。")
                .setPositiveButton("配对并同步") { _,_-> syncNow(code,true) }.setNegativeButton("取消",null).show()
        }
    }
    private val backgroundSync=object : Runnable {
        override fun run() {
            if(onShelf && LanSync.paired) syncNow(null,false)
            if(onShelf) App.main.postDelayed(this,60000)
        }
    }
    private fun syncNow(code:String?, manual:Boolean) {
        if(manual) Toast.makeText(this,"正在连接电脑…",Toast.LENGTH_SHORT).show()
        LanSync.start(code,{onShelf && hasWindowFocus()}) { ok,msg ->
            if(onShelf) {
                if(ok) {
                    clearCovers(); mdSnippetCache.evictAll(); sizeCache.clear()
                    refreshShelf()
                }
                if(manual || msg.contains("冲突")) Toast.makeText(this,msg,Toast.LENGTH_LONG).show()
            }
        }
    }
    private fun showLan() {
        val paired=LanSync.paired
        val dlg=AlertDialog.Builder(this).setTitle("电脑同步 · 同一局域网")
            .setMessage(if(paired) LanSync.status+"\n书架和笔记编辑器都支持自动同步。在编辑器工具栏中可暂停或手动同步。" else "打开电脑端墨记的设备同步，扫描电脑显示的二维码。两台设备都可以离线编辑。")
            .setPositiveButton(if(paired) "立即同步" else "扫描配对码") { _,_->
                if(paired) syncNow(null,true) else pairScan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setOrientationLocked(false).setBeepEnabled(false).setPrompt("扫描墨记电脑端二维码"))
            }.setNegativeButton("返回",null)
        if(paired) dlg.setNeutralButton("解除配对"){_,_->LanSync.forget()}
        dlg.show()
    }
    override fun onPause() {
        onShelf=false
        App.main.removeCallbacks(backgroundSync)
        super.onPause()
    }
    override fun onResume() {
        onShelf=true
        App.main.removeCallbacks(backgroundSync)
        App.main.postDelayed(backgroundSync,2200)

        super.onResume()
        clearCovers()
        mdSnippetCache.evictAll()
        sizeCache.clear()
        if (currentFolderId != null && Repo.getActive(currentFolderId) == null) currentFolderId = null
        refreshShelf()
    }

    private fun clearCovers() {
        for ((image, task) in pendingCovers) {
            image.tag = null
            task.cancel(false)
        }
        pendingCovers.clear()
        coverCache.evictAll()
    }

    override fun onDestroy() {
        clearCovers()
        mdSnippetCache.evictAll()
        pendingSnippets.clear()
        sizeLoadGen++
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateResponsiveLayout()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            else -> null
        }
        if (uri != null) {
            incomingIntentHandled = true
            setIntent(Intent())
            importDocuments(listOf(uri))
        }
    }

    private fun seedSampleIfFirstLaunch() {
        if (Prefs.getInt("seeded", 0) != 0) return
        Prefs.putInt("seeded", 1)
        if (Repo.all().isNotEmpty()) return

        val paper = defaultPaper(false)
        val nb = Repo.createNotebook("快速笔记", null, Repo.COVER_COLORS[0], paper.template, paper.background,
            Page.A4_W, Page.A4_H, paperStyle = paper.style)
        Repo.loadNotebook(nb.id)?.let { loaded ->
            if (loaded.pages.isNotEmpty()) {
                App.bg {
                    Exporter.saveCover(nb.id, loaded.pages[0], Repo.notebookDir(nb.id), null)
                    App.ui { if (!isFinishing && !isDestroyed) { clearCovers(); refreshShelf() } }
                }
            }
        }
        val appName = getString(R.string.app_name)
        val guide = Repo.createMarkdown(
            "$appName 使用指南",
            null,
            """
            # 欢迎使用 $appName

            **$appName** 支持平板手写、PDF 留白批注、记忆胶带与 Markdown 阅读。

            ---

            ## 核心亮点

            | 功能 | 说明 |
            | --- | --- |
            | **七种笔具** | 用毛笔写出笔锋、斜头笔写标题、虚线笔画辅助线。点调色盘临时换笔，点「管理笔具」固定常用笔或调整顺序 |
            | **压感与笔触** | 再点一次当前笔具进入设置，可调整防抖和粗细。长按错题解析或复习页的「手写」可换笔 |
            | **PDF 侧边扩展留白** | 打开 PDF 点击**「页面 → 扩展页边留白」**，一键扩展右侧/双侧/底部笔记区并可配横线方格 |
            | **记忆遮挡胶带** | 拖拽遮住公式或答案，复习时单指轻点即可半透明展开查看 |
            | **涂抹自动擦除** | 写错后直接用笔快速来回涂画，自动擦除下方笔迹无需切橡皮 |
            | **激光笔演示** | 红色/蓝色光束轨迹自动淡出，适合讲题或投屏演示 |
            | **套索移动缩放旋转** | 圈选仅显示干净虚线轨迹，选中后可拖动、角点缩放、顶部圆点旋转、改色 |
            | **防误触与手势** | 默认「仅笔书写」，双指轻点撤销、三指轻点重做，画完停顿自动规整图形 |
            | **页面总览** | 点右下角页码打开总览，输入页码或滑动选页，点「跳转」打开目标页。长按页码可快速跳转 |
            | **书签大纲** | 在页面总览中点缩略图下方的「⋮」添加书签，切换到书签大纲查看重点页 |
            | **Markdown 一体化** | 支持目录、搜索、护眼背景、分屏编辑，以及**一键转为可手写批注笔记本** |

            ## 快速上手

            - [x] 在书架顶部直接点击 **新建笔记** 或 **导入** 开始记录
            - [x] 在 PDF 页面点击**页面 → 扩展页边留白**，把教材右侧扩出横线/方格笔记栏
            - [x] 笔栏显示前三档粗细。点调色盘可选全部五档，再点已选中的粗细可微调
            - [ ] 点击右上角 **文件 → 转为可手写批注的笔记本**，体验把 Markdown 变成手写笔记！

            > 提示：点击书架卡片右上角的星星图标可将重要笔记加入左侧「星标收藏」。
            """.trimIndent(),
        )
        Repo.toggleStar(guide.id)
    }


    private fun isWideScreen(): Boolean {
        val dm = resources.displayMetrics
        return dm.widthPixels / dm.density >= 620f && Themes.current?.side != 2
    }

    private fun calcSpans(width: Int): Int {
        if (isListMode) return 1
        val dp = width / resources.displayMetrics.density
        return Themes.current?.gridColumns(dp) ?: (dp / 151f).toInt().coerceIn(2, 6)
    }

    private fun updateResponsiveLayout() {
        val wide = isWideScreen()
        sidebar.visibility = if (wide) View.VISIBLE else View.GONE
        sidebarDivider.visibility = if (wide && Themes.current == null) View.VISIBLE else View.GONE
        narrowNavBtn.visibility = if (wide) View.GONE else View.VISIBLE
    }

    @Suppress("DEPRECATION")
    override fun systemBars() {
        super.systemBars()
        val scene = Themes.current != null
        WindowCompat.setDecorFitsSystemWindows(window, !scene)
        if (scene) window.statusBarColor = Color.TRANSPARENT
        window.isStatusBarContrastEnforced = !scene
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars =
            !scene && resources.getBoolean(R.bool.light_bars)
    }

    private var shelfTheme = Themes.current
    private fun buildUi() {
        shelfTheme = Themes.current
        val theme = shelfTheme
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(UiKit.color(this@LibraryActivity, R.color.bar))
        }

        sidebar = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@LibraryActivity, 218f), ViewGroup.LayoutParams.MATCH_PARENT)
            isFillViewport = true
            setBackgroundColor(UiKit.color(context, R.color.sidebar))
        }
        val navigation = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.color(this@LibraryActivity, R.color.sidebar))
            layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@LibraryActivity, 218f), ViewGroup.LayoutParams.MATCH_PARENT)
            setPadding(UiKit.dp(this@LibraryActivity, 12f), UiKit.dp(this@LibraryActivity, 14f), UiKit.dp(this@LibraryActivity, 12f), UiKit.dp(this@LibraryActivity, 12f))
        }

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiKit.dp(this@LibraryActivity, 6f), UiKit.dp(this@LibraryActivity, 4f), UiKit.dp(this@LibraryActivity, 6f), UiKit.dp(this@LibraryActivity, 16f))
        }
        val logoBadge = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@LibraryActivity, 36f), UiKit.dp(this@LibraryActivity, 36f)).apply {
                marginEnd = UiKit.dp(this@LibraryActivity, 10f)
            }
            setImageResource(R.mipmap.ic_launcher)
            studioIcon("logo")
        }
        brandRow.addView(logoBadge)
        brandRow.addView(TextView(this).apply {
            setText(R.string.app_name)
            theme?.let { typeface = it.typeface }
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(12, 18, 1, TypedValue.COMPLEX_UNIT_SP)
            setTextColor(UiKit.color(this@LibraryActivity, R.color.icon))
            paint.isFakeBoldText = true
        }, LinearLayout.LayoutParams(0, UiKit.dp(this, 36f), 1f))
        navigation.addView(brandRow)

        fun addNavItem(tab: NavTab, iconRes: Int) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(UiKit.dp(this@LibraryActivity, 10f), UiKit.dp(this@LibraryActivity, 9f), UiKit.dp(this@LibraryActivity, 10f), UiKit.dp(this@LibraryActivity, 9f))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiKit.dp(this@LibraryActivity, 3f)
                }
                setOnClickListener {
                    if (selectMode) exitSelectMode(refresh = false)
                    activeTab = tab
                    currentFolderId = null
                    if (searchQuery.isNotEmpty()) searchEt.setText("") else refreshShelf()
                }
            }
            val iv = ImageView(this).apply {
                setImageResource(iconRes)
                when (tab) {
                    NavTab.ALL -> studioIcon("all")
                    NavTab.RECENT -> studioIcon("recent")
                    NavTab.STARRED -> studioIcon("star")
                    else -> Unit
                }
                layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@LibraryActivity, 19f), UiKit.dp(this@LibraryActivity, 19f)).apply {
                    marginEnd = UiKit.dp(this@LibraryActivity, 10f)
                }
            }
            val tv = TextView(this).apply {
                text = tab.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val countTv = TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(UiKit.color(this@LibraryActivity, R.color.icon_dim))
            }
            row.addView(iv); row.addView(tv); row.addView(countTv)
            row.tag = iv to tv
            navViews[tab] = row to countTv
            navigation.addView(row)
        }
        fun heading(text: String) {
            navigation.addView(TextView(this).apply {
                this.text = text
                textSize = 12f
                setTextColor(UiKit.color(context, R.color.icon_dim))
                setPadding(UiKit.dp(context, 10f), UiKit.dp(context, 10f), 0, UiKit.dp(context, 5f))
                isAccessibilityHeading = true
            })
        }
        fun addSidebarAction(iconRes: Int, label: String, onClick: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(UiKit.dp(this@LibraryActivity, 10f), UiKit.dp(this@LibraryActivity, 8.5f), UiKit.dp(this@LibraryActivity, 10f), UiKit.dp(this@LibraryActivity, 8.5f))
                background = UiKit.rippleRound(this@LibraryActivity, Color.TRANSPARENT, 10f)
                setOnClickListener { onClick() }
            }
            row.addView(ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(UiKit.color(this@LibraryActivity, R.color.icon_dim))
                if (iconRes == R.drawable.ic_settings) studioIcon("settings")
                layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@LibraryActivity, 18f), UiKit.dp(this@LibraryActivity, 18f)).apply {
                    marginEnd = UiKit.dp(this@LibraryActivity, 10f)
                }
            })
            row.addView(TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(UiKit.color(this@LibraryActivity, R.color.icon))
            })
            navigation.addView(row)
        }
        addNavItem(NavTab.ALL, R.drawable.ic_all_docs)
        addNavItem(NavTab.RECENT, R.drawable.ic_clock)
        addNavItem(NavTab.STARRED, R.drawable.ic_star_filled)
        heading("学习")
        addSidebarAction(R.drawable.ic_note_wrong, "错题本") { Study.show(this,Study.Kind.WRONG) }
        addSidebarAction(R.drawable.ic_note_cards, "复习卡片") { Study.show(this,Study.Kind.REVIEW) }
        heading("文档类型")
        addNavItem(NavTab.PDF, R.drawable.ic_pdf)
        addNavItem(NavTab.XMIND, R.drawable.ic_map)
        addNavItem(NavTab.MARKDOWN, R.drawable.ic_doc)

        val folderHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiKit.dp(this@LibraryActivity, 8f), UiKit.dp(this@LibraryActivity, 16f), UiKit.dp(this@LibraryActivity, 2f), UiKit.dp(this@LibraryActivity, 6f))
        }
        folderHeader.addView(TextView(this).apply {
            text = "文件夹"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(UiKit.color(this@LibraryActivity, R.color.icon_dim))
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        folderHeader.addView(UiKit.iconBtn(this, R.drawable.ic_add, "新建文件夹", sizeDp = 28f, padDp = 5f) {
            showCreateFolderDialog()
        })
        navigation.addView(folderHeader)

        sidebarFolderList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        navigation.addView(sidebarFolderList)
        navigation.addView(Space(this), LinearLayout.LayoutParams(1, 0, 1f))

        navigation.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@LibraryActivity, 1f)).apply {
                bottomMargin = UiKit.dp(this@LibraryActivity, 6f)
            }
            setBackgroundColor(UiKit.color(this@LibraryActivity, R.color.bar_line))
        })
        addNavItem(NavTab.TRASH, R.drawable.ic_delete)
        addSidebarAction(R.drawable.ic_sync, "电脑同步") { showLan() }
        addSidebarAction(R.drawable.ic_save, "存储与备份") { showStorageAndBackupDialog() }
        addSidebarAction(R.drawable.ic_settings, "设置") { showPreferences() }

        sidebar.addView(navigation, -1, -2)
        outer.addView(sidebar)
        sidebarDivider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@LibraryActivity, 1f), ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(UiKit.color(this@LibraryActivity, R.color.bar_line))
        }
        outer.addView(sidebarDivider)

        val mainPane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.color(this@LibraryActivity, R.color.desk))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(UiKit.color(this@LibraryActivity, R.color.bar))
            setPadding(UiKit.dp(this@LibraryActivity, 16f), UiKit.dp(this@LibraryActivity, 10f), UiKit.dp(this@LibraryActivity, 16f), UiKit.dp(this@LibraryActivity, 10f))
        }
        narrowNavBtn = UiKit.iconBtn(this, R.drawable.ic_list, "分类与设置", sizeDp = 36f, padDp = 6f) {
            showNarrowNavDialog()
        }.apply { visibility = View.GONE }
        topBar.addView(narrowNavBtn)
        backBtn = UiKit.iconBtn(this, R.drawable.ic_back, "返回上级") {
            currentFolderId = Repo.get(currentFolderId)?.parentId
            refreshShelf()
        }.apply { visibility = View.GONE }
        topBar.addView(backBtn)

        val breadScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        breadcrumbBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        breadScroll.addView(breadcrumbBox)
        topBar.addView(breadScroll)

        val searchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.roundBg(UiKit.color(this@LibraryActivity, R.color.desk), UiKit.dpF(this@LibraryActivity, 20f))
            setPadding(UiKit.dp(this@LibraryActivity, 12f), 0, UiKit.dp(this@LibraryActivity, 4f), 0)
            layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@LibraryActivity, 188f), UiKit.dp(this@LibraryActivity, 40f)).apply {
                marginEnd = UiKit.dp(this@LibraryActivity, 8f)
            }
        }
        searchBox.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@LibraryActivity, 17f), UiKit.dp(this@LibraryActivity, 17f)).apply {
                marginEnd = UiKit.dp(this@LibraryActivity, 6f)
            }
            alpha = 0.55f
        })
        searchEt = EditText(this).apply {
            hint = "搜索书架"
            isSingleLine = true
            background = null
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(UiKit.color(this@LibraryActivity, R.color.icon))
            setHintTextColor(UiKit.color(this@LibraryActivity, R.color.icon_dim))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val next = s?.toString()?.trim() ?: ""
                    if (next == searchQuery) return
                    val filtering = searchQuery.isNotEmpty() && next.isNotEmpty()
                    searchQuery = next
                    clearSearchBtn.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                    if (filtering && searchGeneration == Repo.libraryGeneration.get()) {
                        searchTitle?.text = "搜索「$searchQuery」"
                        showEntries(Repo.search(searchQuery), refining = true)
                    } else refreshShelf()
                }
            })
        }
        clearSearchBtn = UiKit.iconBtn(this, R.drawable.ic_close, "清除", sizeDp = 28f, padDp = 5f) {
            searchEt.setText("")
        }.apply { visibility = View.GONE }
        searchBox.addView(searchEt); searchBox.addView(clearSearchBtn)
        searchBox.addView(command("全文") { ContentSearch.dialog(this, searchQuery) }.apply {
            textSize = 12f
            setTextColor(UiKit.color(context, R.color.brand))
        })
        searchEt.setOnEditorActionListener { _,_,_-> ContentSearch.dialog(this,searchQuery);true }
        topBar.addView(searchBox)

        actions = ShelfActions(this, notebook = ::showCreateNotebookDialog, folder = { showCreateFolderDialog() },
            map = ::showCreateXMindDialog, markdown = ::showCreateMarkdownDialog, importFiles = ::showImportDocDialog,
            sort = ::showSortMenu, changeView = {
                isListMode = !isListMode
                Prefs.putInt("shelfListMode", if (isListMode) 1 else 0)
                refreshShelf()
            }, select = { enterSelectMode(null) })
        mainPane.addView(shelfHeader(this, topBar, searchBox, actions).apply {
            if (theme == null) setBackgroundColor(Palette.current[R.color.bar])
        })

        mainPane.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@LibraryActivity, 1f))
            setBackgroundColor(UiKit.color(this@LibraryActivity, R.color.bar_line))
        })

        batchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(UiKit.color(this@LibraryActivity, R.color.tool_sel))
            setPadding(UiKit.dp(this@LibraryActivity, 16f), UiKit.dp(this@LibraryActivity, 8f), UiKit.dp(this@LibraryActivity, 16f), UiKit.dp(this@LibraryActivity, 8f))
            visibility = View.GONE
        }
        fun batchActionBtn(label: String, color: Int, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(color)
            paint.isFakeBoldText = true
            setPadding(UiKit.dp(this@LibraryActivity, 12f), UiKit.dp(this@LibraryActivity, 6f), UiKit.dp(this@LibraryActivity, 12f), UiKit.dp(this@LibraryActivity, 6f))
            background = UiKit.rippleRound(this@LibraryActivity, Color.TRANSPARENT, 16f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = UiKit.dp(this@LibraryActivity, 8f)
            }
            setOnClickListener { onClick() }
        }
        batchSelectAllBtn = batchActionBtn("全选", UiKit.color(this, R.color.brand)) {
            if (selectedIds.size == currentVisibleItems.size && currentVisibleItems.isNotEmpty()) {
                selectedIds.clear()
            } else {
                selectedIds.clear()
                currentVisibleItems.forEach { selectedIds.add(it.id) }
            }
            updateBatchBarUi()
            adapter.notifyItemRangeChanged(0, adapter.itemCount, ShelfUpdate.SELECTION)
        }.apply { (layoutParams as LinearLayout.LayoutParams).marginStart = 0 }
        batchCountTv = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(UiKit.color(this@LibraryActivity, R.color.icon))
            paint.isFakeBoldText = true
            setPadding(UiKit.dp(this@LibraryActivity, 12f), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(-2, -2, 1f)
        }
        batchMoveBtn = batchActionBtn("移动到…", UiKit.color(this, R.color.icon)) {
            if (selectedIds.isNotEmpty()) promptMoveMany(selectedIds.toList())
        }
        batchStarBtn = batchActionBtn("星标", 0xFFD97706.toInt()) {
            if (selectedIds.isNotEmpty()) {
                val anyUnstarred = selectedIds.any { Repo.get(it)?.starred == false }
                Repo.setStarred(selectedIds.toList(), anyUnstarred)
                Toast.makeText(this, if (anyUnstarred) "已加入星标收藏" else "已取消星标", Toast.LENGTH_SHORT).show()
                exitSelectMode()
            }
        }
        batchDeleteBtn = batchActionBtn("移入回收站", 0xFFDC2626.toInt()) {
            if (selectedIds.isNotEmpty()) moveEntriesToTrash(selectedIds.toList())
        }
        batchRestoreBtn = batchActionBtn("恢复", UiKit.color(this, R.color.brand)) {
            if (selectedIds.isNotEmpty()) {
                val cnt = selectedIds.size
                Repo.restoreFromTrash(selectedIds.toList())
                Toast.makeText(this, "已恢复 $cnt 个项目到书架", Toast.LENGTH_SHORT).show()
                exitSelectMode()
            }
        }
        batchPermDeleteBtn = batchActionBtn("彻底删除", 0xFFDC2626.toInt()) {
            if (selectedIds.isNotEmpty()) confirmPermanentDelete(selectedIds.toList())
        }
        val batchDoneBtn = batchActionBtn("完成", UiKit.color(this, R.color.brand)) { cancelSelection() }.apply {
            background = UiKit.rippleRound(context, UiKit.color(context, R.color.bar), 12f)
            minHeight = UiKit.dp(context, 36f)
        }
        val batchTools = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(batchSelectAllBtn)
            addView(batchCountTv)
            addView(batchMoveBtn)
            addView(batchStarBtn)
            addView(batchDeleteBtn)
            addView(batchRestoreBtn)
            addView(batchPermDeleteBtn)
        }
        batchBar.addView(HorizontalScrollView(this).apply {
            isFillViewport = true
            addView(batchTools)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        batchBar.addView(batchDoneBtn)
        mainPane.addView(batchBar)

        val night = UiKit.isNightMode(this)
        trashBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(if (night) 0xFF2E1A1D.toInt() else 0xFFFEF2F2.toInt())
            setPadding(UiKit.dp(this@LibraryActivity, 18f), UiKit.dp(this@LibraryActivity, 10f), UiKit.dp(this@LibraryActivity, 16f), UiKit.dp(this@LibraryActivity, 10f))
            visibility = View.GONE
        }
        trashBanner.addView(TextView(this).apply {
            text = "回收站中的文件可点击恢复，彻底删除后将永久释放空间"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(if (night) 0xFFFCA5A5.toInt() else 0xFF991B1B.toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        trashEmptyBtn = UiKit.pillText(this, "清空回收站") { confirmEmptyTrash() }.apply {
            elevation = 0f
            setTextColor(if (night) 0xFFFCA5A5.toInt() else 0xFFDC2626.toInt())
            background = UiKit.rippleRound(
                this@LibraryActivity,
                UiKit.color(this@LibraryActivity, R.color.bar),
                14f,
                if (night) 0xFF7F1D1D.toInt() else 0xFFFCA5A5.toInt(),
                1f,
            )
        }
        trashBanner.addView(trashEmptyBtn)
        mainPane.addView(trashBanner)

        val body = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        gridLayoutManager = GridLayoutManager(this, 1)
        rv = object : RecyclerView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val spans = calcSpans(MeasureSpec.getSize(widthMeasureSpec))
                if (gridLayoutManager.spanCount != spans) gridLayoutManager.spanCount = spans
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                topMargin = UiKit.dp(this@LibraryActivity, 10f)
            }
            layoutManager = gridLayoutManager
            setPadding(UiKit.dp(this@LibraryActivity, 12f), 0, UiKit.dp(this@LibraryActivity, 12f), 0)
        }
        adapter = ShelfAdapter()
        rv.adapter = adapter

        emptyBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }
        emptyBox.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_doc)
            imageTintList = ColorStateList.valueOf(UiKit.color(this@LibraryActivity, R.color.bar_line))
            layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@LibraryActivity, 54f), UiKit.dp(this@LibraryActivity, 54f))
        })
        emptyTitle = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(UiKit.color(this@LibraryActivity, R.color.icon))
            paint.isFakeBoldText = true
            setPadding(0, UiKit.dp(this@LibraryActivity, 10f), 0, UiKit.dp(this@LibraryActivity, 4f))
        }
        emptySub = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(UiKit.color(this@LibraryActivity, R.color.icon_dim))
            gravity = Gravity.CENTER
        }
        emptyBox.addView(emptyTitle); emptyBox.addView(emptySub)
        body.addView(rv); body.addView(emptyBox)
        mainPane.addView(body)

        outer.isFocusableInTouchMode = true
        outer.requestFocus()
        outer.addView(mainPane)
        val surface = if (theme != null) {
            topBar.setBackgroundColor(Color.TRANSPARENT)
            actions.setBackgroundColor(Color.TRANSPARENT)
            gardenHome(this, theme, outer, mainPane, sidebar, navigation) { action ->
                when (action) {
                    1 -> {
                        val latest = Repo.all().filter { it.onShelf && it.type == EntryType.NOTEBOOK }
                            .maxByOrNull { it.modified }
                        if (latest != null) openEntry(latest) else showCreateNotebookDialog()
                    }
                    2 -> showCreateNotebookDialog()
                    3 -> Study.show(this, Study.Kind.REVIEW)
                    4 -> ContentSearch.dialog(this, searchQuery)
                }
            }
        } else outer
        UiKit.applySystemBarInsets(outer)
        setContentView(surface)
        surface.post { surface.requestApplyInsets() }
        updateResponsiveLayout()
    }

    private fun enterSelectMode(preselectId: String?) {
        selectMode = true
        selectedIds.clear()
        if (preselectId != null) selectedIds.add(preselectId)
        updateBatchBarUi()
        updateSelection()
    }

    private fun cancelSelection() {
        exitSelectMode(refresh = false)
        updateSelection()
    }

    private fun updateSelection() {
        actions.visibility = if (selectMode) View.GONE else View.VISIBLE
        trashBanner.visibility = if (!selectMode && activeTab == NavTab.TRASH && searchQuery.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyItemRangeChanged(0, adapter.itemCount, ShelfUpdate.SELECTION)
    }

    private fun exitSelectMode(refresh: Boolean = true) {
        selectMode = false
        selectedIds.clear()
        updateBatchBarUi()
        if (refresh) refreshShelf()
    }

    private fun updateBatchBarUi() {
        val inTrash = activeTab == NavTab.TRASH && searchQuery.isEmpty()
        batchBar.visibility = if (selectMode) View.VISIBLE else View.GONE
        if (!selectMode) return
        val allSel = selectedIds.size == currentVisibleItems.size && currentVisibleItems.isNotEmpty()
        batchSelectAllBtn.text = if (allSel) "取消全选" else "全选"
        batchCountTv.text = "已选 ${selectedIds.size} 项"
        val hasSel = selectedIds.isNotEmpty()
        batchMoveBtn.visibility = if (!inTrash) View.VISIBLE else View.GONE
        batchStarBtn.visibility = if (!inTrash) View.VISIBLE else View.GONE
        batchDeleteBtn.visibility = if (!inTrash) View.VISIBLE else View.GONE
        batchRestoreBtn.visibility = if (inTrash) View.VISIBLE else View.GONE
        batchPermDeleteBtn.visibility = if (inTrash) View.VISIBLE else View.GONE
        listOf(batchMoveBtn, batchStarBtn, batchDeleteBtn, batchRestoreBtn, batchPermDeleteBtn).forEach {
            it.isEnabled = hasSel
            it.alpha = if (hasSel) 1f else 0.42f
        }
    }

    override fun refreshColors() {
        if (shelfTheme != Themes.current) {
            val scroll = gridLayoutManager.onSaveInstanceState()
            clearCovers()
            pendingSnippets.clear()
            navViews.clear()
            buildUi()
            if (searchQuery.isNotEmpty()) searchEt.setText(searchQuery)
            gridLayoutManager.onRestoreInstanceState(scroll)
            updateBatchBarUi()
        }
        refreshShelf()
    }

    internal fun refreshStudyShelf() = refreshShelf()
    private var childrenByParent = emptyMap<String?,List<LibEntry>>()
    private var indexingShelf = false
    private var searchGeneration = -1L
    private var searchTitle: TextView? = null

    private fun refreshShelf() {
        searchGeneration = Repo.libraryGeneration.get()
        searchTitle = null
        val fixedRecent = activeTab == NavTab.RECENT && searchQuery.isEmpty() && currentFolderId == null
        when (activeTab) {
            NavTab.XMIND -> actions.primary("新建导图", ::showCreateXMindDialog)
            NavTab.MARKDOWN -> actions.primary("新建 Markdown", ::showCreateMarkdownDialog)
            else -> actions.primary("新建笔记", ::showCreateNotebookDialog)
        }
        actions.state(activeTab == NavTab.TRASH && searchQuery.isEmpty(), selectMode, isListMode, sortBy.label.takeUnless { fixedRecent })
        if (rv.width > 0) gridLayoutManager.spanCount = calcSpans(rv.width)

        val all = Repo.all()
        val entries = all.filter { it.onShelf }
        if (!indexingShelf && all.any { it.wrongBook == null }) {
            indexingShelf = true
            App.bg {
                try {
                    Repo.indexShelf(all.filter { it.wrongBook == null })
                } finally {
                    App.ui {
                        indexingShelf = false
                        if (!isFinishing && !isDestroyed) refreshShelf()
                    }
                }
            }
        }
        childrenByParent = entries.groupBy { it.parentId }
        val typeCounts = entries.groupingBy { it.type }.eachCount()
        val pdfs = Repo.pdfNotebooks()
        val trash = Repo.trashed()
        val trashCnt = trash.size
        val counts = mapOf(
            NavTab.ALL to entries.size,
            NavTab.RECENT to minOf(Repo.RECENT_LIMIT,entries.size - (typeCounts[EntryType.FOLDER] ?: 0)),
            NavTab.STARRED to entries.count { it.starred },
            NavTab.PDF to pdfs.size,
            NavTab.XMIND to (typeCounts[EntryType.XMIND] ?: 0),
            NavTab.MARKDOWN to (typeCounts[EntryType.MARKDOWN] ?: 0),
            NavTab.TRASH to trashCnt,
        )
        for ((tab, pair) in navViews) {
            val (row, countTv) = pair
            val active = (tab == activeTab && currentFolderId == null && searchQuery.isEmpty())
            val (iv, tv) = row.tag as Pair<*, *>
            row.background = UiKit.rippleRound(this, if (active) UiKit.color(this, R.color.tool_sel) else Color.TRANSPARENT, 10f)
            val tint = when {
                active && tab == NavTab.TRASH -> 0xFFDC2626.toInt()
                active -> UiKit.color(this, R.color.brand)
                else -> UiKit.color(this, R.color.icon)
            }
            val key = when (tab) { NavTab.ALL -> "all"; NavTab.STARRED -> "star"; NavTab.RECENT -> "recent"; else -> "" }
            (iv as ImageView).imageTintList = if (Themes.current?.assets?.containsKey(key) == true) null else ColorStateList.valueOf(
                if (tab == NavTab.STARRED && active) 0xFFF59E0B.toInt() else tint
            )
            (tv as TextView).apply {
                setTextColor(tint)
                paint.isFakeBoldText = active
            }
            val c = counts[tab] ?: 0
            countTv.text = if (c > 0) "$c" else ""
        }

        sidebarFolderList.removeAllViews()
        if (childrenByParent[null].orEmpty().none { it.type == EntryType.FOLDER }) {
            sidebarFolderList.addView(TextView(this).apply {
                text = "暂无文件夹"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(UiKit.color(this@LibraryActivity, R.color.icon_dim))
                setPadding(UiKit.dp(this@LibraryActivity, 10f), UiKit.dp(this@LibraryActivity, 6f), 0, 0)
            })
        } else {
            fun addFolderRows(parentId: String?, depth: Int) {
                val kids = childrenByParent[parentId].orEmpty().filter { it.type == EntryType.FOLDER }.sortedBy { it.name.lowercase() }
                for (f in kids) {
                    val selected = currentFolderId == f.id
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(UiKit.dp(this@LibraryActivity, 10f + depth * 14f), UiKit.dp(this@LibraryActivity, 7.5f), UiKit.dp(this@LibraryActivity, 10f), UiKit.dp(this@LibraryActivity, 7.5f))
                        background = UiKit.rippleRound(this@LibraryActivity, if (selected) UiKit.color(this@LibraryActivity, R.color.tool_sel) else Color.TRANSPARENT, 10f)
                        setOnClickListener {
                            if (selectMode) exitSelectMode(refresh = false)
                            activeTab = NavTab.ALL
                            currentFolderId = f.id
                            if (searchQuery.isNotEmpty()) searchEt.setText("") else refreshShelf()
                        }
                        setOnLongClickListener { showEntryMenu(f, it, allowMultiSelect = false); true }
                    }
                    row.addView(ImageView(this).apply {
                        setImageResource(R.drawable.ic_folder)
                        imageTintList = ColorStateList.valueOf(f.color)
                        studioIcon("folder")
                        layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@LibraryActivity, 17f), UiKit.dp(this@LibraryActivity, 17f)).apply {
                            marginEnd = UiKit.dp(this@LibraryActivity, 8f)
                        }
                    })
                    row.addView(TextView(this).apply {
                        text = f.name
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        setTextColor(if (selected) UiKit.color(this@LibraryActivity, R.color.brand) else UiKit.color(this@LibraryActivity, R.color.icon))
                        paint.isFakeBoldText = selected
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    val cnt = childrenByParent[f.id].orEmpty().size
                    row.addView(TextView(this).apply {
                        text = if (cnt > 0) "$cnt" else ""
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setTextColor(UiKit.color(this@LibraryActivity, R.color.icon_dim))
                    })
                    sidebarFolderList.addView(row)
                    if (depth < 2) addFolderRows(f.id, depth + 1)
                }
            }
            addFolderRows(null, 0)
        }

        breadcrumbBox.removeAllViews()
        backBtn.visibility = if (currentFolderId != null && searchQuery.isEmpty() && activeTab != NavTab.TRASH) View.VISIBLE else View.GONE
        trashBanner.visibility = if (!selectMode && activeTab == NavTab.TRASH && searchQuery.isEmpty()) View.VISIBLE else View.GONE
        trashEmptyBtn.visibility = if (trashCnt > 0) View.VISIBLE else View.GONE

        if (searchQuery.isNotEmpty()) {
            breadcrumbBox.addView(TextView(this).apply {
                searchTitle = this
                text = "搜索「$searchQuery」"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setTextColor(UiKit.color(this@LibraryActivity, R.color.icon))
                paint.isFakeBoldText = true
            })
        } else if (activeTab != NavTab.ALL && currentFolderId == null) {
            breadcrumbBox.addView(TextView(this).apply {
                text = activeTab.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setTextColor(if (activeTab == NavTab.TRASH) 0xFFDC2626.toInt() else UiKit.color(this@LibraryActivity, R.color.icon))
                paint.isFakeBoldText = true
            })
        } else {
            val trail = Repo.path(currentFolderId)
            fun addCrumb(label: String, targetId: String?, isLast: Boolean) {
                breadcrumbBox.addView(TextView(this).apply {
                    text = label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isLast) 18f else 14.5f)
                    setTextColor(if (isLast) UiKit.color(this@LibraryActivity, R.color.icon) else UiKit.color(this@LibraryActivity, R.color.icon_dim))
                    paint.isFakeBoldText = isLast
                    setPadding(UiKit.dp(this@LibraryActivity, 4f), UiKit.dp(this@LibraryActivity, 4f), UiKit.dp(this@LibraryActivity, 4f), UiKit.dp(this@LibraryActivity, 4f))
                    if (!isLast) setOnClickListener { currentFolderId = targetId; refreshShelf() }
                })
                if (!isLast) {
                    breadcrumbBox.addView(TextView(this).apply {
                        text = "›"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                        setTextColor(UiKit.color(this@LibraryActivity, R.color.icon_dim))
                        setPadding(UiKit.dp(this@LibraryActivity, 4f), 0, UiKit.dp(this@LibraryActivity, 4f), 0)
                    })
                }
            }
            addCrumb("全部文档", null, trail.isEmpty())
            trail.forEachIndexed { idx, e -> addCrumb(e.name, e.id, idx == trail.lastIndex) }
        }

        val raw = when {
            searchQuery.isNotEmpty() -> entries.filter { it.name.contains(searchQuery, ignoreCase = true) }
            activeTab == NavTab.TRASH -> trash
            currentFolderId != null || activeTab == NavTab.ALL -> childrenByParent[currentFolderId].orEmpty()
            activeTab == NavTab.RECENT -> Repo.recent()
            activeTab == NavTab.STARRED -> entries.filter { it.starred }
            activeTab == NavTab.PDF -> pdfs
            activeTab == NavTab.XMIND -> entries.filter { it.type == EntryType.XMIND }
            activeTab == NavTab.MARKDOWN -> entries.filter { it.type == EntryType.MARKDOWN }
            else -> childrenByParent[null].orEmpty()
        }
        showEntries(raw)
    }

    private fun showEntries(raw: List<LibEntry>, refining: Boolean = false) {
        val needSizes = isListMode || sortBy == SortBy.SIZE
        val missingSizeIds = if (needSizes) raw.map { it.id }.filter { !sizeCache.containsKey(it) } else emptyList()
        val sorted = sortEntries(raw)
        currentVisibleItems = sorted
        if (selectedIds.isNotEmpty()) selectedIds.retainAll(sorted.mapTo(hashSetOf()) { it.id })
        updateBatchBarUi()
        adapter.submit(sorted, refining)

        val gen = ++sizeLoadGen
        if (missingSizeIds.isNotEmpty()) {
            App.bg {
                val computed = HashMap<String, Long>(missingSizeIds.size)
                for (id in missingSizeIds) {
                    if (gen != sizeLoadGen) return@bg
                    computed[id] = Repo.entrySizeBytes(id)
                }
                App.ui {
                    if (isFinishing || isDestroyed || gen != sizeLoadGen) return@ui
                    sizeCache.putAll(computed)
                    if (sortBy == SortBy.SIZE) {
                        val resorted = sortEntries(currentVisibleItems)
                        currentVisibleItems = resorted
                        adapter.submit(resorted)
                    } else if (isListMode) {
                        currentVisibleItems.forEachIndexed { index, entry ->
                            if (entry.id in computed) adapter.notifyItemChanged(index, ShelfUpdate.SIZE)
                        }
                    }
                }
            }
        }

        if (sorted.isEmpty()) {
            emptyBox.visibility = View.VISIBLE
            when {
                indexingShelf && activeTab != NavTab.TRASH -> { emptyTitle.text = "正在整理书架…"; emptySub.text = "" }
                searchQuery.isNotEmpty() -> { emptyTitle.text = "没有找到匹配项"; emptySub.text = "试试换一个关键词" }
                activeTab == NavTab.TRASH -> { emptyTitle.text = "回收站是空的"; emptySub.text = "删除的笔记或文件夹会先暂存在这里，防止误删" }
                activeTab == NavTab.STARRED -> { emptyTitle.text = "还没有星标收藏"; emptySub.text = "点击文档卡片右上角的星星即可快速收藏" }
                activeTab == NavTab.PDF -> { emptyTitle.text = "还没有导入的文档"; emptySub.text = "点击上方「导入」可导入 PDF / Word (.doc、.docx) / PPT (.pptx)" }
                activeTab == NavTab.XMIND -> { emptyTitle.text = "还没有思维导图"; emptySub.text = "点新建旁的下箭头选择「思维导图」，或导入 .xmind 文件" }
                activeTab == NavTab.MARKDOWN -> { emptyTitle.text = "还没有 Markdown 文档"; emptySub.text = "可从本地导入 .md 文件或直接新建" }
                else -> { emptyTitle.text = "这里还是空的"; emptySub.text = "点「新建笔记」开始书写，或导入文档" }
            }
        } else {
            emptyBox.visibility = View.GONE
        }
    }

    private fun sortEntries(raw: List<LibEntry>): List<LibEntry> {
        if (activeTab == NavTab.RECENT && searchQuery.isEmpty() && currentFolderId == null) {
            return raw
        }
        val inTrash = activeTab == NavTab.TRASH && searchQuery.isEmpty() && currentFolderId == null
        return when (sortBy) {
            SortBy.MODIFIED -> if (inTrash) {
                raw.sortedByDescending { it.deletedAt }
            } else {
                raw.sortedWith(compareBy<LibEntry> { it.type != EntryType.FOLDER }.thenByDescending { it.modified })
            }
            SortBy.NAME -> raw.sortedWith(compareBy<LibEntry> { it.type != EntryType.FOLDER }.thenBy { it.name.lowercase() })
            SortBy.TYPE -> DocumentPicker.sortByType(raw, shelf = true)
            SortBy.SIZE -> raw.sortedWith(compareBy<LibEntry> { it.type != EntryType.FOLDER }.thenByDescending { sizeCache[it.id] ?: 0L })
        }
    }

    private fun showNarrowNavDialog() {
        narrowNavBtn.panel {
            section("书架")
            fun tab(t: NavTab, icon: Int) {
                item(t.label, icon, selected = t == activeTab && currentFolderId == null && searchQuery.isEmpty()) {
                    navViews.getValue(t).first.performClick()
                }
            }
            tab(NavTab.ALL, R.drawable.ic_all_docs)
            tab(NavTab.RECENT, R.drawable.ic_clock)
            tab(NavTab.STARRED, R.drawable.ic_star)
            tab(NavTab.TRASH, R.drawable.ic_delete)
            section("学习")
            item("错题本", R.drawable.ic_note_wrong) { Study.show(this@LibraryActivity,Study.Kind.WRONG) }
            item("复习卡片", R.drawable.ic_note_cards) { Study.show(this@LibraryActivity,Study.Kind.REVIEW) }
            section("文档类型")
            tab(NavTab.PDF, R.drawable.ic_pdf)
            tab(NavTab.XMIND, R.drawable.ic_map)
            tab(NavTab.MARKDOWN, R.drawable.ic_leaf)
            section("设备与设置")
            item("电脑同步", R.drawable.ic_sync) { showLan() }
            item("存储与备份", R.drawable.ic_save) { showStorageAndBackupDialog() }
            item("设置", R.drawable.ic_settings, "配色、笔栏、书写与手势") { showPreferences() }
        }
    }


    private fun coverInk(entry: LibEntry): Int =
        if (Themes.current?.covers == true) Palette.current[R.color.brand]
        else if (Color.alpha(entry.color) == 0) UiKit.color(this, R.color.brand_dark) else entry.color

    private inner class ShelfAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val items = ArrayList<LibEntry>()
        private val VIEW_GRID = 0
        private val VIEW_LIST = 1

        fun submit(list: List<LibEntry>, refining: Boolean = false) {
            if (refining) {
                val common = minOf(items.size, list.size)
                var first = 0
                while (first < common && items[first] === list[first]) first++
                var tail = 0
                while (tail < common-first && items[items.lastIndex-tail] === list[list.lastIndex-tail]) tail++
                val removed = items.size - first - tail
                val added = list.size - first - tail
                if (removed == 0 && added == 0) return
                items.subList(first, first+removed).clear()
                if (added > 0) items.addAll(first, list.subList(first, first+added))
                if (removed > 0) notifyItemRangeRemoved(first, removed)
                if (added > 0) notifyItemRangeInserted(first, added)
                return
            }
            items.clear(); items.addAll(list)
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size
        override fun getItemViewType(position: Int): Int = if (isListMode) VIEW_LIST else VIEW_GRID

        inner class EntryVH(
            val root: LinearLayout,
            val card: FrameLayout,
            val spine: View,
            val spineSheen: View,
            val thumb: ImageView,
            val centerIcon: ImageView,
            val mdHeaderBar: View,
            val mdSnippet: TextView,
            val badge: TextView,
            val starBtn: ImageButton,
            val selectCheck: ImageView,
            val title: TextView,
            val sub: TextView,
            val more: ImageButton,
        ) : RecyclerView.ViewHolder(root)

        inner class ListVH(
            val root: LinearLayout,
            val rowCard: LinearLayout,
            val selectCheck: ImageView,
            val iconBox: FrameLayout,
            val thumb: ImageView,
            val spine: View,
            val iconIv: ImageView,
            val title: TextView,
            val badge: TextView,
            val sub: TextView,
            val starBtn: ImageButton,
            val more: ImageButton,
        ) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val ctx = this@LibraryActivity
            if (viewType == VIEW_LIST) {
                val root = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    setPadding(UiKit.dp(ctx, 8f), UiKit.dp(ctx, 4f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 4f))
                }
                val rowCard = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 10f))
                    elevation = UiKit.dpF(ctx, 1f)
                }
                val selectCheck = ImageView(ctx).apply {
                    val sz = UiKit.dp(ctx, 24f)
                    layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = UiKit.dp(ctx, 10f) }
                    setPadding(UiKit.dp(ctx, 4f), UiKit.dp(ctx, 4f), UiKit.dp(ctx, 4f), UiKit.dp(ctx, 4f))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    visibility = View.GONE
                }
                val iconBox = FrameLayout(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(UiKit.dp(ctx, 44f), UiKit.dp(ctx, 52f)).apply { marginEnd = UiKit.dp(ctx, 12f) }
                    clipToOutline = true
                    outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                }
                val thumb = ImageView(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                val spine = View(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(UiKit.dp(ctx, 5f), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START)
                }
                val iconIv = ImageView(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(UiKit.dp(ctx, 24f), UiKit.dp(ctx, 24f), Gravity.CENTER)
                }
                iconBox.addView(DocumentViewport(thumb, null)); iconBox.addView(iconIv); iconBox.addView(spine)

                val mid = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val topRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val title = TextView(ctx).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    setTextColor(UiKit.color(ctx, R.color.icon))
                    paint.isFakeBoldText = true
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val badge = TextView(ctx).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    setTextColor(Color.WHITE)
                    paint.isFakeBoldText = true
                    setPadding(UiKit.dp(ctx, 6f), UiKit.dp(ctx, 2f), UiKit.dp(ctx, 6f), UiKit.dp(ctx, 2f))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = UiKit.dp(ctx, 8f)
                    }
                }
                topRow.addView(title); topRow.addView(badge)
                val sub = TextView(ctx).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(UiKit.color(ctx, R.color.icon_dim))
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, UiKit.dp(ctx, 3f), 0, 0)
                }
                mid.addView(topRow); mid.addView(sub)

                val starBtn = UiKit.iconBtn(ctx, R.drawable.ic_star, "星标", sizeDp = 32f, padDp = 6f) {}
                val more = UiKit.iconBtn(ctx, R.drawable.ic_more, "更多操作", sizeDp = 32f, padDp = 5f) {}
                rowCard.addView(selectCheck); rowCard.addView(iconBox); rowCard.addView(mid); rowCard.addView(starBtn); rowCard.addView(more)
                root.addView(rowCard)
                return ListVH(root, rowCard, selectCheck, iconBox, thumb, spine, iconIv, title, badge, sub, starBtn, more)
            }

            val root = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                val gap = UiKit.dp(ctx, 6f)
                setPadding(gap, UiKit.dp(ctx, 8f), gap, UiKit.dp(ctx, 8f))
            }
            val coverHeight = UiKit.dp(ctx, 152f)
            val card = object : FrameLayout(ctx) {
                private val maxWidth = UiKit.dp(ctx, 116f)
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val w = minOf(maxWidth, MeasureSpec.getSize(widthMeasureSpec))
                    super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightMeasureSpec)
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, coverHeight)
                elevation = UiKit.dpF(ctx, 1.5f)
                clipToOutline = true
                outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            }
            val thumb = ImageView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val spine = View(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(UiKit.dp(ctx, 8f), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START)
            }
            val spineSheen = View(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(UiKit.dp(ctx, 1.5f), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START).apply {
                    marginStart = UiKit.dp(ctx, 8f)
                }
                setBackgroundColor(0x28000000)
            }
            val mdHeaderBar = View(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 5f), Gravity.TOP)
                setBackgroundColor(0xFF0F9D8A.toInt())
            }
            val centerIcon = ImageView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(UiKit.dp(ctx, 34f), UiKit.dp(ctx, 34f), Gravity.CENTER)
            }
            val mdSnippet = TextView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    topMargin = UiKit.dp(ctx, 45f)
                    bottomMargin = UiKit.dp(ctx, 12f)
                }
                setPadding(UiKit.dp(ctx, 14f), 0, UiKit.dp(ctx, 14f), 0)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                includeFontPadding = false
                setLineSpacing(0f, 1.18f)
                breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
                maxLines = ((coverHeight - UiKit.dp(ctx, 58f)) / maxOf(lineHeight, (textSize * 1.8f).toInt(), 1)).coerceIn(1, 8)
                ellipsize = TextUtils.TruncateAt.END
            }
            val badge = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setTextColor(Color.WHITE)
                paint.isFakeBoldText = true
                setPadding(UiKit.dp(ctx, 7f), UiKit.dp(ctx, 2.5f), UiKit.dp(ctx, 7f), UiKit.dp(ctx, 2.5f))
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                    bottomMargin = UiKit.dp(ctx, 10f)
                    marginStart = UiKit.dp(ctx, 18f)
                }
            }
            val starBtn = ImageButton(ctx).apply {
                val sz = UiKit.dp(ctx, 30f)
                val pad = UiKit.dp(ctx, 6f)
                layoutParams = FrameLayout.LayoutParams(sz, sz, Gravity.TOP or Gravity.END).apply {
                    topMargin = UiKit.dp(ctx, 8f); marginEnd = UiKit.dp(ctx, 8f)
                }
                setPadding(pad, pad, pad, pad)
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = UiKit.roundBg(if (UiKit.isNightMode(ctx)) 0xCC1E2128.toInt() else 0xCCFFFFFF.toInt(), UiKit.dpF(ctx, 15f))
                elevation = UiKit.dpF(ctx, 1.5f)
            }
            val selectCheck = ImageView(ctx).apply {
                val sz = UiKit.dp(ctx, 26f)
                layoutParams = FrameLayout.LayoutParams(sz, sz, Gravity.TOP or Gravity.END).apply {
                    topMargin = UiKit.dp(ctx, 10f); marginEnd = UiKit.dp(ctx, 10f)
                }
                setPadding(UiKit.dp(ctx, 4.5f), UiKit.dp(ctx, 4.5f), UiKit.dp(ctx, 4.5f), UiKit.dp(ctx, 4.5f))
                scaleType = ImageView.ScaleType.FIT_CENTER
                elevation = UiKit.dpF(ctx, 2f)
                visibility = View.GONE
            }
            card.addView(DocumentViewport(thumb, null))
            card.addView(mdSnippet)
            card.addView(mdHeaderBar)
            card.addView(centerIcon)
            card.addView(spine)
            card.addView(spineSheen)
            card.addView(badge)
            card.addView(starBtn)
            card.addView(selectCheck)

            val footer = object : LinearLayout(ctx) {
                private val maxWidth = UiKit.dp(ctx, 146f)
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val w = minOf(maxWidth, MeasureSpec.getSize(widthMeasureSpec))
                    super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightMeasureSpec)
                }
            }.apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, UiKit.dp(ctx, 4f), 0, 0)
                setOnClickListener { card.performClick() }
                setOnLongClickListener { card.performLongClick() }
            }
            val titleRow = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
            val title = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setTextColor(UiKit.color(ctx, R.color.icon))
                paint.isFakeBoldText = true
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            }
            val sub = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(UiKit.color(ctx, R.color.icon_dim))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                setPadding(0, UiKit.dp(ctx, 1f), 0, 0)
            }
            val more = UiKit.iconBtn(ctx, R.drawable.ic_more, "更多操作", sizeDp = 30f, padDp = 5f) {}
            titleRow.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            titleRow.addView(more)
            footer.addView(titleRow, -1, -2)
            footer.addView(sub, -1, -2)
            root.addView(card)
            root.addView(footer, -1, -2)
            return EntryVH(root, card, spine, spineSheen, thumb, centerIcon, mdHeaderBar, mdSnippet, badge, starBtn, selectCheck, title, sub, more)
        }

        private fun bookCardDrawable(fill: Int, stroke: Int, strokeDp: Float = 1f): GradientDrawable {
            val rBig = UiKit.dpF(this@LibraryActivity, Themes.current?.radius?.times(.65f) ?: 13f)
            val rSmall = UiKit.dpF(this@LibraryActivity, 4f)
            return GradientDrawable().apply {
                setColor(fill)
                cornerRadii = floatArrayOf(rSmall, rSmall, rBig, rBig, rBig, rBig, rSmall, rSmall)
                if (stroke != 0) setStroke(UiKit.dp(this@LibraryActivity, strokeDp), stroke)
            }
        }

        private fun bindSelectIndicator(iv: ImageView, selected: Boolean) {
            val ctx = this@LibraryActivity
            iv.visibility = if (selectMode) View.VISIBLE else View.GONE
            if (!selectMode) return
            if (selected) {
                iv.background = UiKit.roundBg(UiKit.color(ctx, R.color.brand), UiKit.dpF(ctx, 14f))
                iv.setImageResource(R.drawable.ic_check)
                iv.imageTintList = ColorStateList.valueOf(Color.WHITE)
            } else {
                iv.background = UiKit.roundBg(0xDDFFFFFF.toInt(), UiKit.dpF(ctx, 14f), 0xFF94A3B8.toInt(), UiKit.dp(ctx, 1.5f))
                iv.setImageDrawable(null)
            }
        }

        private fun resetCover(thumb: ImageView) {
            pendingCovers.remove(thumb)?.cancel(false)
            thumb.tag = null
            thumb.setImageDrawable(null)
            thumb.visibility = View.GONE
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            when (holder) {
                is ListVH -> resetCover(holder.thumb)
                is EntryVH -> {
                    resetCover(holder.thumb)
                    holder.mdSnippet.tag = null
                }
            }
            super.onViewRecycled(holder)
        }

        private fun loadCoverInto(thumb: ImageView, entry: LibEntry, ready: () -> Unit) {
            val key = "${entry.id}_${entry.modified}"
            thumb.tag = key
            fun display(bmp: Bitmap) {
                thumb.setImageBitmap(bmp)
                thumb.visibility = View.VISIBLE
                ready()
            }
            val theme = Themes.current
            val useTheme = theme != null && theme.covers && entry.type == EntryType.NOTEBOOK
            (thumb.parent as DocumentViewport).turns = if (useTheme) 0 else DocumentRotation.read(entry.id)
            if (theme != null && useTheme) {
                ThemeFiles.image(theme, "cover", 960) {
                    if (thumb.tag === key && !isDestroyed) {
                        thumb.setImageDrawable(StudioCover(it, theme, entry.name, entry.name.hashCode()))
                        thumb.visibility = View.VISIBLE
                        ready()
                    }
                }
                return
            }
            coverCache.get(key)?.let { display(it); return }
            pendingCovers[thumb] = App.io.submit {
                val bmp = try {
                    if (entry.type == EntryType.XMIND) {
                        val map = Repo.xmindFile(entry.id).inputStream().use(XMindParser::readMap)
                        map.sheets.getOrNull(map.activeIndex)?.let { XMindView.coverPreview(it) }
                    } else {
                        val file = Repo.coverFile(entry.id)
                        val saved = if (file.isFile) BitmapFactory.decodeFile(file.absolutePath) else null
                        saved ?: Repo.coverSource(entry.id)?.let { (page, pdf) ->
                            Exporter.renderCover(page, Repo.notebookDir(entry.id), pdf)
                        }
                    }
                } catch (_: Exception) { null }
                catch (_: OutOfMemoryError) { null }
                App.ui {
                    if (thumb.tag !== key || isFinishing || isDestroyed) {
                        bmp?.recycle()
                        return@ui
                    }
                    pendingCovers.remove(thumb)
                    if (bmp == null) return@ui
                    coverCache.put(key, bmp)
                    display(bmp)
                }
            }
        }

        private fun toggleSelect(entry: LibEntry, holder: RecyclerView.ViewHolder) {
            val index = holder.bindingAdapterPosition
            if (items.getOrNull(index) !== entry) return
            if (!selectedIds.add(entry.id)) selectedIds.remove(entry.id)
            updateBatchBarUi()
            notifyItemChanged(index, ShelfUpdate.SELECTION)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty() || payloads.any { it !is ShelfUpdate }) {
                onBindViewHolder(holder, position)
                return
            }
            val entry = items[position]
            if (ShelfUpdate.SELECTION in payloads) bindSelection(holder, entry)
            if (ShelfUpdate.SIZE in payloads && holder is ListVH) holder.sub.text = listSubtitle(entry)
        }

        private fun bindSelection(holder: RecyclerView.ViewHolder, entry: LibEntry) {
            val ctx = this@LibraryActivity
            val selected = selectMode && entry.id in selectedIds
            val star = if (selectMode || entry.isTrashed) View.GONE else View.VISIBLE
            val more = if (selectMode) View.GONE else View.VISIBLE
            val accent = UiKit.color(ctx, R.color.brand)
            when (holder) {
                is ListVH -> {
                    holder.rowCard.isSelected = selected
                    holder.rowCard.background = UiKit.rippleRound(
                        ctx, UiKit.color(ctx, if (selected) R.color.tool_sel else R.color.bar), 12f,
                        if (selected) accent else UiKit.color(ctx, R.color.bar_line), if (selected) 1.6f else 1f
                    )
                    bindSelectIndicator(holder.selectCheck, selected)
                    holder.starBtn.visibility = star
                    holder.more.visibility = more
                }
                is EntryVH -> {
                    holder.card.isSelected = selected
                    val tint = (accent and 0xffffff) or 0x16000000
                    holder.card.foreground = when {
                        !selected -> null
                        entry.type == EntryType.NOTEBOOK -> bookCardDrawable(tint, accent, 2f)
                        else -> UiKit.roundBg(tint, UiKit.dpF(ctx, 13f), accent, UiKit.dp(ctx, 2f))
                    }
                    bindSelectIndicator(holder.selectCheck, selected)
                    holder.starBtn.visibility = star
                    holder.more.visibility = more
                }
            }
        }

        private fun notebookLabel(origin: String) = when (origin) {
            "DOC", "DOCX" -> "Word 批注"
            "PPTX" -> "PPT 批注"
            "PDF" -> "PDF 批注"
            "XMIND" -> "导图批注"
            "INF" -> "无限画布"
            else -> "手写笔记"
        }

        private fun listSubtitle(entry: LibEntry): String {
            val size = sizeCache[entry.id]?.let { Repo.formatBytes(it) } ?: "…"
            val time = if (entry.isTrashed) "删除于 ${dateFmt.format(Date(entry.deletedAt))}" else dateFmt.format(Date(entry.modified))
            val kind = when (entry.type) {
                EntryType.FOLDER -> {
                    val count = if (entry.isTrashed) Repo.trashedChildrenCount(entry.id) else childrenByParent[entry.id].orEmpty().size
                    "文件夹 · $count 项"
                }
                EntryType.NOTEBOOK -> notebookLabel(Repo.notebookOrigin(entry.id))
                EntryType.MARKDOWN -> "Markdown"
                EntryType.XMIND -> "XMind 思维导图"
            }
            return "$kind · $size · $time"
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val ctx = this@LibraryActivity
            val entry = items[position]
            bindSelection(holder, entry)
            val inTrash = entry.isTrashed
            holder.itemView.foreground = if (entry.id == locatedId) {
                val brand = UiKit.color(ctx, R.color.brand)
                UiKit.roundBg((brand and 0xffffff) or 0x18000000, UiKit.dpF(ctx, 14f), brand, UiKit.dp(ctx, 2f))
            } else null

            if (holder is ListVH) {
                holder.title.text = entry.name
                resetCover(holder.thumb)
                holder.spine.visibility = View.GONE
                holder.iconIv.visibility = View.GONE
                holder.badge.visibility = View.GONE

                holder.sub.text = listSubtitle(entry)

                when (entry.type) {
                    EntryType.FOLDER -> {
                        holder.iconBox.background = UiKit.roundBg(UiKit.color(ctx, R.color.sidebar), UiKit.dpF(ctx, 10f), UiKit.color(ctx, R.color.bar_line), UiKit.dp(ctx, 1f))
                        holder.iconIv.visibility = View.VISIBLE
                        holder.iconIv.setImageResource(R.drawable.ic_folder)
                        holder.iconIv.imageTintList = ColorStateList.valueOf(entry.color)
                    }
                    EntryType.NOTEBOOK -> {
                        val origin = Repo.notebookOrigin(entry.id)
                        holder.spine.visibility = View.VISIBLE
                        holder.spine.setBackgroundColor(entry.color)
                        holder.iconBox.background = UiKit.roundBg(coverInk(entry), UiKit.dpF(ctx, 8f))
                        holder.iconIv.visibility = View.VISIBLE
                        holder.iconIv.setImageResource(R.drawable.ic_pen)
                        holder.iconIv.imageTintList = ColorStateList.valueOf(0xDDFFFFFF.toInt())
                        loadCoverInto(holder.thumb, entry) {
                            holder.iconBox.background = UiKit.roundBg(Color.WHITE, UiKit.dpF(ctx, 8f), UiKit.color(ctx, R.color.bar_line), UiKit.dp(ctx, 1f))
                            holder.iconIv.visibility = View.GONE
                        }
                        if (origin.isNotEmpty()) {
                            holder.badge.visibility = View.VISIBLE
                            holder.badge.text = if (origin == "INF") "∞ 画布" else origin
                            val badgeColor = when (origin) {
                                "DOC", "DOCX" -> 0xFF2B579A.toInt(); "PPTX" -> 0xFFD24726.toInt()
                                "INF", "XMIND" -> 0xFF7C3AED.toInt(); else -> 0xFFE0563B.toInt()
                            }
                            holder.badge.background = UiKit.roundBg(badgeColor, UiKit.dpF(ctx, 6f))
                        }
                    }
                    EntryType.MARKDOWN -> {
                        holder.iconBox.background = UiKit.roundBg(0x240F9D8A, UiKit.dpF(ctx, 10f))
                        holder.iconIv.visibility = View.VISIBLE
                        holder.iconIv.setImageResource(R.drawable.ic_doc)
                        holder.iconIv.imageTintList = ColorStateList.valueOf(0xFF0F9D8A.toInt())
                        holder.badge.visibility = View.VISIBLE
                        holder.badge.text = "MD"
                        holder.badge.background = UiKit.roundBg(0xFF0F9D8A.toInt(), UiKit.dpF(ctx, 6f))
                    }
                    EntryType.XMIND -> {
                        holder.iconBox.background = UiKit.roundBg(0x247C3AED, UiKit.dpF(ctx, 10f))
                        holder.iconIv.visibility = View.VISIBLE
                        holder.iconIv.setImageResource(R.drawable.ic_grid)
                        holder.iconIv.imageTintList = ColorStateList.valueOf(0xFF7C3AED.toInt())
                        holder.badge.visibility = View.VISIBLE
                        holder.badge.text = "XMIND"
                        holder.badge.background = UiKit.roundBg(0xFF7C3AED.toInt(), UiKit.dpF(ctx, 6f))
                    }
                }

                holder.starBtn.setImageResource(if (entry.starred) R.drawable.ic_star_filled else R.drawable.ic_star)
                holder.starBtn.imageTintList = ColorStateList.valueOf(if (entry.starred) 0xFFF59E0B.toInt() else 0xFF94A3B8.toInt())
                holder.starBtn.setOnClickListener { Repo.toggleStar(entry.id); refreshShelf() }

                holder.more.setOnClickListener { showEntryMenu(entry, it) }

                holder.rowCard.setOnClickListener {
                    if (selectMode) toggleSelect(entry, holder)
                    else if (inTrash) showTrashItemDialog(entry)
                    else openEntry(entry)
                }
                holder.rowCard.setOnLongClickListener {
                    if (!selectMode) enterSelectMode(entry.id) else toggleSelect(entry, holder)
                    true
                }
                return
            }

            val h = holder as EntryVH
            h.title.text = entry.name
            Themes.current?.let { h.title.typeface = it.typeface; h.card.elevation = UiKit.dpF(ctx, it.shadow.toFloat()) }

            resetCover(h.thumb)
            h.mdSnippet.tag = null
            h.spine.visibility = View.GONE
            h.spineSheen.visibility = View.GONE
            h.mdHeaderBar.visibility = View.GONE
            h.centerIcon.visibility = View.GONE
            h.mdSnippet.visibility = View.GONE
            h.badge.visibility = View.GONE
            val badgeLayout = h.badge.layoutParams as FrameLayout.LayoutParams
            val markdown = entry.type == EntryType.MARKDOWN
            badgeLayout.gravity = Gravity.START or if (markdown) Gravity.TOP else Gravity.BOTTOM
            badgeLayout.marginStart = UiKit.dp(ctx, if (markdown) 14f else 18f)
            badgeLayout.topMargin = if (markdown) UiKit.dp(ctx, 14f) else 0

            h.starBtn.setImageResource(if (entry.starred) R.drawable.ic_star_filled else R.drawable.ic_star)
            h.starBtn.imageTintList = ColorStateList.valueOf(if (entry.starred) 0xFFF59E0B.toInt() else 0xFF94A3B8.toInt())
            h.starBtn.setOnClickListener {
                Repo.toggleStar(entry.id)
                refreshShelf()
            }

            val strokeColor = UiKit.color(ctx, R.color.bar_line)
            val strokeW = 1f
            val timeStr = if (inTrash) "删除于 ${dateFmt.format(Date(entry.deletedAt))}" else dateFmt.format(Date(entry.modified))

            when (entry.type) {
                EntryType.FOLDER -> {
                    val count = if (inTrash) Repo.trashedChildrenCount(entry.id) else childrenByParent[entry.id].orEmpty().size
                    h.sub.text = "$count 项 · $timeStr"
                    h.card.background = UiKit.roundBg(UiKit.color(ctx, R.color.bar), UiKit.dpF(ctx, 14f), strokeColor, UiKit.dp(ctx, strokeW))
                    h.centerIcon.visibility = View.VISIBLE
                    h.centerIcon.setImageResource(R.drawable.ic_folder)
                    h.centerIcon.imageTintList = ColorStateList.valueOf(entry.color)

                }
                EntryType.NOTEBOOK -> {
                    val origin = Repo.notebookOrigin(entry.id)
                    h.sub.text = "${notebookLabel(origin)} · $timeStr"
                    h.spine.visibility = View.VISIBLE
                    h.spineSheen.visibility = View.VISIBLE
                    h.spine.setBackgroundColor(coverInk(entry))

                    h.card.background = bookCardDrawable(coverInk(entry), 0)
                    h.centerIcon.visibility = View.VISIBLE
                    h.centerIcon.setImageResource(R.drawable.ic_pen)
                    h.centerIcon.imageTintList = ColorStateList.valueOf(0xCCFFFFFF.toInt())
                    loadCoverInto(h.thumb, entry) {
                        h.card.background = bookCardDrawable(Color.WHITE, strokeColor, strokeW)
                        h.centerIcon.visibility = View.GONE
                    }
                    if (origin.isNotEmpty()) {
                        h.badge.visibility = View.VISIBLE
                        h.badge.text = if (origin == "INF") "∞ 画布" else origin
                        val badgeColor = when (origin) {
                            "DOC", "DOCX" -> 0xFF2B579A.toInt()
                            "PPTX" -> 0xFFD24726.toInt()
                            "INF", "XMIND" -> 0xFF7C3AED.toInt()
                            else -> 0xFFE0563B.toInt()
                        }
                        h.badge.background = UiKit.roundBg(badgeColor, UiKit.dpF(ctx, 6f))
                    }
                }
                EntryType.MARKDOWN -> {
                    h.sub.text = "Markdown · $timeStr"
                    h.card.background = UiKit.roundBg(UiKit.color(ctx, R.color.bar), UiKit.dpF(ctx, 13f), strokeColor, UiKit.dp(ctx, strokeW))
                    h.mdHeaderBar.visibility = View.VISIBLE
                    h.mdHeaderBar.setBackgroundColor(0xFF0F9D8A.toInt())
                    h.mdSnippet.visibility = View.VISIBLE
                    h.mdSnippet.setTextColor(UiKit.color(ctx, R.color.icon))
                    val snipKey = "${entry.id}_${entry.modified}"
                    h.mdSnippet.tag = snipKey
                    val cachedSnip = mdSnippetCache.get(snipKey)
                    if (cachedSnip != null) {
                        h.mdSnippet.text = cachedSnip
                    } else {
                        h.mdSnippet.text = entry.name
                        if (pendingSnippets.put(snipKey, h.mdSnippet) == null) {
                            App.bg {
                                val preview = try {
                                    Repo.mdFile(entry.id).bufferedReader().use { reader ->
                                        val buf = CharArray(1024)
                                        val n = reader.read(buf).coerceAtLeast(0)
                                        ShelfMarkdown.preview(String(buf, 0, n))
                                    }
                                } catch (_: Exception) { "" }
                                val finalText = preview.ifBlank { entry.name }
                                App.ui {
                                    val target = pendingSnippets.remove(snipKey)
                                    if (isFinishing || isDestroyed) return@ui
                                    mdSnippetCache.put(snipKey, finalText)
                                    if (target?.tag == snipKey) target.text = finalText
                                }
                            }
                        }
                    }
                    h.badge.visibility = View.VISIBLE
                    h.badge.text = "MD"
                    h.badge.background = UiKit.roundBg(0xFF0F9D8A.toInt(), UiKit.dpF(ctx, 6f))
                }
                EntryType.XMIND -> {
                    h.sub.text = "思维导图 · $timeStr"
                    h.card.background = UiKit.roundBg(UiKit.color(ctx, R.color.bar), UiKit.dpF(ctx, 13f), strokeColor, UiKit.dp(ctx, strokeW))
                    h.mdHeaderBar.visibility = View.VISIBLE
                    h.mdHeaderBar.setBackgroundColor(0xFF7C3AED.toInt())
                    h.centerIcon.visibility = View.VISIBLE
                    h.centerIcon.setImageResource(R.drawable.ic_map)
                    h.centerIcon.imageTintList = ColorStateList.valueOf(0xFF7C3AED.toInt())
                    loadCoverInto(h.thumb, entry) { h.centerIcon.visibility = View.GONE }
                    h.badge.visibility = View.VISIBLE
                    h.badge.text = "XMIND"
                    h.badge.background = UiKit.roundBg(0xFF7C3AED.toInt(), UiKit.dpF(ctx, 6f))
                }
            }

            h.card.setOnClickListener {
                if (selectMode) toggleSelect(entry, holder)
                else if (inTrash) showTrashItemDialog(entry)
                else openEntry(entry)
            }
            h.card.setOnLongClickListener {
                if (!selectMode) enterSelectMode(entry.id) else toggleSelect(entry, holder)
                true
            }
            h.more.setOnClickListener { showEntryMenu(entry, it) }
        }
    }


    private fun openEntry(e: LibEntry) {
        when (e.type) {
            EntryType.FOLDER -> {
                activeTab = NavTab.ALL
                currentFolderId = e.id
                if (searchQuery.isNotEmpty()) searchEt.setText("") else refreshShelf()
            }
            EntryType.NOTEBOOK -> {
                openNotebook.launch(Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID, e.id))
            }
            EntryType.MARKDOWN -> {
                startActivity(Intent(this, MarkdownActivity::class.java).putExtra(MarkdownActivity.EXTRA_ENTRY_ID, e.id))
            }
            EntryType.XMIND -> {
                startActivity(Intent(this, XMindActivity::class.java).putExtra(XMindActivity.EXTRA_ENTRY_ID, e.id))
            }
        }
    }

    private fun showImportDocDialog(anchor: View) {
        anchor.panel {
            section("导入文档")
            item("PDF", R.drawable.ic_pdf) { pickDoc.launch(arrayOf("application/pdf")) }
            item("Word", R.drawable.ic_leaf, ".doc、.docx") {
                pickDoc.launch(arrayOf("application/msword", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "*/*"))
            }
            item("PowerPoint", R.drawable.ic_tiles, ".pptx") {
                pickDoc.launch(arrayOf("application/vnd.openxmlformats-officedocument.presentationml.presentation", "*/*"))
            }
            item("XMind", R.drawable.ic_map) { pickDoc.launch(arrayOf("application/x-xmind", "application/vnd.xmind.workbook", "*/*")) }
            item("Markdown", R.drawable.ic_text) { pickMd.launch(arrayOf("text/markdown", "text/plain", "*/*")) }
            section("多份文档")
            item("批量导入", R.drawable.ic_stack) { pickDoc.launch(arrayOf("*/*")) }
        }
    }

    private fun showSortMenu(anchor: View) {
        anchor.panel {
            section("排序方式")
            for (s in SortBy.entries) item(s.label, R.drawable.ic_list, selected = s == sortBy) {
                sortBy = s
                refreshShelf()
            }
        }
    }

    private fun showEntryMenu(e: LibEntry, anchor: View, allowMultiSelect: Boolean = true) {
        anchor.panel {
            if (e.isTrashed) {
                item("恢复到书架", R.drawable.ic_history) {
                    Repo.restoreFromTrash(listOf(e.id))
                    refreshShelf()
                }
                item("文件详情", R.drawable.ic_leaf) { showEntryInfoDialog(e) }
                item("彻底删除", R.drawable.ic_delete, danger = true) { confirmPermanentDelete(listOf(e.id)) }
                return@panel
            }
            section("整理")
            if (searchQuery.isNotEmpty() || activeTab != NavTab.ALL)
                item("打开所在文件夹", R.drawable.ic_folder) { locateEntry(e.id) }
            item(if (e.starred) "取消星标收藏" else "加入星标收藏", R.drawable.ic_star) { Repo.toggleStar(e.id); refreshShelf() }
            item("重命名", R.drawable.ic_pen) { promptRename(e) }
            item("移动到文件夹", R.drawable.ic_folder) { promptMoveMany(listOf(e.id)) }
            if (e.type == EntryType.FOLDER || e.type == EntryType.NOTEBOOK)
                item("更改颜色", R.drawable.ic_palette) { promptChangeColor(e) }
            if (e.type != EntryType.FOLDER) {
                section("副本与分享")
                item("创建副本", R.drawable.ic_copy) { duplicateEntry(e) }
                when (e.type) {
                    EntryType.NOTEBOOK -> item("导出并分享 PDF", R.drawable.ic_pdf) { exportNotebookPdf(e) }
                    EntryType.MARKDOWN -> item("分享 Markdown", R.drawable.ic_share) { shareSource(e, "md", "text/markdown") }
                    EntryType.XMIND -> item("分享 XMind", R.drawable.ic_share) { shareSource(e, "xmind", "application/x-xmind") }
                    else -> Unit
                }
            }
            section("管理")
            item("文件详情", R.drawable.ic_leaf) { showEntryInfoDialog(e) }
            if (allowMultiSelect) item("批量选择", R.drawable.ic_check) { enterSelectMode(e.id) }
            item("移入回收站", R.drawable.ic_delete, danger = true) { moveEntriesToTrash(listOf(e.id)) }
        }
    }

    private fun shareSource(e: LibEntry, extension: String, mime: String) {
        prepare("准备分享…", {
            val output = File(Exporter.exportDir(this), Exporter.safeFileName(e.name, extension))
            val source = if (extension == "md") Repo.mdFile(e.id) else Repo.xmindFile(e.id)
            source.copyTo(output, overwrite = true)
        }) { Exporter.shareFile(this, it, mime, "分享文档") }
    }

    private fun duplicateEntry(e: LibEntry) {
        prepare("正在创建副本…", {
            checkNotNull(Repo.duplicate(e.id)) { "原文档已不存在" }
        }) {
            sizeCache.clear()
            refreshShelf()
        }
    }

    private fun showTrashItemDialog(e: LibEntry) {
        val cached = sizeCache[e.id]
        val initSz = if (cached != null) Repo.formatBytes(cached) else "计算中…"
        val dlg = AlertDialog.Builder(this)
            .setTitle(e.name)
            .setMessage("此项目位于回收站中（占用 $initSz）。\n你可以将其恢复到书架，或彻底删除以释放空间。")
            .setPositiveButton("恢复到书架") { _, _ ->
                Repo.restoreFromTrash(listOf(e.id))
                Toast.makeText(this, "已恢复「${e.name}」", Toast.LENGTH_SHORT).show()
                refreshShelf()
            }
            .setNegativeButton("彻底删除") { _, _ -> confirmPermanentDelete(listOf(e.id)) }
            .setNeutralButton("取消", null)
            .show()
        if (cached == null) {
            App.bg {
                val bytes = Repo.entrySizeBytes(e.id)
                App.ui {
                    if (isFinishing || isDestroyed) return@ui
                    sizeCache[e.id] = bytes
                    if (dlg.isShowing) {
                        dlg.setMessage("此项目位于回收站中（占用 ${Repo.formatBytes(bytes)}）。\n你可以将其恢复到书架，或彻底删除以释放空间。")
                    }
                }
            }
        }
    }

    private fun showCreateNotebookDialog() {
        var coverColor = Repo.COVER_COLORS[0]
        val paper = PaperSelector(this)
        var sizeIdx = 0

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@LibraryActivity, 20f), UiKit.dp(this@LibraryActivity, 12f), UiKit.dp(this@LibraryActivity, 20f), UiKit.dp(this@LibraryActivity, 6f))
        }
        val nameEt = EditText(this).apply {
            hint = "笔记本名称"
            setText("未命名笔记本")
            selectAll()
            isSingleLine = true
        }
        box.addView(nameEt)

        fun section(t: String) = TextView(this).apply {
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(UiKit.color(this@LibraryActivity, R.color.icon_dim))
            setPadding(0, UiKit.dp(this@LibraryActivity, 12f), 0, UiKit.dp(this@LibraryActivity, 6f))
        }

        box.addView(section("封面与书脊颜色"))
        val coverRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val coverDots = ArrayList<ColorDotView>()
        Repo.COVER_COLORS.forEach { col ->
            val d = ColorDotView(this, 30f).apply {
                dotColor = col
                isPicked = col == coverColor
                setOnClickListener {
                    coverColor = col
                    coverDots.forEach { cd -> cd.isPicked = cd.dotColor == coverColor }
                }
            }
            coverDots.add(d)
            coverRow.addView(d)
        }
        box.addView(coverRow)

        box.addView(section("纸张模板"))
        box.addView(paper.view)

        box.addView(section("页面比例 / 模式"))
        val sizes = listOf(
            "A4 竖版" to Triple(Page.A4_W, Page.A4_H, false),
            "A4 横版" to Triple(Page.A4_H, Page.A4_W, false),
            "16:9 宽屏" to Triple(842f, 474f, false),
            "∞ 无限画布" to Triple(800f, 600f, true),
        )
        val sizeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val sizeBtns = ArrayList<TextView>()
        fun styleSizes() {
            sizeBtns.forEachIndexed { i, b ->
                val sel = i == sizeIdx
                b.background = UiKit.rippleRound(this, if (sel) UiKit.color(this, R.color.tool_sel) else Color.TRANSPARENT, 8f, if (sel) UiKit.color(this, R.color.brand) else UiKit.color(this, R.color.bar_line), 1f)
                b.setTextColor(if (sel) UiKit.color(this, R.color.brand) else UiKit.color(this, R.color.icon))
            }
        }
        sizes.forEachIndexed { idx, (lbl, _) ->
            val b = TextView(this).apply {
                text = lbl
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(UiKit.dp(this@LibraryActivity, 4f), UiKit.dp(this@LibraryActivity, 8f), UiKit.dp(this@LibraryActivity, 4f), UiKit.dp(this@LibraryActivity, 8f))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = if (idx < sizes.lastIndex) UiKit.dp(this@LibraryActivity, 5f) else 0
                }
                setOnClickListener { sizeIdx = idx; styleSizes(); paper.setInfinite(idx == 3) }
            }
            sizeBtns.add(b)
            sizeRow.addView(b)
        }
        styleSizes()
        box.addView(sizeRow)

        val scroll = ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this)
            .setTitle("新建笔记本")
            .setView(scroll)
            .setPositiveButton("创建") { _, _ ->
                val title = nameEt.text.toString().trim().ifEmpty { "未命名笔记本" }
                val (w, h, inf) = sizes[sizeIdx].second
                val selected = paper.choice
                selected.remember(inf)
                val entry = Repo.createNotebook(title, currentFolderId, coverColor, selected.template,
                    selected.background, w, h, inf, selected.style)
                refreshShelf()
                openEntry(entry)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showCreateFolderDialog(targetParentId: String? = currentFolderId, onCreated: ((LibEntry) -> Unit)? = null) {
        var folderColor = Repo.COVER_COLORS[0]
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@LibraryActivity, 20f), UiKit.dp(this@LibraryActivity, 12f), UiKit.dp(this@LibraryActivity, 20f), UiKit.dp(this@LibraryActivity, 4f))
        }
        val et = EditText(this).apply { hint = "文件夹名称"; isSingleLine = true }
        box.addView(et)
        box.addView(TextView(this).apply {
            text = "文件夹颜色"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(UiKit.color(this@LibraryActivity, R.color.icon_dim))
            setPadding(0, UiKit.dp(this@LibraryActivity, 12f), 0, UiKit.dp(this@LibraryActivity, 6f))
        })
        val colorRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val dots = ArrayList<ColorDotView>()
        Repo.COVER_COLORS.forEach { col ->
            val d = ColorDotView(this, 30f).apply {
                dotColor = col; isPicked = col == folderColor
                setOnClickListener { folderColor = col; dots.forEach { cd -> cd.isPicked = cd.dotColor == folderColor } }
            }
            dots.add(d); colorRow.addView(d)
        }
        box.addView(colorRow)
        AlertDialog.Builder(this)
            .setTitle("新建文件夹")
            .setView(box)
            .setPositiveButton("创建") { _, _ ->
                val name = et.text.toString().trim().ifEmpty { "新建文件夹" }
                val f = Repo.createFolder(name, targetParentId, folderColor)
                refreshShelf()
                onCreated?.invoke(f)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showCreateMarkdownDialog() {
        val et = EditText(this).apply { hint = "文档标题"; setText("新文档"); selectAll(); isSingleLine = true }
        val wrap = FrameLayout(this).apply {
            setPadding(UiKit.dp(this@LibraryActivity, 20f), UiKit.dp(this@LibraryActivity, 12f), UiKit.dp(this@LibraryActivity, 20f), 0)
            addView(et)
        }
        AlertDialog.Builder(this)
            .setTitle("新建 Markdown 文档")
            .setView(wrap)
            .setPositiveButton("创建") { _, _ ->
                val name = et.text.toString().trim().ifEmpty { "新文档" }
                val entry = Repo.createMarkdown(name, currentFolderId)
                refreshShelf()
                openEntry(entry)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showCreateXMindDialog() {
        val et = EditText(this).apply {
            hint = "思维导图标题"
            setText("新思维导图")
            selectAll()
            isSingleLine = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        val wrap = FrameLayout(this).apply {
            setPadding(UiKit.dp(this@LibraryActivity, 20f), UiKit.dp(this@LibraryActivity, 12f), UiKit.dp(this@LibraryActivity, 20f), 0)
            addView(et)
        }
        var dlgRef: AlertDialog? = null
        fun doCreate() {
            val name = et.text.toString().trim().ifEmpty { "新思维导图" }
            val entry = Repo.createXMind(name, currentFolderId)
            refreshShelf()
            dlgRef?.dismiss()
            openEntry(entry)
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("新建 XMind 思维导图")
            .setView(wrap)
            .setPositiveButton("创建") { _, _ -> doCreate() }
            .setNegativeButton("取消", null)
            .create()
        dlgRef = dlg
        et.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) { doCreate(); true } else false
        }
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
        et.requestFocus()
    }

    private fun importDocuments(uris: List<Uri>, markdownOnly: Boolean = false) {
        val files = uris.distinct()
        if (files.isEmpty()) return
        val targetParent = currentFolderId
        Toast.makeText(this, "\u6b63\u5728\u5bfc\u5165 ${files.size} \u4e2a\u6587\u4ef6\u2026", Toast.LENGTH_SHORT).show()
        App.bg {
            val imported = mutableListOf<LibEntry>()
            val failures = mutableListOf<String>()
            for (uri in files) {
                val name = runCatching { Repo.displayName(this, uri) }.getOrNull() ?: uri.lastPathSegment.orEmpty()
                try {
                    val parent = targetParent?.takeIf { Repo.getActive(it)?.type == EntryType.FOLDER }
                    imported.add(if (markdownOnly) Repo.importMarkdown(this, uri, parent) else importDocument(uri, name, parent))
                } catch (e: Exception) {
                    e.printStackTrace()
                    failures.add("${name.ifBlank { "未知文件" }}\n${e.message ?: "导入失败"}")
                }
            }
            App.ui {
                if (isFinishing || isDestroyed) return@ui
                refreshShelf()
                if (failures.isNotEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("\u5df2\u5bfc\u5165 ${imported.size} \u4e2a\uff0c\u5931\u8d25 ${failures.size} \u4e2a")
                        .setMessage(failures.joinToString("\n\n"))
                        .setPositiveButton("\u786e\u5b9a", null)
                        .show()
                } else if (files.size == 1) {
                    openEntry(imported.single())
                } else {
                    Toast.makeText(this, "\u5df2\u5bfc\u5165 ${imported.size} \u4e2a\u6587\u4ef6", Toast.LENGTH_LONG).show()
                    imported.lastOrNull()?.let(::openEntry)
                }
            }
        }
    }

    private fun importDocument(uri: Uri, fileName: String, parent: String?): LibEntry {
        val name = fileName.lowercase(Locale.ROOT)
        val mime = runCatching { contentResolver.getType(uri)?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
        val officeKind = OfficeImporter.detectKind(name, mime)
        val entry = when {
            officeKind != null || name.endsWith(".ppt") ->
                OfficeImporter.importOffice(this, uri, parent, officeKind)
            name.endsWith(".xmind") || mime.contains("xmind") -> Repo.importXMind(this, uri, parent)
            name.endsWith(".md") || name.endsWith(".markdown") || mime == "text/markdown" -> Repo.importMarkdown(this, uri, parent)
            name.endsWith(".pdf") || mime == "application/pdf" -> Repo.importPdf(this, uri, parent)
            else -> importSniffedDocument(uri, parent)
        }
        if (entry.type == EntryType.NOTEBOOK && !Repo.coverFile(entry.id).exists()) {
            runCatching {
                val notebook = Repo.loadNotebook(entry.id)
                val dir = Repo.notebookDir(entry.id)
                notebook?.pages?.firstOrNull()?.let { page ->
                    Exporter.saveCover(entry.id, page, dir, notebook.pdfFile?.let { File(dir, it) })
                }
            }.onFailure { it.printStackTrace() }
        }
        return entry
    }

    private fun importSniffedDocument(uri: Uri, parent: String?): LibEntry {
        val header = ByteArray(8)
        val length = contentResolver.openInputStream(uri)?.use { input ->
            var offset = 0
            while (offset < header.size) {
                val count = input.read(header, offset, header.size - offset)
                if (count <= 0) break
                offset += count
            }
            offset
        } ?: 0
        if (OfficeImporter.isCompoundDocument(header)) return OfficeImporter.importOffice(this, uri, parent)
        if (length >= 4 && header[0] == '%'.code.toByte() && header[1] == 'P'.code.toByte() &&
            header[2] == 'D'.code.toByte() && header[3] == 'F'.code.toByte()) {
            return Repo.importPdf(this, uri, parent)
        }
        if (length >= 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()) {
            var kind = ""
            contentResolver.openInputStream(uri)?.use { raw ->
                java.util.zip.ZipInputStream(java.io.BufferedInputStream(raw)).use zipUse@{ zip ->
                    repeat(64) {
                        val entry = zip.nextEntry ?: return@zipUse
                        when (entry.name.replace('\\', '/').trimStart('/')) {
                            "word/document.xml" -> kind = "DOCX"
                            "ppt/presentation.xml" -> kind = "PPTX"
                            "content.json", "content.xml" -> kind = "XMIND"
                        }
                        if (kind.isNotEmpty()) return@zipUse
                        zip.closeEntry()
                    }
                }
            }
            when (kind) {
                "DOCX" -> return OfficeImporter.importOffice(this, uri, parent, OfficeImporter.DocKind.DOCX)
                "PPTX" -> return OfficeImporter.importOffice(this, uri, parent, OfficeImporter.DocKind.PPTX)
                "XMIND" -> return Repo.importXMind(this, uri, parent)
            }
        }
        throw IllegalArgumentException("不支持的文件格式")
    }

    private fun promptRename(e: LibEntry) {
        val et = EditText(this).apply { setText(e.name); setSelection(text.length); isSingleLine = true }
        val wrap = FrameLayout(this).apply {
            setPadding(UiKit.dp(this@LibraryActivity, 20f), UiKit.dp(this@LibraryActivity, 12f), UiKit.dp(this@LibraryActivity, 20f), 0)
            addView(et)
        }
        AlertDialog.Builder(this)
            .setTitle("重命名")
            .setView(wrap)
            .setPositiveButton("保存") { _, _ ->
                val n = et.text.toString().trim()
                if (n.isNotEmpty()) {
                    Repo.rename(e.id, n)
                    refreshShelf()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun promptMoveMany(ids: List<String>) {
        val idSet = ids.toSet()
        val targets = ArrayList<Pair<String?, String>>()
        targets.add(null to "全部文档（根目录）")
        for (f in Repo.folders().sortedBy { it.name.lowercase() }) {
            if (f.id in idSet) continue
            var p = f.parentId; var skip = false
            while (p != null) { if (p in idSet) { skip = true; break }; p = Repo.get(p)?.parentId }
            if (!skip) {
                val full = Repo.path(f.id).joinToString(" / ") { it.name }
                targets.add(f.id to full)
            }
        }
        val names = ArrayList<String>().apply {
            add("＋ 新建文件夹并移入…")
            addAll(targets.map { it.second })
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(if (ids.size == 1) "移动到文件夹" else "移动已选的 ${ids.size} 项到文件夹")
            .setItems(names) { _, which ->
                if (which == 0) {
                    var safeParent = if (searchQuery.isNotEmpty()) null else currentFolderId
                    var p = safeParent
                    while (p != null) {
                        if (p in idSet) { safeParent = null; break }
                        p = Repo.get(p)?.parentId
                    }
                    showCreateFolderDialog(safeParent) { newFolder ->
                        val moved = Repo.moveMany(ids, newFolder.id)
                        Toast.makeText(this, if (moved > 0) "已移入「${newFolder.name}」" else "未能移动所选项目", Toast.LENGTH_SHORT).show()
                        if (selectMode) exitSelectMode() else refreshShelf()
                    }
                } else {
                    val dest = targets[which - 1]
                    val moved = Repo.moveMany(ids, dest.first)
                    Toast.makeText(this, if (moved > 0) "已移动到「${dest.second}」" else "未能移动所选项目", Toast.LENGTH_SHORT).show()
                    if (selectMode) exitSelectMode() else refreshShelf()
                }
            }
            .show()
    }

    private fun promptChangeColor(e: LibEntry) {
        var picked = e.color
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@LibraryActivity, 20f), UiKit.dp(this@LibraryActivity, 14f), UiKit.dp(this@LibraryActivity, 20f), UiKit.dp(this@LibraryActivity, 6f))
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val dots = ArrayList<ColorDotView>()
        Repo.COVER_COLORS.forEach { col ->
            val d = ColorDotView(this, 34f).apply {
                dotColor = col; isPicked = col == picked
                setOnClickListener { picked = col; dots.forEach { cd -> cd.isPicked = cd.dotColor == picked } }
            }
            dots.add(d); row.addView(d)
        }
        box.addView(row)
        AlertDialog.Builder(this)
            .setTitle(if (e.type == EntryType.FOLDER) "更改文件夹颜色" else "更改封面书脊颜色")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                Repo.setColor(e.id, picked)
                refreshShelf()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun locateEntry(id: String) {
        val entry = Repo.getActive(id) ?: return
        if (selectMode) exitSelectMode(refresh = false)
        activeTab = NavTab.ALL
        currentFolderId = entry.parentId
        locatedId = entry.id
        searchEt.clearFocus()
        if (searchQuery.isNotEmpty()) searchEt.setText("") else refreshShelf()
        val index = currentVisibleItems.indexOfFirst { it.id == id }
        if (index >= 0) gridLayoutManager.scrollToPositionWithOffset(index, UiKit.dp(this, 8f))
        rv.removeCallbacks(clearLocation)
        rv.postDelayed(clearLocation, 2800)
    }

    private fun showEntryInfoDialog(e: LibEntry) {
        val kind = when (e.type) {
            EntryType.FOLDER -> "文件夹（含 ${if (e.isTrashed) Repo.trashedChildrenCount(e.id) else childrenByParent[e.id].orEmpty().size} 项）"
            EntryType.MARKDOWN -> "Markdown 文档"
            EntryType.XMIND -> "XMind 思维导图"
            EntryType.NOTEBOOK -> when (Repo.notebookOrigin(e.id)) {
                "PDF" -> "PDF 批注笔记本"
                "DOC", "DOCX" -> "Word 批注笔记本"
                "PPTX" -> "PPT 批注笔记本"
                "XMIND" -> "思维导图批注笔记本"
                "INF" -> "无限画布"
                else -> "手写笔记本"
            }
        }
        val loc = if (e.isTrashed) "回收站" else {
            val trail = Repo.path(e.parentId).joinToString(" / ") { it.name }
            if (trail.isEmpty()) "全部文档（根目录）" else "全部文档 / $trail"
        }
        fun buildMsg(szText: String, pageInfo: String) =
            "名称：${e.name}\n类型：$kind$pageInfo\n位置：$loc\n占用空间：$szText\n创建时间：${fullDateFmt.format(Date(e.created))}\n最近修改：${fullDateFmt.format(Date(e.modified))}"
        val initSz = sizeCache[e.id]?.let { Repo.formatBytes(it) } ?: "计算中…"
        val dlg = AlertDialog.Builder(this)
            .setTitle("文件详情")
            .setMessage(buildMsg(initSz, ""))
            .apply { if (!e.isTrashed) setNeutralButton("打开所在文件夹") { _, _ -> locateEntry(e.id) } }
            .setPositiveButton("关闭", null)
            .show()
        App.bg {
            val sz = Repo.entrySizeBytes(e.id)
            val pageInfo = if (e.type == EntryType.NOTEBOOK) {
                val nb = Repo.loadIndex(e.id)
                if (nb?.pages?.firstOrNull()?.isInfinite == true) "\n画布模式：无限画布"
                else if (nb != null) "\n总页数：${nb.pages.size} 页"
                else ""
            } else ""
            App.ui {
                if (isFinishing || isDestroyed || !dlg.isShowing) return@ui
                sizeCache[e.id] = sz
                dlg.setMessage(buildMsg(Repo.formatBytes(sz), pageInfo))
            }
        }
    }

    private fun moveEntriesToTrash(ids: List<String>) {
        if (ids.isEmpty()) return
        val hasFolder = ids.any { Repo.get(it)?.type == EntryType.FOLDER }
        val doMove = {
            val batch = Repo.moveToTrash(ids)
            if (currentFolderId != null && Repo.getActive(currentFolderId) == null) currentFolderId = null
            if (selectMode) exitSelectMode() else refreshShelf()
            com.google.android.material.snackbar.Snackbar.make(rv, "已移入回收站 · ${ids.size} 项", 6500)
                .setAction("撤销") {
                    if (Repo.undoTrash(ids, batch)) refreshShelf()
                    else Toast.makeText(this, "项目状态已变化，请查看回收站", Toast.LENGTH_SHORT).show()
                }.show()
        }
        if (hasFolder || ids.size > 1) {
            val title = if (ids.size == 1) "将文件夹「${Repo.get(ids[0])?.name ?: ""}」移入回收站？" else "将已选的 ${ids.size} 项移入回收站？"
            AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage("移入回收站后可随时恢复，不会立刻丢失数据。")
                .setPositiveButton("移入回收站") { _, _ -> doMove() }
                .setNegativeButton("取消", null)
                .show()
        } else {
            doMove()
        }
    }

    private fun confirmPermanentDelete(ids: List<String>) {
        if (ids.isEmpty()) return
        val title = if (ids.size == 1) "彻底删除「${Repo.get(ids[0])?.name ?: ""}」？" else "彻底删除已选的 ${ids.size} 项？"
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage("彻底删除后将永久释放存储空间，无法恢复。")
            .setPositiveButton("彻底删除") { _, _ ->
                App.bg {
                    Repo.deleteMany(ids)
                    App.ui {
                        if (isFinishing || isDestroyed) return@ui
                        sizeCache.clear()
                        Toast.makeText(this, "已彻底删除", Toast.LENGTH_SHORT).show()
                        if (selectMode) exitSelectMode() else refreshShelf()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmEmptyTrash() {
        val cnt = Repo.trashedCount()
        if (cnt == 0) return
        AlertDialog.Builder(this)
            .setTitle("清空回收站？")
            .setMessage("将永久删除回收站中的全部 $cnt 个项目并释放磁盘空间，无法恢复。")
            .setPositiveButton("清空") { _, _ ->
                App.bg {
                    Repo.emptyTrash()
                    App.ui {
                        if (isFinishing || isDestroyed) return@ui
                        sizeCache.clear()
                        Toast.makeText(this, "回收站已清空", Toast.LENGTH_SHORT).show()
                        if (selectMode) exitSelectMode() else refreshShelf()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showStorageAndBackupDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@LibraryActivity, 20f), UiKit.dp(this@LibraryActivity, 14f), UiKit.dp(this@LibraryActivity, 20f), UiKit.dp(this@LibraryActivity, 8f))
        }
        val statsTv = TextView(this).apply {
            text = "正在统计存储空间…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(UiKit.color(this@LibraryActivity, R.color.icon))
            setLineSpacing(0f, 1.45f)
            setPadding(UiKit.dp(this@LibraryActivity, 14f), UiKit.dp(this@LibraryActivity, 12f), UiKit.dp(this@LibraryActivity, 14f), UiKit.dp(this@LibraryActivity, 12f))
            background = UiKit.roundBg(UiKit.color(this@LibraryActivity, R.color.sidebar), UiKit.dpF(this@LibraryActivity, 12f), UiKit.color(this@LibraryActivity, R.color.bar_line), UiKit.dp(this@LibraryActivity, 1f))
        }
        box.addView(statsTv)

        val night = UiKit.isNightMode(this)
        val neutralBtnBg = UiKit.color(this, R.color.sidebar)
        var dlg: AlertDialog? = null
        fun actionBtn(label: String, bg: Int, fg: Int, bordered: Boolean = false, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(fg)
            paint.isFakeBoldText = true
            setPadding(UiKit.dp(this@LibraryActivity, 14f), UiKit.dp(this@LibraryActivity, 11f), UiKit.dp(this@LibraryActivity, 14f), UiKit.dp(this@LibraryActivity, 11f))
            background = UiKit.rippleRound(this@LibraryActivity, bg, 12f, if (bordered) UiKit.color(this@LibraryActivity, R.color.bar_line) else 0, if (bordered) 1f else 0f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(this@LibraryActivity, 10f)
            }
            setOnClickListener { dlg?.dismiss(); onClick() }
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
        box.addView(actionBtn("自动增量备份与单文件恢复", UiKit.color(this, R.color.brand), Color.WHITE) {
            incrementalBackup().show()
        })
        box.addView(actionBtn("📦 导出整库备份 (.zip)", neutralBtnBg, UiKit.color(this, R.color.icon), bordered = true) {
            exportBackupDoc.launch("${getString(R.string.app_name)}_Backup_$stamp.zip")
        })
        box.addView(actionBtn("📥 从备份文件恢复 (.zip)", neutralBtnBg, UiKit.color(this, R.color.icon), bordered = true) {
            importBackupDoc.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
        })
        val clearTrashBtn = actionBtn(
            "🗑 清空回收站释放空间",
            if (night) 0xFF331B1E.toInt() else 0xFFFEF2F2.toInt(),
            if (night) 0xFFFCA5A5.toInt() else 0xFFDC2626.toInt(),
        ) {
            confirmEmptyTrash()
        }.apply { visibility = if (Repo.trashedCount() > 0) View.VISIBLE else View.GONE }
        box.addView(clearTrashBtn)

        dlg = AlertDialog.Builder(this)
            .setTitle("文件存储与整库备份")
            .setView(scrolling(box))
            .setNegativeButton("关闭", null)
            .show()

        App.bg {
            val (activeB, trashB, activeDocs) = Repo.storageSummary()
            val folders = Repo.folders().size
            val trashCnt = Repo.trashedCount()
            App.ui {
                if (isFinishing || isDestroyed || dlg?.isShowing != true) return@ui
                statsTv.text = "正常文档：$activeDocs 份（$folders 个文件夹）\n" +
                    "文档占用：${Repo.formatBytes(activeB)}\n" +
                    "回收站：$trashCnt 项（占用 ${Repo.formatBytes(trashB)}）\n" +
                    "总计占用：${Repo.formatBytes(activeB + trashB)}"
                clearTrashBtn.visibility = if (trashCnt > 0) View.VISIBLE else View.GONE
            }
        }
    }

    private fun runExportBackupZip(uri: Uri) {
        Toast.makeText(this, "正在打包全部笔记与文档…", Toast.LENGTH_SHORT).show()
        App.bg {
            try {
                val count = Repo.exportBackupZip(this, uri)
                App.ui { if (!isFinishing && !isDestroyed) Toast.makeText(this, "整库备份完成（共打包 $count 个数据文件）", Toast.LENGTH_LONG).show() }
            } catch (e: Exception) {
                e.printStackTrace()
                App.ui { if (!isFinishing && !isDestroyed) Toast.makeText(this, "备份失败：${e.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun confirmImportBackupZip(uri: Uri) {
        AlertDialog.Builder(this)
            .setTitle("从备份文件恢复？")
            .setMessage("恢复备份将用压缩包内的书架数据替换当前本地数据，建议先导出一次当前备份。确定继续？")
            .setPositiveButton("确定恢复") { _, _ ->
                Toast.makeText(this, "正在恢复备份数据…", Toast.LENGTH_SHORT).show()
                App.bg {
                    try {
                        val n = Repo.importBackupZip(this, uri)
                        App.ui {
                            if (isFinishing || isDestroyed) return@ui
                            clearCovers()
                            mdSnippetCache.evictAll()
                            sizeCache.clear()
                            com.inknote.app.ink.InkCanvasView.clearClipboard()
                            currentFolderId = null
                            activeTab = NavTab.ALL
                            if (selectMode) exitSelectMode(refresh = false)
                            refreshShelf()
                            Toast.makeText(this, "恢复成功（共还原 $n 个文件）", Toast.LENGTH_LONG).show()
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        App.ui { if (!isFinishing && !isDestroyed) Toast.makeText(this, "恢复失败：${e.message}", Toast.LENGTH_LONG).show() }
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun exportNotebookPdf(e: LibEntry) {
        Toast.makeText(this, "正在导出 PDF…", Toast.LENGTH_SHORT).show()
        App.bg {
            try {
                val f = Exporter.exportNotebookPdfById(this, e.id)
                App.ui {
                    if (isFinishing || isDestroyed) return@ui
                    if (f != null) Exporter.shareFile(this, f, "application/pdf", "分享 PDF 笔记")
                    else Toast.makeText(this, "导出失败", Toast.LENGTH_SHORT).show()
                }
            } catch (ex: Exception) {
                ex.printStackTrace()
                App.ui { if (!isFinishing && !isDestroyed) Toast.makeText(this, "导出失败：${ex.message}", Toast.LENGTH_SHORT).show() }
            }
        }
    }

}
