package com.inknote.app.ui

import android.app.Activity
import android.text.TextUtils
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import com.inknote.app.R
import com.inknote.app.ink.InkCanvasView
import org.json.JSONObject

@android.annotation.SuppressLint("ViewConstructor")
internal class ReadingTools(
    private val activity: Activity,
    private val canvas: InkCanvasView,
    private val save: () -> Boolean,
    private val focus: (JSONObject) -> Unit
) : LinearLayout(activity) {
    private fun dp(v: Int) = UiKit.dp(activity, v.toFloat())
    private var origin: InkCanvasView.ViewPosition? = null
    private var query = ""
    private var hits = emptyList<JSONObject>()
    private var at = 0
    private val results = LinearLayout(activity).apply {
        visibility = GONE
        gravity = Gravity.CENTER_VERTICAL
        elevation = dp(3).toFloat()
        background = UiKit.roundBg(UiKit.color(activity, R.color.bar), dp(16).toFloat(),
            UiKit.color(activity,R.color.bar_line),dp(1))
        setPadding(dp(2),dp(1),dp(2),dp(1))
    }
    private val label = UiKit.pillText(activity, "") { search() }.apply {
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(4),0,dp(4),0)
    }
    private val count = UiKit.pillText(activity, "") { search() }.apply {
        setPadding(dp(2),0,dp(2),0)
        setTextColor(UiKit.color(activity, R.color.brand))
        isSingleLine = true
    }
    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        layoutParams = FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(8)
        }
        results.addView(UiKit.iconBtn(activity, R.drawable.ic_back, "上一个搜索结果",34f,8f) { step(-1) })
        results.addView(label, LayoutParams(0,-2,1f))
        results.addView(count)
        results.addView(UiKit.iconBtn(activity, R.drawable.ic_back, "下一个搜索结果",34f,8f) { step(1) }
            .apply { rotation=180f })
        results.addView(UiKit.iconBtn(activity, R.drawable.ic_close, "关闭搜索结果",34f,8f) { closeSearch() })
        addView(results, LayoutParams(dp(328),-2))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec)
        if (available > 0) results.layoutParams.width = minOf(dp(328), available)
        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
    }

    fun search() {
        val book = canvas.notebook ?: return
        if (canvas.inputInProgress || !save()) return
        ContentSearch.dialog(activity,query,book.id) { term, matches, index ->
            if (!isAttachedToWindow) return@dialog
            if (hits.isEmpty()) origin = canvas.viewPosition()
            query = term
            hits = matches
            at = index
            label.text = term
            label.contentDescription = "重新搜索 $term"
            results.visibility = VISIBLE
            step(0)
        }
    }

    private fun step(delta: Int) {
        if (hits.isEmpty() || canvas.inputInProgress) return
        canvas.clearSelection()
        at = (at + delta + hits.size) % hits.size
        count.text = activity.getString(R.string.search_result_position,at+1,hits.size)
        focus(hits[at])
    }

    fun closeSearch(): Boolean {
        if (hits.isEmpty()) return false
        hits = emptyList()
        results.visibility = GONE
        return true
    }

    fun remember() {
        canvas.clearSelection()
        closeSearch()
        origin = canvas.viewPosition()
    }

    fun jump(index: Int) {
        if (index !in 0 until canvas.pageCount || canvas.inputInProgress) return
        if (index != canvas.currentPageIndex()) remember()
        canvas.scrollToPage(index)
    }

    fun returnLabel(): String? {
        val target = origin ?: return null
        val index = canvas.notebook?.pages?.indexOfFirst { it.id == target.pageId } ?: return null
        return when {
            index < 0 -> null
            canvas.isInfinite -> "回到刚才的位置"
            else -> "回到第 ${index+1} 页"
        }
    }

    fun exchangeOrigins(other: ReadingTools) {
        closeSearch()
        other.closeSearch()
        val previous = origin
        origin = other.origin
        other.origin = previous
    }

    fun goBack() {
        if (canvas.inputInProgress) return
        canvas.clearSelection()
        closeSearch()
        if (returnLabel() == null) Toast.makeText(activity,"原页面已移除",Toast.LENGTH_SHORT).show()
        else canvas.restorePosition(origin)
        origin = null
    }
}
