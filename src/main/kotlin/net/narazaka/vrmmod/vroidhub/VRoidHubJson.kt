package net.narazaka.vrmmod.vroidhub

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.lang.reflect.Type

/**
 * Like [Gson.fromJson], but treats null as a missing value so that the default of the property is used.
 * Gson would set it even to a property of a non-null type.
 */
internal fun <T> Gson.fromJsonWithoutNulls(json: String, type: Type): T? {
    val element = JsonParser.parseString(json)
    removeNulls(element)
    return fromJson(element, type)
}

private fun removeNulls(element: JsonElement) {
    when (element) {
        is JsonObject -> {
            element.entrySet().removeIf { it.value.isJsonNull }
            element.entrySet().forEach { removeNulls(it.value) }
        }
        is JsonArray -> element.forEach { removeNulls(it) }
    }
}
