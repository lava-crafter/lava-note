package com.lavacrafter.notes.data.math

import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

enum class MathValueKind { INTEGER, RATIONAL, SYMBOL, APPLY, DECIMAL }
enum class MathOperator { PLUS, TIMES, POWER, SQRT, SIN, COS, TAN, EXP, LOG, ABS }
enum class MathCalculationStatus { EXACT, APPROXIMATE, UNDEFINED, UNSUPPORTED, UNEVALUATED, TIMEOUT }

data class MathValueNode(val kind: MathValueKind, val text: String = "", val denominator: String = "",
    val operator: MathOperator? = null, val arguments: List<MathValueNode> = emptyList()) {
    init {
        fun integer(s: String) = s.length <= 4096 && s.matches(Regex("-?(0|[1-9][0-9]*)")) && s != "-0"
        when (kind) {
            MathValueKind.INTEGER -> require(integer(text) && denominator.isEmpty() && operator == null && arguments.isEmpty())
            MathValueKind.RATIONAL -> require(integer(text) && denominator.length <= 4096 && denominator.matches(Regex("[1-9][0-9]*")) && operator == null && arguments.isEmpty())
            MathValueKind.SYMBOL -> require(text in setOf("Pi", "E", "x") && denominator.isEmpty() && operator == null && arguments.isEmpty())
            MathValueKind.DECIMAL -> require(validApproximation(text) && denominator.isEmpty() && operator == null && arguments.isEmpty())
            MathValueKind.APPLY -> {
                require(text.isEmpty() && denominator.isEmpty() && operator != null)
                require(when (operator) {
                    MathOperator.PLUS, MathOperator.TIMES -> arguments.size in 2..64
                    MathOperator.POWER -> arguments.size == 2
                    MathOperator.LOG -> arguments.size in 1..2
                    else -> arguments.size == 1
                })
            }
        }
    }
    fun plainText(): String = when (kind) {
        MathValueKind.INTEGER, MathValueKind.DECIMAL -> text
        MathValueKind.RATIONAL -> "$text/$denominator"
        MathValueKind.SYMBOL -> text
        MathValueKind.APPLY -> when (operator) {
            MathOperator.PLUS -> arguments.joinToString("+", "(", ")") { it.plainText() }
            MathOperator.TIMES -> arguments.joinToString("*", "(", ")") { it.plainText() }
            MathOperator.POWER -> "(${arguments[0].plainText()})^(${arguments[1].plainText()})"
            else -> "${operator!!.name.lowercase()}(${arguments.joinToString(",") { it.plainText() }})"
        }
    }
    internal fun json(): JSONObject = JSONObject().put("kind", kind.name).put("text", text).put("denominator", denominator)
        .put("operator", operator?.name ?: JSONObject.NULL).put("arguments", JSONArray().also { a -> arguments.forEach { a.put(it.json()) } })
    companion object {
        internal fun read(json: JSONObject, depth: Int, count: IntArray): MathValueNode {
            require(depth <= 32 && ++count[0] <= 256)
            require(json.keys().asSequence().toSet() == setOf("kind", "text", "denominator", "operator", "arguments"))
            for (key in listOf("kind", "text", "denominator")) require(json.get(key) is String)
            require(json.isNull("operator") || json.get("operator") is String)
            val children = json.getJSONArray("arguments"); require(children.length() <= 64)
            return MathValueNode(MathValueKind.valueOf(json.getString("kind")), json.getString("text"), json.getString("denominator"),
                if (json.isNull("operator")) null else MathOperator.valueOf(json.getString("operator")),
                (0 until children.length()).map { read(children.getJSONObject(it), depth + 1, count) })
        }
    }
}

fun validApproximation(value: String): Boolean = value.length <= 128 && value.toDoubleOrNull()?.isFinite() == true &&
    value.matches(Regex("-?[0-9]+(\\.[0-9]+)?([eE][+-]?[0-9]{1,4})?"))

data class MathCalculation(val revision: Long, val inputHash: String, val engine: String,
    val status: MathCalculationStatus, val value: MathValueNode?, val approximation: String? = null,
    val precisionBits: Int = 0, val domain: String = "real", val conditions: List<String> = emptyList(), val message: String = "") {
    init {
        require(revision >= 0 && inputHash.matches(Regex("[0-9a-f]{64}")) && engine.length in 1..80 && domain == "real")
        require(message.length <= 256 && conditions.size <= 8 && conditions.all { it.length <= 128 })
        require(if (approximation == null) precisionBits == 0 else validApproximation(approximation) && precisionBits == 53)
        require((status in setOf(MathCalculationStatus.EXACT, MathCalculationStatus.APPROXIMATE, MathCalculationStatus.UNEVALUATED)) == (value != null))
        var nodes = 0
        fun check(node: MathValueNode, depth: Int) {
            require(depth <= 32 && ++nodes <= 256)
            if (status == MathCalculationStatus.EXACT) require(node.kind != MathValueKind.DECIMAL)
            node.arguments.forEach { check(it, depth + 1) }
        }
        value?.let { check(it, 0) }
        if (status == MathCalculationStatus.APPROXIMATE) require(approximation != null)
        if (value == null) require(approximation == null)
    }
    fun label(): String = when (status) {
        MathCalculationStatus.EXACT -> "精确"
        MathCalculationStatus.APPROXIMATE -> "近似"
        MathCalculationStatus.UNDEFINED -> "未定义"
        MathCalculationStatus.UNSUPPORTED -> "未支持"
        MathCalculationStatus.UNEVALUATED -> "未求值"
        MathCalculationStatus.TIMEOUT -> "超时"
    }
    fun json(): JSONObject = JSONObject().put("format", 1).put("revision", revision).put("inputHash", inputHash)
        .put("engine", engine).put("status", status.name).put("domain", domain).put("conditions", JSONArray(conditions))
        .put("message", message).put("value", value?.json() ?: JSONObject.NULL)
        .put("approximation", approximation ?: JSONObject.NULL).put("precisionBits", precisionBits)
    companion object {
        fun hash(expression: String): String = MessageDigest.getInstance("SHA-256").digest(expression.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        fun read(json: JSONObject): MathCalculation {
            require(json.keys().asSequence().toSet() == setOf("format", "revision", "inputHash", "engine", "status", "domain", "conditions", "message", "value", "approximation", "precisionBits"))
            require(json.get("format") == 1)
            for (key in listOf("inputHash", "engine", "status", "domain", "message")) require(json.get(key) is String)
            require(json.get("revision") is Int || json.get("revision") is Long)
            require(json.get("precisionBits") is Int)
            require(json.isNull("approximation") || json.get("approximation") is String)
            val conditions = json.getJSONArray("conditions"); require(conditions.length() <= 8)
            for (i in 0 until conditions.length()) require(conditions.get(i) is String)
            return MathCalculation(json.getLong("revision"), json.getString("inputHash"), json.getString("engine"),
                MathCalculationStatus.valueOf(json.getString("status")), if (json.isNull("value")) null else MathValueNode.read(json.getJSONObject("value"), 0, intArrayOf(0)),
                if (json.isNull("approximation")) null else json.getString("approximation"), json.getInt("precisionBits"),
                json.getString("domain"), (0 until conditions.length()).map { conditions.getString(it) }, json.getString("message"))
        }
    }
}
