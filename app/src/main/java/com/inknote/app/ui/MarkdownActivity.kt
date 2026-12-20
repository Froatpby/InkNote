package com.inknote.app.ui

import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.Editable
import android.text.Spannable
import android.text.SpannableString
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.OnBackPressedCallback
import com.inknote.app.App
import com.inknote.app.Prefs
import com.inknote.app.R
import com.inknote.app.data.Exporter
import com.inknote.app.data.Repo
import com.inknote.app.model.EntryType
import com.inknote.app.model.newId
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.ext.tasklist.TaskListPlugin
import io.noties.markwon.linkify.LinkifyPlugin
import java.io.File
import kotlin.math.roundToInt

class MarkdownActivity : AppearanceActivity() {

    companion object {
        const val EXTRA_ENTRY_ID = "entry_id"
    }

    private enum class Mode { READ, EDIT, SPLIT }

    private data class Heading(val level: Int, val title: String)
    private data class ReadTheme(val name: String, val outerBg: Int, val paperBg: Int, val textColor: Int, val codeBg: Int, val quoteColor: Int)

    private val themes = listOf(
        ReadTheme("纯白", 0xFFECEEF2.toInt(), 0xFFFFFFFF.toInt(), 0xFF1F2430.toInt(), 0xFFF3F4F6.toInt(), 0xFF3D6BF5.toInt()),
        ReadTheme("米黄", 0xFFEFE8D8.toInt(), 0xFFFBF6E9.toInt(), 0xFF332D24.toInt(), 0xFFF0E8D4.toInt(), 0xFFB47B32.toInt()),
        ReadTheme("浅灰", 0xFFE5E7EB.toInt(), 0xFFF5F6F8.toInt(), 0xFF22262E.toInt(), 0xFFE8EAEF.toInt(), 0xFF4B5563.toInt()),
        ReadTheme("暗夜", 0xFF141619.toInt(), 0xFF1E2025.toInt(), 0xFFE5E7EB.toInt(), 0xFF2A2D35.toInt(), 0xFF60A5FA.toInt()),
    )

    private var entryId: String? = null
    private var docTitle: String = "Markdown 文档"
    private var contentText: String = ""
    private var mode = Mode.READ
    private var themeIdx = 0
    private var dirty = false

    private lateinit var rootLayout: LinearLayout
    private lateinit var titleTv: TextView
    private lateinit var modeBtn: TextView
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchCountTv: TextView
    private lateinit var contentRow: LinearLayout
    private lateinit var readScroll: ScrollView
    private lateinit var readPaper: LinearLayout
    private lateinit var previewTv: TextView
    private lateinit var editScroll: ScrollView
    private lateinit var editorEt: EditText
    private lateinit var splitDivider: View

    private lateinit var markwon: Markwon
    private var parsed: android.text.Spanned? = null
    private val searchSpans = ArrayList<BackgroundColorSpan>()
    private var activePopup: PopupWindow? = null

    private var searchMatches = ArrayList<Int>()
    private var searchCursor = -1
    private var searchQuery = ""

    private val renderDebounce = Runnable { renderMarkdown() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        themeIdx = Prefs.getInt("mdTheme", 0).coerceIn(0, themes.lastIndex)

        try {
            loadSource(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "无法打开 Markdown 文档：${e.message}", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        buildUi()
        rebuildMarkwon()
        applyTheme()
        applyMode(Mode.READ)
        editorEt.setText(contentText)
        dirty = false
        renderMarkdown()
        val query=intent.getStringExtra("query").orEmpty().ifBlank { Knowledge.meta(intent.getStringExtra("focus")).optString("query") }
        if(query.isNotEmpty()) editorEt.post { performSearch(query) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { requestExit() }
        })
    }

    override fun onPause() {
        super.onPause()
        saveIfNeeded()
    }

    override fun onDestroy() {
        App.main.removeCallbacks(renderDebounce)
        activePopup?.dismiss()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyMode(mode)
    }

    private fun loadSource(intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ENTRY_ID)
        if (id != null) {
            val entry = Repo.getActive(id)?.takeIf { it.type == EntryType.MARKDOWN }
                ?: throw IllegalArgumentException("书架中没有这份文档")
            entryId = id
            docTitle = entry.name
            contentText = Repo.mdFile(id).readText(Charsets.UTF_8)
            return
        }
        val uri = intent.data ?: throw IllegalArgumentException("未指定文件")
        docTitle = Repo.displayName(this, uri)?.substringBeforeLast('.') ?: "外部 Markdown"
        contentText = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: throw java.io.IOException("无法读取所选文件")
    }

    private fun rebuildMarkwon() {
        parsed = null
        val th = themes[themeIdx]
        val d = resources.displayMetrics.density
        markwon = Markwon.builder(this)
            .usePlugin(TablePlugin.create(this))
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(TaskListPlugin.create(this))
            .usePlugin(LinkifyPlugin.create())
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(builder: MarkwonTheme.Builder) {
                    builder
                        .linkColor(0xFF3D6BF5.toInt())
                        .codeBackgroundColor(th.codeBg)
                        .codeBlockBackgroundColor(th.codeBg)
                        .codeBlockMargin((14 * d).toInt())
                        .blockQuoteColor(th.quoteColor)
                        .blockQuoteWidth((4 * d).toInt())
                        .thematicBreakColor(0x33888888)
                        .headingBreakColor(0x22888888)
                        .headingTextSizeMultipliers(floatArrayOf(1.75f, 1.48f, 1.28f, 1.15f, 1.05f, 0.95f))
                }
            })
            .build()
    }

    private fun buildUi() {
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(UiKit.color(this@MarkdownActivity, R.color.bar))
            setPadding(UiKit.dp(this@MarkdownActivity, 8f), UiKit.dp(this@MarkdownActivity, 6f), UiKit.dp(this@MarkdownActivity, 10f), UiKit.dp(this@MarkdownActivity, 6f))
        }
        topBar.addView(UiKit.iconBtn(this, R.drawable.ic_back, "返回") { requestExit() })
        titleTv = TextView(this).apply {
            text = docTitle
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(UiKit.color(this@MarkdownActivity, R.color.icon))
            paint.isFakeBoldText = true
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(UiKit.dp(this@MarkdownActivity, 8f), UiKit.dp(this@MarkdownActivity, 4f), UiKit.dp(this@MarkdownActivity, 8f), UiKit.dp(this@MarkdownActivity, 4f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { if (entryId != null) promptRename() }
        }
        topBar.addView(titleTv)

        topBar.addView(UiKit.iconBtn(this, R.drawable.ic_list, "目录大纲") { showTocDialog() })
        topBar.addView(UiKit.iconBtn(this, R.drawable.ic_search, "文档内查找") { toggleSearchBar() })
        topBar.addView(UiKit.iconBtn(this, R.drawable.ic_text_size, "字号与阅读主题") { showAppearancePopup(it) })

        modeBtn = UiKit.pillText(this, "编辑") { cycleMode() }.apply {
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = UiKit.dp(this@MarkdownActivity, 6f)
                marginEnd = UiKit.dp(this@MarkdownActivity, 4f)
            }
            layoutParams = lp
        }
        topBar.addView(modeBtn)
        topBar.addView(command("文件", click = ::showActionMenu))
        rootLayout.addView(topBar)

        rootLayout.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this@MarkdownActivity, 1f))
            setBackgroundColor(UiKit.color(this@MarkdownActivity, R.color.bar_line))
        })

        // Collapsible Search Bar
        searchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(UiKit.color(this@MarkdownActivity, R.color.bar))
            setPadding(UiKit.dp(this@MarkdownActivity, 14f), UiKit.dp(this@MarkdownActivity, 6f), UiKit.dp(this@MarkdownActivity, 10f), UiKit.dp(this@MarkdownActivity, 6f))
            visibility = View.GONE
        }
        searchInput = EditText(this).apply {
            hint = "在文档中查找关键词..."
            isSingleLine = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(UiKit.color(this@MarkdownActivity, R.color.icon))
            setHintTextColor(UiKit.color(this@MarkdownActivity, R.color.icon_dim))
            background = UiKit.roundBg(UiKit.color(this@MarkdownActivity, R.color.desk), UiKit.dpF(this@MarkdownActivity, 8f))
            setPadding(UiKit.dp(this@MarkdownActivity, 12f), UiKit.dp(this@MarkdownActivity, 6f), UiKit.dp(this@MarkdownActivity, 12f), UiKit.dp(this@MarkdownActivity, 6f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    performSearch(s?.toString() ?: "")
                }
            })
        }
        searchCountTv = TextView(this).apply {
            text = "0/0"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(UiKit.color(this@MarkdownActivity, R.color.icon_dim))
            setPadding(UiKit.dp(this@MarkdownActivity, 10f), 0, UiKit.dp(this@MarkdownActivity, 8f), 0)
        }
        val prevBtn = UiKit.pillText(this, "上一个") { jumpSearch(-1) }
        val nextBtn = UiKit.pillText(this, "下一个") { jumpSearch(1) }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = UiKit.dp(this@MarkdownActivity, 6f)
            }
        }
        val closeSearch = UiKit.iconBtn(this, R.drawable.ic_close, "关闭查找", sizeDp = 34f, padDp = 6f) {
            toggleSearchBar()
        }
        searchBar.addView(searchInput)
        searchBar.addView(searchCountTv)
        searchBar.addView(prevBtn)
        searchBar.addView(nextBtn)
        searchBar.addView(closeSearch)
        rootLayout.addView(searchBar)

        // Content Area (Editor + Reader)
        contentRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        // Editor pane
        editScroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        editorEt = EditText(this).apply {
            gravity = Gravity.TOP or Gravity.START
            background = null
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.35f)
            setPadding(UiKit.dp(this@MarkdownActivity, 24f), UiKit.dp(this@MarkdownActivity, 20f), UiKit.dp(this@MarkdownActivity, 24f), UiKit.dp(this@MarkdownActivity, 60f))
            hint = "在这里输入 Markdown 内容..."
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    contentText = s?.toString() ?: ""
                    parsed = null
                    dirty = true
                    if (mode == Mode.SPLIT) {
                        App.main.removeCallbacks(renderDebounce)
                        App.main.postDelayed(renderDebounce, 220)
                    }
                }
            })
        }
        editScroll.addView(editorEt)

        splitDivider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(UiKit.dp(this@MarkdownActivity, 1f), ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(UiKit.color(this@MarkdownActivity, R.color.bar_line))
        }

        // Reader pane (centered paper column for comfortable tablet reading)
        readScroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val readCenterWrap = FrameLayout(this).apply {
            setPadding(UiKit.dp(this@MarkdownActivity, 18f), UiKit.dp(this@MarkdownActivity, 16f), UiKit.dp(this@MarkdownActivity, 18f), UiKit.dp(this@MarkdownActivity, 32f))
        }
        readPaper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            elevation = UiKit.dpF(this@MarkdownActivity, 2f)
            setPadding(UiKit.dp(this@MarkdownActivity, 32f), UiKit.dp(this@MarkdownActivity, 28f), UiKit.dp(this@MarkdownActivity, 32f), UiKit.dp(this@MarkdownActivity, 48f))
            val maxW = UiKit.dp(this@MarkdownActivity, 780f)
            val screenW = resources.displayMetrics.widthPixels - UiKit.dp(this@MarkdownActivity, 36f)
            layoutParams = FrameLayout.LayoutParams(minOf(maxW, screenW), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL)
        }
        previewTv = TextView(this).apply {
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.45f)
            movementMethod = UiKit.selectableLinkMovementMethod(this@MarkdownActivity)
        }
        readPaper.addView(previewTv)
        readCenterWrap.addView(readPaper)
        readScroll.addView(readCenterWrap)

        contentRow.addView(editScroll)
        contentRow.addView(splitDivider)
        contentRow.addView(readScroll)
        rootLayout.addView(contentRow)
        UiKit.applySystemBarInsets(rootLayout, includeIme = true)
        setContentView(rootLayout)
    }

    private fun cycleMode() {
        val wide = resources.displayMetrics.widthPixels / resources.displayMetrics.density >= 680f
        val next = when (mode) {
            Mode.READ -> if (wide) Mode.SPLIT else Mode.EDIT
            Mode.SPLIT -> Mode.EDIT
            Mode.EDIT -> Mode.READ
        }
        applyMode(next)
    }

    private fun applyMode(m: Mode) {
        if (mode != Mode.READ && m == Mode.READ) {
            saveIfNeeded()
            renderMarkdown()
        }
        mode = m
        when (m) {
            Mode.READ -> {
                editScroll.visibility = View.GONE
                splitDivider.visibility = View.GONE
                readScroll.visibility = View.VISIBLE
                modeBtn.text = if (resources.displayMetrics.widthPixels / resources.displayMetrics.density >= 680f) "分屏编辑" else "编辑"
            }
            Mode.SPLIT -> {
                editScroll.visibility = View.VISIBLE
                splitDivider.visibility = View.VISIBLE
                readScroll.visibility = View.VISIBLE
                modeBtn.text = "纯编辑"
                renderMarkdown()
            }
            Mode.EDIT -> {
                editScroll.visibility = View.VISIBLE
                splitDivider.visibility = View.GONE
                readScroll.visibility = View.GONE
                modeBtn.text = "阅读预览"
            }
        }
        // adjust paper width when switching between split and full
        val lp = readPaper.layoutParams as FrameLayout.LayoutParams
        val maxW = UiKit.dp(this, 780f)
        val avail = (if (m == Mode.SPLIT) resources.displayMetrics.widthPixels / 2 else resources.displayMetrics.widthPixels) - UiKit.dp(this, 36f)
        lp.width = minOf(maxW, avail.coerceAtLeast(UiKit.dp(this, 260f)))
        readPaper.layoutParams = lp
    }

    private fun applyTheme() {
        val th = themes[themeIdx]
        val scale = Prefs.mdFontScale.coerceIn(0.75f, 1.8f)
        rootLayout.setBackgroundColor(UiKit.color(this, R.color.bar))
        contentRow.setBackgroundColor(th.outerBg)
        readScroll.setBackgroundColor(th.outerBg)
        readPaper.background = UiKit.roundBg(th.paperBg, UiKit.dpF(this, 10f))
        previewTv.setTextColor(th.textColor)
        previewTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f * scale)
        editScroll.setBackgroundColor(th.paperBg)
        editorEt.setTextColor(th.textColor)
        editorEt.setHintTextColor(0x88888888.toInt())
        editorEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f * scale)
    }

    private fun renderMarkdown() {
        App.main.removeCallbacks(renderDebounce)
        searchMatches.clear()
        searchSpans.clear()
        val spanned = parsed ?: markwon.toMarkdown(contentText.ifBlank {
            "*（空白文档，点击右上角编辑开始撰写）*"
        }).also { parsed = it }
        if (searchQuery.isNotEmpty()) {
            val s = SpannableString(spanned)
            val fullText = s.toString()
            var idx = fullText.indexOf(searchQuery, 0, ignoreCase = true)
            while (idx >= 0) {
                searchMatches.add(idx)
                idx = fullText.indexOf(searchQuery, idx + searchQuery.length, ignoreCase = true)
            }
            searchCursor = if (searchMatches.isEmpty()) -1 else searchCursor.coerceIn(0, searchMatches.lastIndex)
            searchMatches.forEachIndexed { i, pos ->
                val end = (pos + searchQuery.length).coerceAtMost(s.length)
                if (pos in 0 until end) {
                    val bg = if (i == searchCursor) 0xFFFF9800.toInt() else 0x88FFE14D.toInt()
                    val span = BackgroundColorSpan(bg)
                    searchSpans.add(span)
                    s.setSpan(span, pos, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            markwon.setParsedMarkdown(previewTv, s)
            updateSearchLabel()
        } else {
            markwon.setParsedMarkdown(previewTv, spanned)
            searchCursor = -1
            updateSearchLabel()
        }
    }

    // ========================================================================= TOC & Search

    private fun extractHeadings(): List<Heading> {
        val out = ArrayList<Heading>()
        var inCode = false
        val heading = Regex("^(#{1,6})\\s+(.+?)\\s*#*$")
        val markup = Regex("[*_`~\\[\\]]")
        for (raw in contentText.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("```") || line.startsWith("~~~")) { inCode = !inCode; continue }
            if (inCode || !line.startsWith('#')) continue
            val m = heading.find(line)
            if (m != null) {
                val lvl = m.groupValues[1].length
                val clean = m.groupValues[2].replace(markup, "").trim()
                if (clean.isNotEmpty()) out.add(Heading(lvl, clean))
            }
        }
        return out
    }

    private fun showTocDialog() {
        val headings = extractHeadings()
        if (headings.isEmpty()) {
            Toast.makeText(this, "文档中未找到标题（# / ## / ###）", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = headings.map { h -> "  ".repeat((h.level - 1).coerceAtLeast(0)) + (if (h.level == 1) "▪ " else "· ") + h.title }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("目录大纲")
            .setItems(labels) { _, which ->
                if (mode == Mode.EDIT) applyMode(Mode.READ)
                scrollToHeading(headings, which)
            }
            .show()
    }

    private fun scrollToHeading(headings: List<Heading>, targetIdx: Int) {
        val full = previewTv.text.toString()
        var from = 0
        var targetOff = -1
        for (i in 0..targetIdx) {
            val title = headings[i].title
            // Prefer standalone heading line match over inline paragraph substring
            var pos = -1
            var cursor = from
            while (cursor < full.length) {
                val nl = full.indexOf('\n', cursor)
                val end = if (nl < 0) full.length else nl
                if (full.substring(cursor, end).trim() == title) {
                    pos = cursor
                    break
                }
                cursor = if (nl < 0) full.length else nl + 1
            }
            if (pos < 0) pos = full.indexOf(title, from)
            if (pos >= 0) {
                targetOff = pos
                from = pos + title.length
            }
        }
        if (targetOff >= 0) scrollToTextOffset(targetOff)
    }

    private fun scrollToTextOffset(offset: Int) {
        previewTv.post {
            val layout = previewTv.layout ?: return@post
            val line = layout.getLineForOffset(offset.coerceIn(0, previewTv.text.length))
            val y = (layout.getLineTop(line) + readPaper.paddingTop).coerceAtLeast(0)
            readScroll.smoothScrollTo(0, y)
        }
    }

    private fun toggleSearchBar() {
        if (searchBar.visibility == View.VISIBLE) {
            searchBar.visibility = View.GONE
            searchInput.setText("")
        } else {
            if (mode == Mode.EDIT) applyMode(Mode.READ)
            searchBar.visibility = View.VISIBLE
            searchInput.requestFocus()
        }
    }

    private fun performSearch(q: String) {
        searchQuery = q.trim()
        searchCursor = 0
        renderMarkdown()
        if (searchMatches.isNotEmpty()) scrollToTextOffset(searchMatches[0])
    }

    private fun jumpSearch(delta: Int) {
        if (parsed == null) renderMarkdown()
        if (searchMatches.isEmpty()) return
        val previous = searchCursor
        searchCursor = (searchCursor + delta + searchMatches.size) % searchMatches.size
        val shown = previewTv.text
        if (shown is Spannable && searchSpans.size == searchMatches.size) {
            fun highlight(i: Int, color: Int) {
                val pos = searchMatches[i]
                shown.removeSpan(searchSpans[i])
                val span = BackgroundColorSpan(color)
                searchSpans[i] = span
                shown.setSpan(span, pos, pos + searchQuery.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (previous != searchCursor) {
                highlight(previous, 0x88FFE14D.toInt())
                highlight(searchCursor, 0xFFFF9800.toInt())
            }
            updateSearchLabel()
        } else renderMarkdown()
        searchMatches.getOrNull(searchCursor)?.let { scrollToTextOffset(it) }
    }

    private fun updateSearchLabel() {
        searchCountTv.text = if (searchMatches.isEmpty()) "0/0" else "${searchCursor + 1}/${searchMatches.size}"
    }

    // ========================================================================= Appearance & Export

    private fun showAppearancePopup(anchor: View) {
        activePopup?.dismiss()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumWidth = UiKit.dp(this@MarkdownActivity, 250f)
        }
        val lbl = TextView(this).apply {
            text = "字体缩放：${(Prefs.mdFontScale * 100).roundToInt()}%"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(UiKit.color(this@MarkdownActivity, R.color.icon))
        }
        val sb = SeekBar(this).apply {
            max = 85
            progress = ((Prefs.mdFontScale - 0.75f) * 100f).roundToInt().coerceIn(0, 85)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    Prefs.mdFontScale = 0.75f + p / 100f
                    lbl.text = "字体缩放：${(Prefs.mdFontScale * 100).roundToInt()}%"
                    applyTheme()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        box.addView(lbl)
        box.addView(sb)

        box.addView(TextView(this).apply {
            text = "阅读背景"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(UiKit.color(this@MarkdownActivity, R.color.icon))
            setPadding(0, UiKit.dp(this@MarkdownActivity, 10f), 0, UiKit.dp(this@MarkdownActivity, 6f))
        })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val dots = ArrayList<ColorDotView>()
        themes.forEachIndexed { idx, th ->
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val dot = ColorDotView(this, 34f).apply {
                dotColor = th.paperBg
                isPicked = idx == themeIdx
                setOnClickListener {
                    themeIdx = idx
                    Prefs.putInt("mdTheme", idx)
                    dots.forEachIndexed { i, d -> d.isPicked = i == themeIdx }
                    rebuildMarkwon()
                    applyTheme()
                    renderMarkdown()
                }
            }
            dots.add(dot)
            col.addView(dot)
            col.addView(TextView(this).apply {
                text = th.name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(UiKit.color(this@MarkdownActivity, R.color.icon_dim))
            })
            row.addView(col)
        }
        box.addView(row)

        val wrap = FrameLayout(this).apply {
            setPadding(UiKit.dp(this@MarkdownActivity, 16f), UiKit.dp(this@MarkdownActivity, 12f), UiKit.dp(this@MarkdownActivity, 16f), UiKit.dp(this@MarkdownActivity, 12f))
            background = UiKit.roundBg(UiKit.color(this@MarkdownActivity, R.color.bar), UiKit.dpF(this@MarkdownActivity, 14f), UiKit.color(this@MarkdownActivity, R.color.bar_line), UiKit.dp(this@MarkdownActivity, 1f))
            elevation = UiKit.dpF(this@MarkdownActivity, 8f)
            addView(box)
        }
        val pw = PopupWindow(wrap, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
        }
        activePopup = pw
        pw.showAsDropDown(anchor, -UiKit.dp(this, 100f), UiKit.dp(this, 6f))
    }

    private fun showActionMenu(anchor: View) {
        activePopup?.dismiss()
        activePopup = anchor.panel {
            section("文档")
            if (entryId == null) item("保存到书架", R.drawable.ic_save) { saveExternalToLibrary() }
            else item("查看关联位置", R.drawable.ic_link) { entryId?.let { Knowledge.backlinks(this@MarkdownActivity, it) } }
            item("转为可手写批注的笔记本", R.drawable.ic_pen) { convertToAnnotatableNotebook() }
            item("按标题生成思维导图", R.drawable.ic_map) {
                if (saveIfNeeded()) Knowledge.fromMarkdown(this@MarkdownActivity, entryId, docTitle, contentText)
            }
            section("分享")
            item("导出并分享 PDF", R.drawable.ic_pdf) { exportPdfAndShare() }
            item("分享 Markdown 原文", R.drawable.ic_share) { shareMarkdownSource() }
        }
    }

    private fun buildLightMarkwonForPdf(): Markwon {
        val d = resources.displayMetrics.density
        return Markwon.builder(this)
            .usePlugin(TablePlugin.create(this))
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(TaskListPlugin.create(this))
            .usePlugin(LinkifyPlugin.create())
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(builder: MarkwonTheme.Builder) {
                    builder
                        .linkColor(0xFF2563EB.toInt())
                        .codeBackgroundColor(0xFFF3F4F6.toInt())
                        .codeBlockBackgroundColor(0xFFF3F4F6.toInt())
                        .codeBlockMargin((8 * d).toInt())
                        .blockQuoteColor(0xFF3D6BF5.toInt())
                }
            })
            .build()
    }

    private fun convertToAnnotatableNotebook() {
        saveIfNeeded()
        Toast.makeText(this, "正在生成手写批注笔记本…", Toast.LENGTH_SHORT).show()
        val rendered = buildLightMarkwonForPdf().toMarkdown(contentText.ifBlank { "# $docTitle" })
        val pdfDensity = resources.displayMetrics.density
        val parentId = entryId?.let { Repo.get(it)?.parentId }
        val nbTitle = "$docTitle（批注）"
        App.bg {
            val id = newId()
            val dir = Repo.notebookDir(id).apply { mkdirs() }
            try {
                val pdf = File(dir, "source.pdf")
                Exporter.exportMarkdownToPdf(rendered, pdf, pdfDensity)
                val entry = Repo.createFromPdfFile(id, pdf, nbTitle, parentId)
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

    private fun exportPdfAndShare() {
        saveIfNeeded()
        Toast.makeText(this, "正在导出 PDF…", Toast.LENGTH_SHORT).show()
        val rendered = buildLightMarkwonForPdf().toMarkdown(contentText.ifBlank { "# $docTitle" })
        val pdfDensity = resources.displayMetrics.density
        App.bg {
            try {
                val f = File(Exporter.exportDir(this), Exporter.safeFileName(docTitle, "pdf"))
                Exporter.exportMarkdownToPdf(rendered, f, pdfDensity)
                App.ui { if (!isFinishing && !isDestroyed) Exporter.shareFile(this, f, "application/pdf", "分享 PDF 文档") }
            } catch (e: Exception) {
                e.printStackTrace()
                App.ui { if (!isFinishing && !isDestroyed) Toast.makeText(this, "导出 PDF 失败", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun shareMarkdownSource() {
        saveIfNeeded()
        val snap = contentText
        val title = docTitle
        App.bg {
            try {
                val f = File(Exporter.exportDir(this), Exporter.safeFileName(title, "md"))
                Repo.atomicWrite(f, snap.toByteArray(Charsets.UTF_8))
                App.ui { if (!isFinishing && !isDestroyed) Exporter.shareFile(this, f, "text/markdown", "分享 Markdown 文档") }
            } catch (e: Exception) {
                e.printStackTrace()
                App.ui { if (!isFinishing && !isDestroyed) Toast.makeText(this, "分享失败：${e.message}", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun saveExternalToLibrary(): Boolean {
        return try {
            val entry = Repo.createMarkdown(docTitle, null, contentText)
            entryId = entry.id
            dirty = false
            Toast.makeText(this, "已保存到书架", Toast.LENGTH_SHORT).show()
            true
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(this, "保存失败：${e.message}", Toast.LENGTH_SHORT).show()
            false
        }
    }

    private fun requestExit() {
        if (entryId == null && dirty) {
            AlertDialog.Builder(this)
                .setTitle("保存修改？")
                .setMessage("这是外部打开的 Markdown 文件，你的修改尚未保存到书架。")
                .setPositiveButton("保存到书架并退出") { _, _ ->
                    if (saveExternalToLibrary()) finish()
                }
                .setNegativeButton("放弃修改") { _, _ -> finish() }
                .setNeutralButton("取消", null)
                .show()
            return
        }
        if (saveIfNeeded()) finish()
    }

    private fun saveIfNeeded(): Boolean {
        val id = entryId ?: return true
        if (!dirty) return true
        return try {
            check(Repo.getActive(id)?.type == EntryType.MARKDOWN) { "书架中没有这份文档" }
            Repo.atomicWrite(Repo.mdFile(id), contentText.toByteArray(Charsets.UTF_8))
            Repo.touch(id)
            dirty = false
            true
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(this, "保存失败：${e.message}", Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun promptRename() {
        val id = entryId ?: return
        val edit = EditText(this).apply {
            setText(docTitle); setSelection(text.length); isSingleLine = true
        }
        val wrap = FrameLayout(this).apply {
            setPadding(UiKit.dp(this@MarkdownActivity, 20f), UiKit.dp(this@MarkdownActivity, 12f), UiKit.dp(this@MarkdownActivity, 20f), 0)
            addView(edit)
        }
        AlertDialog.Builder(this)
            .setTitle("重命名文档")
            .setView(wrap)
            .setPositiveButton("确定") { _, _ ->
                val n = edit.text.toString().trim()
                if (n.isNotEmpty()) {
                    docTitle = n
                    titleTv.text = n
                    Repo.rename(id, n)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
