package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.view.View
import com.google.android.material.snackbar.Snackbar
import org.json.JSONArray
import org.json.JSONObject

internal class ReviewRound(
    private val a:Activity,
    private val cards:List<Study.Card>,
    private val onFinish:()->Unit,
    private val results:IntArray=IntArray(cards.size) { PENDING },
    private val resumable:Boolean=cards.size>1
) {
    private data class Change(val index:Int,val before:Map<String,Long>,val after:Map<String,Long>,
                              val draft:ReviewSheet.Draft)
    private var last:Change?=null
    private var undoSaving=false
    private val drafts=mutableMapOf<Int,ReviewSheet.Draft>()
    val canUndo get()=last!=null

    fun start() {
        if(resumable) {
            val ids=JSONArray()
            for(card in cards) ids.put(identity(card))
            prefs(a).edit().putString("order",ids.toString()).putString("results",encoded()).apply()
        }
        turn()
    }

    fun takeDraft(index:Int)=drafts.remove(index)

    fun graded(index:Int,before:Map<String,Long>,draft:ReviewSheet.Draft) {
        val data=cards[index].data
        results[index]=data.getInt("lastGrade")
        last=Change(index,before,schedule(data),draft)
    }

    fun undo(index:Int?=null,draft:ReviewSheet.Draft?=null) {
        val change=last ?: return
        if(undoSaving) return
        undoSaving=true
        var replaced=false
        if(index!=null && draft!=null) drafts[index]=draft
        val card=cards[change.index]
        fun restore(data:JSONObject) {
            for(field in fields) {
                val value=change.before[field]
                if(value==null) data.remove(field) else data.put(field,value)
            }
        }
        Study.save(a,card,Study.Kind.REVIEW,failed={
            undoSaving=false
            if(replaced) last=null
            if(index==null) showSummary() else turn()
        },change={ data ->
            replaced=schedule(data)!=change.after
            check(!replaced)
            restore(data)
        }) {
            undoSaving=false
            last=null
            restore(card.data)
            results[change.index]=PENDING
            drafts[change.index]=change.draft
            if(index==null) start() else turn()
        }
    }

    private fun encoded()=buildString { for(value in results) append(('0'.code+value-PENDING).toChar()) }

    private fun turn() {
        if(a.isFinishing || a.isDestroyed) return
        val index=results.indexOf(PENDING)
        if(index<0) {
            if(resumable) prefs(a).edit().clear().apply()
            onFinish()
            showSummary()
            return
        }
        if(resumable) prefs(a).edit().putString("results",encoded()).apply()
        ReviewSheet.open(a,cards[index],index,cards.size,onExit=onFinish,round=this,
            onSkip=if(cards.size>1) ({ results[index]=SKIPPED; turn() }) else null) { turn() }
    }

    private fun showSummary() {
        if(a.isFinishing || a.isDestroyed) return
        if(cards.size==1) {
            if(!canUndo) return
            val home=(a as? AppearanceActivity)?.studyHome?.takeIf { it.isShowing }
            val root=(home?.window ?: a.window).findViewById<View>(android.R.id.content) ?: return
            val grade=listOf("忘记了","困难","一般","简单")[results.first()]
            Snackbar.make(root,"已评为「$grade」",6500).setAction("撤销评分") { undo() }.show()
            return
        }
        val counts=IntArray(4) { grade -> results.count { it==grade } }
        val weak=cards.filterIndexed { i,_ -> results[i] in 0..1 }
        val skipped=cards.filterIndexed { i,_ -> results[i]==SKIPPED }
        val summary=AlertDialog.Builder(a).setTitle("本轮已评 ${counts.sum()} / ${cards.size} 张")
            .setMessage("忘记了  ${counts[0]}     困难  ${counts[1]}\n一般  ${counts[2]}         简单  ${counts[3]}"+
                if(skipped.isNotEmpty()) "\n\n跳过 ${skipped.size} 张，复习时间不变。" else "")
            .setPositiveButton("完成",null)
        if(weak.isNotEmpty()) summary.setNeutralButton("再练需巩固的 ${weak.size} 张") { _,_ ->
            Study.practiceDeck(a,weak,onFinish)
        }
        lateinit var dialog:AlertDialog
        summary.setView(a.column().apply {
            if(skipped.isNotEmpty()) addView(a.pill("再看跳过的 ${skipped.size} 张") {
                dialog.dismiss()
                Study.practiceDeck(a,skipped,onFinish)
            },-1,-2)
            if(canUndo) addView(a.pill("撤销上次评分") { dialog.dismiss();undo() },-1,-2)
        })
        dialog=summary.show()
    }

    class Resume(private val cards:List<Study.Card>,private val results:IntArray) {
        val position=results.indexOf(PENDING)+1
        val size=cards.size
        fun start(a:Activity,done:()->Unit)=ReviewRound(a,cards,done,results.copyOf(),true).start()
    }

    companion object {
        private const val PENDING=-2
        private const val SKIPPED=-1
        private val fields=listOf("interval","due","lastGrade","lastReviewedAt")
        fun schedule(data:JSONObject)=fields.filter { data.has(it) }.associateWith { data.getLong(it) }

        private fun prefs(a:Activity)=a.getSharedPreferences("reviewRound",Context.MODE_PRIVATE)
        private fun identity(c:Study.Card)="${c.book}/${c.page}/${c.item}"

        fun resume(a:Activity,cards:List<Study.Card>):Resume? {
            val prefs=prefs(a)
            val order=prefs.getString("order",null) ?: return null
            val states=prefs.getString("results",null) ?: return null
            val ids=runCatching { JSONArray(order) }.getOrNull() ?: return null
            if(ids.length()!=states.length) return null
            val byId=cards.associateBy(::identity)
            val available=ArrayList<Study.Card>()
            val results=ArrayList<Int>()
            for(i in states.indices) {
                val card=byId[ids.optString(i)] ?: continue
                val value=states[i]-'0'+PENDING
                if(value !in PENDING..3) return null
                available.add(card)
                results.add(value)
            }
            return if(PENDING in results) Resume(available,results.toIntArray()) else null
        }
    }
}
