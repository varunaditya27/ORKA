package com.orka.data.parser

import kotlin.math.roundToInt
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@OptIn(ExperimentalSerializationApi::class)
private val lenientJson = Json {
    isLenient = true
    allowTrailingComma = true
}

/** Every complete JSON object, or array of them, in [text], ignoring fences and chatter around them. */
internal fun jsonIn(text: String): Sequence<JsonElement> = sequence {
    var from = 0
    while (true) {
        val start = text.indexOfFirstFrom(from) { it == '{' || it == '[' }
        if (start < 0) return@sequence
        val end = endOfJson(text, start)
        val json = end?.let { runCatching { lenientJson.parseToJsonElement(text.substring(start, it)) }.getOrNull() }
        val isUsable = json is JsonObject && json.isNotEmpty() || json is JsonArray && json.any { it is JsonObject }
        if (json != null && isUsable) yield(json)
        // Past what was understood, or on into whatever only looked like the start of something.
        from = if (isUsable && end != null) end else start + 1
    }
}

/** Whether the model has already said something complete, so that it can stop. */
internal fun hasAnswer(text: String): Boolean {
    val last = text.indexOfLast { !it.isWhitespace() }
    return last >= 0 && (text[last] == '}' || text[last] == ']' || text[last] == '`') && jsonIn(text).any()
}

/** The first object in the reply that has all of [keys]. */
internal fun objectWith(reply: String, vararg keys: String): JsonObject? = jsonIn(reply)
    .flatMap { json -> if (json is JsonArray) json.asSequence() else sequenceOf(json) }
    .filterIsInstance<JsonObject>()
    .firstOrNull { json -> keys.all { json.text(it) != null } }

/** The value as text, or null if it is missing, blank or null, including the word "null". */
internal fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)
    ?.takeUnless { it is JsonNull }
    ?.content?.trim()
    ?.takeUnless { it.isEmpty() || it.equals("null", ignoreCase = true) }

private val NUMBER = Regex("""-?\d+(?:\.\d+)?""")

/** Reads 90, 90.0, "90" and "90 minutes" alike. */
internal fun JsonObject.number(key: String): Double? = text(key)?.let { NUMBER.find(it)?.value?.toDoubleOrNull() }

internal fun JsonObject.wholeNumber(key: String): Int? = number(key)?.roundToInt()

private inline fun String.indexOfFirstFrom(from: Int, matches: (Char) -> Boolean): Int {
    for (i in from until length) if (matches(this[i])) return i
    return -1
}

private fun endOfJson(text: String, start: Int): Int? {
    var depth = 0
    var inString = false
    var escaped = false
    for (i in start until text.length) {
        val c = text[i]
        when {
            escaped -> escaped = false
            inString -> if (c == '\\') escaped = true else if (c == '"') inString = false
            c == '"' -> inString = true
            c == '{' || c == '[' -> depth++
            c == '}' || c == ']' -> if (--depth == 0) return i + 1
        }
    }
    return null
}
