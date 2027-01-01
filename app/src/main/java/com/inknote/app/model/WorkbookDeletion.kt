package com.inknote.app.model

import org.json.JSONArray
import org.json.JSONObject

internal class WorkbookDeletion private constructor(
    private val page:Page, private val before:JSONObject, private val after:JSONObject
) {
    fun apply(undo:Boolean) {
        val state=read(page)
        val values=if(undo) before else after
        for(key in listOf("wrongOwner","wrongSource",REMOVED)) {
            if(values.has(key)) state.put(key,values.get(key)) else state.remove(key)
        }
        page.layerState=if(state.length()==0) "" else state.toString()
    }

    companion object {
        private const val REMOVED="wrongRemoved"
        private fun read(page:Page)=runCatching { JSONObject(page.layerState) }.getOrElse { JSONObject() }

        fun removed(owner:String,pages:List<Page>):Set<String> = buildSet {
            for(page in pages) {
                if(!page.layerState.contains(REMOVED)) continue
                val state=read(page)
                if(state.optString("wrongOwner")!=owner) continue
                val ids=state.optJSONArray(REMOVED) ?: continue
                for(i in 0 until ids.length()) add(ids.getString(i))
            }
        }

        fun restore(owner:String,pages:List<Page>,key:String) {
            for(page in pages) {
                if(!page.layerState.contains(REMOVED)) continue
                val state=read(page)
                if(state.optString("wrongOwner")!=owner) continue
                val ids=state.optJSONArray(REMOVED) ?: continue
                for(i in ids.length()-1 downTo 0) if(ids.optString(i)==key) ids.remove(i)
                if(ids.length()==0) state.remove(REMOVED)
                page.layerState=state.toString()
            }
        }

        fun prepare(owner:String,deleted:List<Page>,kept:List<Page>):WorkbookDeletion? {
            val source=wrongBookSource(owner,deleted) ?: return null
            val keys=removed(owner,deleted).toMutableSet()
            fun key(page:Page):String? {
                if(!page.layerState.contains("wrongItem")) return null
                val state=read(page)
                return state.optString("wrongItem").takeIf { it.isNotBlank() && state.optString("wrongOwner")==owner }
            }
            deleted.mapNotNullTo(keys,::key)
            val target=kept.firstOrNull { it.layerState.contains(REMOVED) && read(it).optString("wrongOwner")==owner }
                ?: kept.firstOrNull { key(it)!=null } ?: kept.first()
            keys.addAll(removed(owner,listOf(target)))
            for(page in kept) key(page)?.let(keys::remove)
            val after=JSONObject().put("wrongOwner",owner).put("wrongSource",source)
            if(keys.isNotEmpty()) after.put(REMOVED,JSONArray(keys))
            return WorkbookDeletion(target,read(target),after)
        }
    }
}
