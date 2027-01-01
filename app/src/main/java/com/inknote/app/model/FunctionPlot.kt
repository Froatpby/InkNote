package com.inknote.app.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.*

internal fun numberLabel(value: Double): String {
    if (!value.isFinite()) return "无定义"
    if (value == 0.0) return "0"
    if (abs(value) >= 1e6 || abs(value) < 1e-4) return String.format(Locale.US, "%.3g", value)
    return String.format(Locale.US, "%.5f", value).trimEnd('0').trimEnd('.')
}

internal fun interface Formula {
    fun eval(x: Double, a: Double): Double
}

internal class FormulaParser(expression: String) {
    private val text = expression.lowercase(Locale.ROOT).filterNot(Char::isWhitespace)
        .replace('×','*').replace('÷','/').replace('−','-').replace("²","^2").replace("³","^3")
        .replace('（','(').replace('）',')').replace("π","pi").replace("√","sqrt")
        .removePrefix("y=").removePrefix("f(x)=")
    private var at = 0
    private var depth = 0
    var usesParameter = false
        private set
    private val next get() = text.getOrNull(at) ?: '\u0000'
    private fun eat(c: Char): Boolean {
        if (next != c) return false
        at++
        return true
    }
    fun parse(): Formula {
        require(text.isNotEmpty() && text.length <= 160) { "请输入不超过 160 个字符的函数" }
        val result = sum()
        require(at == text.length) { "请检查第 ${at+1} 个字符" }
        return result
    }
    private fun sum(): Formula {
        var left = product()
        while (next == '+' || next == '-') {
            val op = text[at++]
            val l = left
            val r = product()
            left = if (op == '+') Formula { x,a -> l.eval(x,a) + r.eval(x,a) }
                else Formula { x,a -> l.eval(x,a) - r.eval(x,a) }
        }
        return left
    }
    private fun product(): Formula {
        var left = signed()
        while (next == '*' || next == '/' || next == '(' || next in 'a'..'z') {
            val divide = eat('/')
            if (!divide) eat('*')
            val l = left
            val r = signed()
            left = if (divide) Formula { x,a -> l.eval(x,a) / r.eval(x,a) }
                else Formula { x,a -> l.eval(x,a) * r.eval(x,a) }
        }
        return left
    }
    private fun signed(): Formula {
        require(++depth <= 30) { "括号或幂的嵌套太多" }
        val f = when {
            eat('-') -> signed().let { t -> Formula { x,a -> -t.eval(x,a) } }
            eat('+') -> signed()
            else -> {
                val base = atom()
                if (eat('^')) {
                    val power = signed()
                    Formula { x,a -> base.eval(x,a).pow(power.eval(x,a)) }
                } else base
            }
        }
        depth--
        return f
    }
    private fun group(): Formula {
        require(eat('(')) { "函数参数需要加括号，例如 sin(x)" }
        val v = sum()
        require(eat(')')) { "缺少右括号" }
        return v
    }
    private fun atom(): Formula {
        if (next == '(') return group()
        if (next.isDigit() || next == '.') {
            val start = at
            while (next.isDigit() || next == '.') at++
            val value = text.substring(start, at).toDoubleOrNull()
            require(value != null && value.isFinite()) { "数字格式有误" }
            return Formula { _,_ -> value }
        }
        if (eat('x')) return Formula { x,_ -> x }
        if (next == 'a' && !text.startsWith("abs",at) && !text.startsWith("arc",at) &&
            !text.startsWith("asin",at) && !text.startsWith("acos",at) && !text.startsWith("atan",at)) {
            usesParameter = true
            at++
            return Formula { _,a -> a }
        }
        if (text.startsWith("pi",at)) { at += 2; return Formula { _,_ -> PI } }
        val start = at
        while (next in 'a'..'z') at++
        val name = text.substring(start,at)
        when (name) {
            "e" -> return Formula { _,_ -> E }
            "" -> error("需要数字、x 或函数")
        }
        val op: (Double) -> Double = when (name) {
            "sin" -> ::sin
            "cos" -> ::cos
            "tan" -> { u -> if (abs(cos(u)) < 1e-12) Double.NaN else tan(u) }
            "asin", "arcsin" -> ::asin
            "acos", "arccos" -> ::acos
            "atan", "arctan" -> ::atan
            "sqrt" -> ::sqrt
            "abs" -> ::abs
            "ln" -> ::ln
            "log", "lg" -> ::log10
            "exp" -> ::exp
            "floor" -> ::floor
            "ceil" -> ::ceil
            else -> error("暂不支持 $name")
        }
        val t = group()
        return Formula { x,a -> op(t.eval(x,a)) }
    }
}

internal data class PlotSpec(
    val lines: List<String> = listOf("a*sin(x)", "cos(x)"),
    val xmin: Double = -6.0, val xmax: Double = 6.0,
    val ymin: Double = -4.0, val ymax: Double = 4.0,
    val a: Double = 1.0, val grid: Boolean = true, val palette: Int = 0,
    val tangent: Double? = null, val from: Double? = null, val to: Double? = null,
    val showIntersections: Boolean = false
) {
    init {
        require(lines.size in 1..4) { "每行一个函数，最多 4 条" }
        require(listOf(xmin,xmax,ymin,ymax).all { abs(it) <= 100000.0 } &&
            xmax - xmin >= .001 && ymax - ymin >= .001) { "请检查坐标范围，最小跨度 0.001" }
        require(a in -5.0..5.0 && palette in 0..2) { "参数超出范围" }
        require(tangent == null || abs(tangent) <= 100000) { "切点坐标不能超过 ±100000" }
        require(from == null && to == null || from != null && to != null && from >= -100000 && to <= 100000 && from < to) {
            "请在 ±100000 内输入从小到大的积分区间"
        }
    }
    fun json() = JSONObject().put("kind","plot").put("lines",JSONArray(lines))
        .put("x1",xmin).put("x2",xmax).put("y1",ymin).put("y2",ymax)
        .put("a",a).put("grid",grid).put("palette",palette)
        .put("t",tangent).put("from",from).put("to",to).put("hits",showIntersections)
    companion object {
        fun read(o: JSONObject): PlotSpec {
            val values = o.getJSONArray("lines")
            require(values.length() in 1..4)
            return PlotSpec(List(values.length()) { values.getString(it) }, o.getDouble("x1"),o.getDouble("x2"),
                o.getDouble("y1"),o.getDouble("y2"),o.getDouble("a"),o.getBoolean("grid"),o.optInt("palette"),
                o.optDouble("t").takeIf { it.isFinite() },o.optDouble("from").takeIf { it.isFinite() },
                o.optDouble("to").takeIf { it.isFinite() },o.optBoolean("hits"))
        }
    }
}

internal class FunctionPlot(val spec: PlotSpec) {
    var usesParameter = false
        private set
    private val functions = spec.lines.mapIndexed { i, s ->
        try {
            val parser = FormulaParser(s)
            parser.parse().also { if (parser.usesParameter) usesParameter = true }
        } catch (ex: Exception) { error("第 ${i+1} 行  ${ex.message}") }
    }
    fun at(i: Int, x: Double) = functions[i].eval(x,spec.a)
    val slope: Double? = spec.tangent?.let { x ->
        val h = max(1.0,abs(x)) * 1e-6
        val y = at(0,x)
        val left = (y - at(0,x-h))/h
        val right = (at(0,x+h) - y)/h
        require(left.isFinite() && right.isFinite() && abs(left-right) <= .003 * (1 + abs(left) + abs(right))) {
            "该处无法估算切线"
        }
        (left + right)/2
    }
    val area: Double? = spec.from?.let { start ->
        val step = (requireNotNull(spec.to)-start)/1024
        var sum = 0.0
        var previous = at(0,start)
        for (i in 1..1024) {
            val y = at(0,start+step*i)
            val mid = at(0,start+step*(i-.5))
            require(y.isFinite() && mid.isFinite() && previous.isFinite() &&
                abs(mid-(y+previous)/2) < .25*(1 + abs(mid))) { "区间内函数变化过快或无定义，请缩小区间" }
            sum += step * (previous+4*mid+y)/6
            previous = y
        }
        require(sum.isFinite()) { "积分超出范围" }
        sum
    }
    fun intersections(): List<Pair<Double,Double>> {
        val results = mutableListOf<Pair<Double, Double>>()
        val step = (spec.xmax - spec.xmin)/500
        for (i in functions.indices) for (j in i+1 until functions.size) {
            fun diff(x: Double) = at(i,x)-at(j,x)
            fun add(x: Double) {
                val y = at(i,x)
                if (abs(diff(x)) < 1e-8 && y in spec.ymin..spec.ymax &&
                    results.none { abs(it.first-x)<step*.001 && abs(it.second-y)<1e-5 }) results.add(x to y)
            }
            var before = Double.NaN
            var last = diff(spec.xmin)
            for (k in 1..500) {
                var hi = spec.xmin + step*k
                var lo = hi-step
                val next = diff(hi)
                if (k == 1 && last == 0.0 && next.isFinite() && next != 0.0) add(spec.xmin)
                if (next.isFinite() && last.isFinite() && last*next < 0) {
                    repeat(48) {
                        val m = (hi+lo)/2
                        if (diff(m)*last > 0) lo = m else hi = m
                    }
                    add(hi)
                } else if (next == 0.0 && last.isFinite() && last != 0.0) {
                    add(hi)
                } else if (before.isFinite() && next.isFinite() && before*last > 0 && next*last > 0 &&
                    abs(last) < abs(before) && abs(last) <= abs(next)) {
                    lo -= step
                    repeat(48) {
                        val l = (2*lo+hi)/3
                        val r = (lo+2*hi)/3
                        if (abs(diff(l)) < abs(diff(r))) hi = r else lo = l
                    }
                    add((lo+hi)/2)
                }
                if (results.size >= 20) return results.take(20)
                before = last
                last = next
            }
        }
        return results
    }
}
