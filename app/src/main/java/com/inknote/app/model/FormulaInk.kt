package com.inknote.app.model

import kotlin.math.*

internal object FormulaInk {
    private class Mark(val paths: List<FloatArray>) {
        var left = Float.POSITIVE_INFINITY
        var top = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        val w get() = right-left
        val h get() = bottom-top
        val x get() = (left+right)/2
        val y get() = (top+bottom)/2
        val flat get() = w > 0 && h < w*.22f

        init {
            for (path in paths) for (i in path.indices step 2) {
                left = min(left,path[i])
                right = max(right,path[i])
                top = min(top,path[i+1])
                bottom = max(bottom,path[i+1])
            }
        }

        fun sample(): FloatArray {
            val size = max(w,h).coerceAtLeast(.001f)
            val sx = 1f / (w*.65f+size*.35f)
            val sy = 1f / (h*.65f+size*.35f)
            val result = ArrayList<Float>()
            for (p in paths) {
                if (result.size >= 384) break
                var u = (p[0]-x)*sx
                var v = (p[1]-y)*sy
                result.add(u)
                result.add(v)
                for (i in 2 until p.size step 2) {
                    if (result.size >= 384) break
                    val endX = (p[i]-x)*sx
                    val endY = (p[i+1]-y)*sy
                    val n = (hypot(endX-u,endY-v)*15).roundToInt()
                    if (n == 0) continue
                    for (j in 1..n) {
                        result.add(u+(endX-u)*j/n)
                        result.add(v+(endY-v)*j/n)
                    }
                    u = endX
                    v = endY
                }
            }
            return result.toFloatArray()
        }
    }

    private data class Glyph(val symbol: String, val points: FloatArray)
    private data class Token(val mark: Mark, val choices: List<String>)
    private val templates = buildList {
        fun draw(symbol: String, vararg samples: String) {
            for (sample in samples) {
                val paths = sample.split('/').map { part ->
                    val digits = part.filter(Char::isDigit)
                    FloatArray(digits.length) { digits[it].digitToInt().toFloat() }
                }
                add(Glyph(symbol,Mark(paths).sample()))
            }
        }
        draw("0","40 11 03 06 18 39 59 78 86 83 71 50 30","20 01 09 69 61 40 20")
        draw("1","50 59","04 40 49","03 40 49 09 89","30 09")
        draw("2","02 20 50 71 73 09 89","03 11 30 61 63 55 09 79","02 30 61 63 18 09 19 28 49 79","00 70 09 79","02 30 50 62 54 16 07 18 39 88")
        draw("3","01 30 60 71 63 34 54 76 78 59 29 08","00 70 34 64 76 68 49 18","00 50 62 54 24 55 68 49 09")
        draw("4","50 06 86/60 69","10 06 86/60 59","60 06 86/60 69","00 06 76/70 79","50 06 76 60 69")
        draw("5","70 10 04 34 65 77 59 29 08","70 00 04 44 66 59 09","00 04 44 66 49 09/00 70")
        draw("6","60 22 04 07 19 49 68 66 54 24 05","60 30 12 05 08 29 59 67 65 44 15")
        draw("7","00 70 29","01 20 70 39/15 65","02 00 70 29")
        draw("8","44 12 20 50 72 44 06 08 29 59 78 76 44","50 20 02 14 65 77 68 39 18 06 14 63 71 50")
        draw("9","65 44 14 02 10 40 61 59 39","50 10 02 04 25 55 61 50 59","60 30 02 04 25 55 70 29")
        draw("x","00 99/90 09","01 31 59 89/90 60 28 09","10 49 89/80 09","00 99 55 90 09","01 20 42 56 78 98/91 80 62 37 18 09","00 21 44 29 09/90 71 54 69 89")
        draw("y","00 15 35 64 80 59 29","00 45/90 09","00 24 55 72/80 59 39 18","00 14 35 55 70 59 29 18")
        draw("+","05 95/50 59","04 94/60 49")
        draw("=","00 90/04 94","00 90/06 96")
        draw("-","05 95")
        draw("/","70 09","90 09")
        draw("^","04 40 84","08 40 88")
        draw("(","40 12 04 07 29","40 04 07 39","30 12 08 29")
        draw(")","00 22 34 37 19","00 44 47 19","00 22 38 19")
        draw("π","02 92/32 19/72 78 99","00 90/20 29/70 79","30 09/70 68 89/01 90")
        draw("a","65 62 40 11 04 07 18 48 62 69 89","61 20 02 05 27 47 62 60 59")
        draw("e","04 54 73 61 40 11 04 07 28 59 87","05 55 73 61 30 12 06 28 59 78")
        draw("s","71 40 11 02 13 65 76 68 49 08","60 21 03 14 66 58 29 08")
        draw("i","32 39/30 30","34 39/30 30")
        draw("n","09 01 06 23 40 61 79","09 00 03 31 50 72 79","00 09 13 41 62 69","10 07 34 52 63 69")
        draw("c","72 50 30 12 04 06 28 49 78","60 20 02 07 29 69")
        draw("t","40 38 59 78/03 73")
        draw("l","20 19 39","20 09")
        draw("g","60 20 02 04 25 55 60 69 39 18","60 21 04 25 54 70 59 29")
        draw("√","03 23 49 70 90","04 39 60 90","05 19 40 90")
        draw("*","05 95/10 89/90 19","50 59/02 98/92 08")
    }

    private fun distance(a: FloatArray,b: FloatArray): Float {
        var total = 0f
        for (i in a.indices step 2) {
            var best = Float.MAX_VALUE
            for (j in b.indices step 2) {
                val dx = a[i]-b[j]
                val dy = a[i+1]-b[j+1]
                best = min(best,dx*dx+dy*dy)
            }
            total += best
        }
        return total/a.size
    }

    private fun choices(m: Mark, height: Float): List<String> {
        if (max(m.h,m.w) < height*.16f) return listOf(".")
        if (m.flat && m.paths.size == 1) return listOf("-")
        if (m.paths.size == 1 && m.w in m.h*.4f..m.h*1.55f) {
            val p = m.paths.first()
            if ((p.indices step 2).all { i -> abs((p[i]-m.left)/m.w + (p[i+1]-m.top)/m.h - 1f) < .2f })
                return listOf("/","1")
        }
        if (m.w < m.h*.36f && m.paths.size == 1) {
            val path = m.paths.first()
            val a = path.first()
            val b = path[path.lastIndex-1]
            if (min(a,b)-m.left > m.h*.095f) return listOf("(","1")
            if (m.right-max(a,b) > m.h*.095f) return listOf(")","1")
            if (m.w < m.h*.2f) return listOf("1","l")
        }
        if (m.paths.size == 2 && m.paths.all { Mark(listOf(it)).flat }) return listOf("=")
        if (m.w < m.h*.27f && m.paths.size == 2) return listOf("i","1")
        if (m.paths.size == 2 && m.paths.all { Mark(listOf(it)).let { s -> s.w > .5f*m.w && s.h > .5f*m.h } }) {
            fun direction(p: FloatArray) = (p[p.size-2]-p[0])*(p.last()-p[1])
            if (direction(m.paths.first())*direction(m.paths.last()) < 0f) return listOf("x","*")
        }
        val p = m.sample()
        val scores = templates.map { it.symbol to distance(it.points,p)+distance(p,it.points) }
            .sortedBy { it.second }.distinctBy { it.first }
        val best = scores.first().second
        if (best > .063f) return listOf("?")
        return scores.take(4).filter { it.second <= best+.017f }.map { it.first }
    }

    private fun group(parts: List<Mark>, height: Float): List<Mark> {
        val groups = mutableListOf<Mark>()
        for (part in parts.sortedBy { it.left }) {
            val prev = groups.lastOrNull()
            if (prev != null) {
                val overlap = min(prev.right,part.right)-max(prev.left,part.left)
                val dot = min(max(prev.w,prev.h),max(part.w,part.h)) < height*.16f
                val stacked = prev.bottom < part.top || part.bottom < prev.top
                val join = if (dot) abs(prev.x-part.x) < height*.16f && stacked
                    else if (stacked) prev.flat && part.flat && overlap > .50f*max(prev.w,part.w)
                    else overlap >= 0 && (overlap > min(prev.w,part.w)*.38f ||
                        (prev.x in part.left..part.right || part.x in prev.left..prev.right))
                if (join) {
                    groups[groups.lastIndex] = Mark(prev.paths+part.paths)
                    continue
                }
            }
            groups.add(part)
        }
        return groups
    }

    private fun tokenize(parts: List<Mark>,depth: Int): List<Token> {
        val height = parts.maxOf { it.h }.coerceAtLeast(.001f)
        val remaining = parts.toMutableList()
        val tokens = mutableListOf<Token>()
        if (depth < 3) {
            for (bar in parts.filter { it.flat }.sortedByDescending { it.w }) {
                if (bar !in remaining) continue
                val above = remaining.filter { it !== bar && it.x in bar.left..bar.right && it.bottom < bar.y && it.w <= bar.w*1.2f }
                val below = remaining.filter { it !== bar && it.x in bar.left..bar.right && it.top > bar.y && it.w <= bar.w*1.2f }
                if (above.isEmpty() || below.isEmpty() || (above+below).all { it.flat }) continue
                val top = assemble(tokenize(above,depth+1))
                val bottom = assemble(tokenize(below,depth+1))
                val all = above+below+bar
                remaining.removeAll(all.toSet())
                tokens.add(Token(Mark(all.flatMap { it.paths }),listOf("(($top)/($bottom))")))
            }
            for (root in remaining.toList()) {
                if (root !in remaining || root.w < root.h*.7f || root.h < height*.5f) continue
                val line = root.paths.first()
                if (line.last() > root.top+root.h*.18f || line[line.lastIndex-1] < root.right-root.w*.1f) continue
                val under = remaining.filter {
                    it !== root && it.x in (root.left+root.w*.28f)..root.right && it.top > root.top && it.y <= root.bottom
                }
                if (under.isEmpty() || line[1] > root.y+root.h*.25f || line[1] < root.top+root.h*.13f) continue
                val value = assemble(tokenize(under,depth+1))
                val all = under+root
                remaining.removeAll(all.toSet())
                tokens.add(Token(Mark(all.flatMap { it.paths }),listOf("sqrt($value)")))
            }
        }
        return (tokens + group(remaining,height).map { Token(it,choices(it,height)) }).sortedBy { it.mark.left }
    }

    private val functions = Regex("s[i1l]n|c[0o]s|tan|[1l]n|[1l][0o]g|√")
    private val compactPower = Regex("""\^\(([0-9x])\)""")
    private val functionNames = listOf("sin","cos","tan","ln","log")
    private val simpleArgument = Regex("""(sin|cos|tan|ln|log|sqrt)([xπae]|[0-9]+)""")
    private fun assemble(tokens: List<Token>, change: Int = -1, alt: String = ""): String {
        val result = StringBuilder()
        var base: Mark? = null
        var raised = false
        for ((i,t) in tokens.withIndex()) {
            val char = if (i == change) alt else t.choices.first()
            val m = t.mark
            val ref = base
            val high = ref != null && m.bottom <= ref.top + ref.h*.59f && m.top < ref.top+ref.h*.15f && char !in listOf("=",")","^")
            if (high && !raised) {
                result.append("^(")
                raised = true
            } else if (!high && raised) {
                result.append(")")
                raised = false
            }
            result.append(char)
            if (!high) base = if (char in listOf("=","+","-","/","^","*","(",".")) null else m
        }
        if (raised) result.append(")")
        val raw = result.toString()
        val text = functions.replace(if (raw.startsWith("x=")) raw else raw.substringAfter('=')) {
            when (it.value.first()) {
                's' -> "sin"
                'c' -> "cos"
                't' -> "tan"
                '√' -> "sqrt"
                else -> if (it.value.length == 2) "ln" else "log"
            }
        }
        return simpleArgument.replace(text,"$1($2)").replace(compactPower,"^$1")
    }

    fun candidates(paths: List<FloatArray>): List<String> {
        require(paths.size in 1..96 && paths.all { p -> p.size in 2..8192 && p.size%2 == 0 && p.all { it.isFinite() } })
        val tokens = tokenize(paths.map { Mark(listOf(it)) },0).toMutableList()
        for (i in tokens.indices) {
            for (word in functionNames) {
                if (i + word.length > tokens.size || tokens[i].choices.first() !in listOf(word[0].toString(),"1")) continue
                val letters = word.map { if (it == 'o') "0" else it.toString() }
                if (letters.indices.count { tokens[i+it].choices.first() != letters[it] } > 1) continue
                if (!letters.indices.all { letters[it] in tokens[i+it].choices }) continue
                for (j in letters.indices) tokens[i+j] = tokens[i+j].copy(choices = listOf(letters[j]))
                break
            }
        }
        val main = assemble(tokens)
        if (main.startsWith("x=")) return listOf(main)
        val list = linkedSetOf<String>()
        fun offer(value: String) {
            if (value.isNotEmpty() && value.length <= 160 && value !in list && runCatching { FormulaParser(value).parse() }.isSuccess)
                list.add(value)
        }
        offer(main)
        for ((i,token) in tokens.withIndex()) for (alternative in token.choices.drop(1)) {
            if (list.size == 4) return list.toList()
            offer(assemble(tokens,i,alternative))
        }
        return list.toList().ifEmpty { listOf(main).filter { it.isNotBlank() } }
    }
}
