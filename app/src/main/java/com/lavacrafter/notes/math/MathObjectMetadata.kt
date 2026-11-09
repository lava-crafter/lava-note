package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.math.MathCalculation
import kotlinx.serialization.Serializable
import org.json.JSONObject

@Serializable
data class MathObjectMetadata(
    val id: String,
    val approximateCoordinates: Boolean = true,
    val rawInputs: Map<String, String> = emptyMap(),
    val calculationJson: String? = null,
    val sourceId: String = "",
    val widgetId: Long = 0,
    val scalarInputs: Map<String, MathScalarInput> = emptyMap(),
) {
    fun calculationFor(expression: String): MathCalculation? = calculationJson?.let { json ->
        runCatching { MathCalculation.read(JSONObject(json)) }.getOrNull()
            ?.takeIf { it.inputHash == MathCalculation.hash(expression) }
    }
}
