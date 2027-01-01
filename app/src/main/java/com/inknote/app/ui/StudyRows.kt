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

internal class StudyRows(
    private val host:Activity,
    labels:List<String>,
    private val files:List<File?>,
    private val action:((Int)->String?)?=null,
    private val explanation:((Int)->String?)?=null,
    private val onExplain:((Int)->Unit)?=null,
    private val preservePageNumbers:Boolean=false,
    private val act:((Int)->Unit)?=null
) : ArrayAdapter<String>(host,android.R.layout.simple_list_item_1,labels) {
    private fun dp(v:Int)=UiKit.dp(host,v.toFloat())
    private val compact=host.resources.configuration.screenWidthDp<520
    private inner class Row: LinearLayout(host) {
        val image=ImageView(host)
        private val truncate=if(preservePageNumbers) TextUtils.TruncateAt.MIDDLE else TextUtils.TruncateAt.END
        val title=TextView(host).apply { textSize=16f; maxLines=1; ellipsize=truncate }
        val summary=TextView(host).apply { textSize=13f; maxLines=1; ellipsize=truncate }
        private fun control()=host.pill("") {}.apply {
            isFocusable=false
            setTextColor(UiKit.color(host,com.inknote.app.R.color.brand))
            background=UiKit.rippleRound(host,UiKit.color(host,com.inknote.app.R.color.tool_sel),10f)
        }
        val button=action?.let { control() }
        val explain=explanation?.let { control() }
        init {
            gravity=Gravity.CENTER_VERTICAL
            val inset=dp(if(compact) 12 else 22)
            setPadding(inset,dp(8),inset,dp(8))
            minimumHeight=dp(52)
            addView(image,LayoutParams(dp(if(compact) 58 else 96),dp(54)).apply { marginEnd=dp(if(compact) 8 else 14) })
            addView(LinearLayout(host).apply {
                orientation=VERTICAL
                addView(title)
                addView(summary)
            },LayoutParams(0,-2,1f))
            if(button!=null) addView(LinearLayout(host).apply {
                orientation=if(compact) VERTICAL else HORIZONTAL
                if(explain!=null) addView(explain,LayoutParams(-2,dp(42)).apply {
                    if(compact) bottomMargin=dp(4) else marginEnd=dp(6)
                })
                addView(button,LayoutParams(-2,dp(42)))
            },LayoutParams(-2,-2).apply { marginStart=dp(8) })
        }
    }
    override fun getView(position:Int,convertView:View?,parent:ViewGroup):View {
        val view=convertView as? Row ?: Row()
        val label=getItem(position).orEmpty()
        fun bind(button:TextView?,name:String?,click:((Int)->Unit)?) {
            if(button==null) return
            button.visibility=if(name==null) View.GONE else View.VISIBLE
            button.text=name
            button.contentDescription=name+" · "+label.substringBefore('\n')
            button.setOnClickListener { click?.invoke(position) }
        }
        bind(view.button,action?.invoke(position),act)
        bind(view.explain,explanation?.invoke(position),onExplain)
        view.title.text=label.substringBefore('\n')
        view.summary.text=label.substringAfter('\n',"")
        view.summary.visibility=if(view.summary.text.isEmpty()) View.GONE else View.VISIBLE
        view.title.setTypeface(null,if(view.summary.text.isEmpty()) Typeface.NORMAL else Typeface.BOLD)
        val file=files.getOrNull(position)
        val image=view.image
        image.visibility=if(file==null) View.GONE else View.VISIBLE
        if(image.tag!=file || image.drawable==null) {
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
