package com.inknote.app.ui

import android.app.Activity
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import com.inknote.app.ink.ImageCache
import java.io.File

/** Excerpts on the same page can have identical labels. Show a bounded preview
 * for each candidate, without exposing the answer in a review queue. */
internal class StudyRows(
    private val host:Activity,
    labels:List<String>,
    private val files:List<File?>
) : ArrayAdapter<String>(host,android.R.layout.simple_list_item_1,labels) {
    private fun dp(v:Int)=UiKit.dp(host,v.toFloat())
    private inner class Row: LinearLayout(host) {
        val image=ImageView(host)
        val title=TextView(host).apply { textSize=16f; maxLines=1; ellipsize=TextUtils.TruncateAt.END }
        val summary=TextView(host).apply { textSize=13f; maxLines=1; ellipsize=TextUtils.TruncateAt.END }
        init {
            gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(22),dp(8),dp(22),dp(8))
            minimumHeight=dp(52)
            addView(image,LayoutParams(dp(96),dp(54)).apply { marginEnd=dp(14) })
            addView(LinearLayout(host).apply {
                orientation=VERTICAL
                addView(title)
                addView(summary)
            },LayoutParams(0,-2,1f))
        }
    }
    override fun getView(position:Int,convertView:View?,parent:ViewGroup):View {
        val view=convertView as? Row ?: Row()
        val label=getItem(position).orEmpty()
        view.title.text=label.substringBefore('\n')
        view.summary.text=label.substringAfter('\n',"")
        view.summary.visibility=if(view.summary.text.isEmpty()) View.GONE else View.VISIBLE
        view.title.setTypeface(null,if(view.summary.text.isEmpty()) Typeface.NORMAL else Typeface.BOLD)
        val file=files.getOrNull(position)
        val image=view.image
        image.visibility=if(file==null) View.GONE else View.VISIBLE
        if(image.tag!=file) {
            image.tag=file
            image.setImageDrawable(null)
            if(file!=null) {
                val cached=ImageCache.getOrRequest(file,256f) {
                    if(!host.isDestroyed && image.tag==file) {
                        image.setImageBitmap(ImageCache.getOrRequest(file,256f) {})
                    }
                }
                if(cached!=null) image.setImageBitmap(cached)
            }
        }
        return view
    }
}
