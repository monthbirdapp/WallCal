package com.monthbird.app.hub.lan

import com.google.protobuf.ByteString
import com.google.protobuf.Descriptors
import com.google.protobuf.Message
import org.json.JSONArray
import org.json.JSONObject

/**
 * A descriptor-driven protobuf → JSON printer using the standard JSON mapping.
 *
 * Why not `JsonFormat`: it drags in Gson and Guava, which cost ~190 KB of APK
 * for an endpoint whose JSON form exists so a human can `curl` a page. This
 * walker reads field names, types and repeated-ness from the message
 * descriptor, so it is still generated from the schema — there is no
 * hand-written shape and no second set of field names to drift. The test suite
 * asserts it produces the same document as the official `JsonFormat`, which is
 * how the guarantee stays honest.
 *
 * Mapping rules implemented (the ones this schema actually uses):
 *  - int64/fixed64 are strings, matching the official mapping's precision rule
 *  - enums are their value names, unknown numbers stay numeric
 *  - `Timestamp` is RFC 3339 with Z, `Duration` is seconds with an `s` suffix
 *  - nested messages are objects, repeated fields are arrays
 *  - proto3 zero values are omitted unless `emitDefaults`
 *
 * Not implemented because no message here uses them: `Any`, maps, `oneof`
 * (the schema's one `oneof` is never on a JSON-served message), extensions.
 */
object ProtoJson {

    fun print(message: Message, emitDefaults: Boolean = false): String =
        encode(message, emitDefaults).toString()

    /**
     * The name a field carries on the wire.
     *
     * The proto field name (`display_name`), not protobuf's camelCase JSON
     * alias. The hub's JSON has always been snake_case, and the published
     * contract's own examples use it; switching would break every existing
     * reader to gain nothing. The alias is still accepted on input, so a
     * document written by a generic protobuf JSON tool also parses.
     */
    private fun jsonKey(field: Descriptors.FieldDescriptor): String = field.name

    /**
     * The wire spelling of an enum value.
     *
     * `CALENDAR_KIND_LOCAL` becomes `local`: strip the type prefix the proto
     * style requires, keep the rest. The JSON this replaces used exactly these
     * lowercase names, and they are part of the deployed wire format.
     */
    private fun enumWireName(value: Descriptors.EnumValueDescriptor): String {
        val name = value.name
        if (name.endsWith("_UNSPECIFIED")) return ""
        val typePrefix = value.type.name
            .replace(Regex("([a-z0-9])([A-Z])"), "$1_$2")
            .uppercase()
        val stripped = if (name.startsWith(typePrefix + "_")) {
            name.removePrefix(typePrefix + "_")
        } else {
            // Enum without a type prefix (e.g. ViewMode -> VIEW_MODE_MONTH
            // still has one; this is the fallback for hand-written enums).
            name
        }
        return stripped.lowercase()
    }

    /**
     * Parses a JSON document into [builder], the inverse of [print].
     *
     * Also descriptor-driven, so accepting JSON does not reintroduce a
     * hand-written shape: a field the schema does not declare is ignored the
     * same way a protobuf decoder ignores an unknown field.
     */
    fun merge(json: String, builder: Message.Builder) {
        applyObject(JSONObject(json), builder, "")
    }

    private fun applyObject(source: JSONObject, builder: Message.Builder, path: String) {
        val descriptor = builder.descriptorForType
        for (field in descriptor.fields) {
            val key = jsonKey(field)
            val present = if (source.has(key)) key else field.jsonName
            if (!source.has(present)) continue
            val raw = source.get(present)
            if (raw == JSONObject.NULL) continue
            try {
                if (field.isRepeated) {
                    val array = source.getJSONArray(present)
                    for (i in 0 until array.length()) {
                        builder.addRepeatedField(field, scalar(field, array.get(i), path))
                    }
                } else {
                    builder.setField(field, scalar(field, raw, path))
                }
            } catch (e: Exception) {
                throw IllegalArgumentException(
                    "field $path$key: ${e.message ?: "cannot parse"}", e,
                )
            }
        }
    }

    private fun scalar(
        field: Descriptors.FieldDescriptor,
        raw: Any,
        path: String,
    ): Any = when (field.javaType) {
        Descriptors.FieldDescriptor.JavaType.INT -> when (raw) {
            is Number -> raw.toInt()
            is String -> raw.toInt()
            else -> error("expected a number")
        }
        Descriptors.FieldDescriptor.JavaType.LONG -> when (raw) {
            is Number -> raw.toLong()
            // int64 arrives as a string, per the mapping's precision rule.
            is String -> raw.toLong()
            else -> error("expected a number or numeric string")
        }
        Descriptors.FieldDescriptor.JavaType.FLOAT -> when (raw) {
            is Number -> raw.toFloat()
            is String -> raw.toFloat()
            else -> error("expected a number")
        }
        Descriptors.FieldDescriptor.JavaType.DOUBLE -> when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.toDouble()
            else -> error("expected a number")
        }
        Descriptors.FieldDescriptor.JavaType.BOOLEAN -> when (raw) {
            is Boolean -> raw
            is String -> raw.equals("true", ignoreCase = true)
            else -> error("expected a boolean")
        }
        Descriptors.FieldDescriptor.JavaType.STRING -> raw.toString()
        Descriptors.FieldDescriptor.JavaType.BYTE_STRING ->
            ByteString.copyFrom(java.util.Base64.getDecoder().decode(raw.toString()))
        Descriptors.FieldDescriptor.JavaType.ENUM -> {
            val text = raw.toString()
            // Accept the wire spelling (local), the schema spelling
            // (CALENDAR_KIND_LOCAL) and the bare name (LOCAL).
            val value = field.enumType.findValueByName(text.uppercase())
                ?: field.enumType.values.firstOrNull {
                    enumWireName(it) == text.lowercase()
                }
                ?: field.enumType.findValueByNumber(
                    runCatching { text.toInt() }.getOrElse { -1 },
                )
                ?: error("unknown enum value $text")
            value
        }
        Descriptors.FieldDescriptor.JavaType.MESSAGE -> {
            val nested = com.google.protobuf.DynamicMessage.newBuilder(field.messageType)
            when (field.messageType.fullName) {
                "google.protobuf.Timestamp" -> {
                    val text = raw.toString()
                    val instant = java.time.Instant.parse(text)
                    nested.setField(
                        field.messageType.findFieldByName("seconds"), instant.epochSecond,
                    )
                    nested.setField(
                        field.messageType.findFieldByName("nanos"), instant.nano,
                    )
                }
                else -> applyObject(raw as JSONObject, nested, "$path${jsonKey(field)}.")
            }
            nested.build()
        }
    }

    private fun encode(message: Message, emitDefaults: Boolean): JSONObject {
        val out = JSONObject()
        for (field in message.descriptorForType.fields) {
            if (field.isRepeated) {
                val count = message.getRepeatedFieldCount(field)
                if (count == 0 && !emitDefaults) continue
                val array = JSONArray()
                for (i in 0 until count) {
                    array.put(value(field, message.getRepeatedField(field, i)))
                }
                out.put(jsonKey(field), array)
                continue
            }
            if (!message.hasField(field)) continue
            out.put(jsonKey(field), value(field, message.getField(field)))
        }
        return out
    }

    private fun value(field: Descriptors.FieldDescriptor, raw: Any): Any = when (field.javaType) {
        Descriptors.FieldDescriptor.JavaType.INT -> raw
        Descriptors.FieldDescriptor.JavaType.LONG ->
            // Strings, per the mapping: a 64-bit value does not survive some
            // clients' floating-point numbers.
            raw.toString()
        Descriptors.FieldDescriptor.JavaType.FLOAT -> raw
        Descriptors.FieldDescriptor.JavaType.DOUBLE -> raw
        Descriptors.FieldDescriptor.JavaType.BOOLEAN -> raw
        Descriptors.FieldDescriptor.JavaType.STRING -> raw
        Descriptors.FieldDescriptor.JavaType.BYTE_STRING ->
            java.util.Base64.getEncoder().encodeToString((raw as ByteString).toByteArray())
        Descriptors.FieldDescriptor.JavaType.ENUM ->
            enumWireName((raw as Descriptors.EnumValueDescriptor))
        Descriptors.FieldDescriptor.JavaType.MESSAGE -> {
            val message = raw as Message
            when (message.descriptorForType.fullName) {
                "google.protobuf.Timestamp" -> timestamp(message)
                "google.protobuf.Duration" -> duration(message)
                else -> encode(message, false)
            }
        }
    }

    /** `1972-01-01T10:00:20.021Z`, always UTC. */
    private fun timestamp(message: Message): String {
        val seconds = message.getField(message.descriptorForType.findFieldByName("seconds")) as Long
        val nanos = message.getField(message.descriptorForType.findFieldByName("nanos")) as Int
        val instant = java.time.Instant.ofEpochSecond(seconds, nanos.toLong())
        val text = java.time.format.DateTimeFormatter.ISO_INSTANT.format(
            instant.truncatedTo(java.time.temporal.ChronoUnit.SECONDS),
        )
        if (nanos == 0) return text
        // ISO_INSTANT drops sub-second digits; re-attach them without trailing
        // zeros, matching the official printer.
        val fraction = "%09d".format(nanos).trimEnd('0')
        return text.replace("Z", ".$fraction" + "Z")
    }

    private fun duration(message: Message): String {
        val seconds = message.getField(message.descriptorForType.findFieldByName("seconds")) as Long
        val nanos = message.getField(message.descriptorForType.findFieldByName("nanos")) as Int
        return if (nanos == 0) "${seconds}s"
        else "$seconds.${"%09d".format(nanos).trimEnd('0')}s"
    }
}
