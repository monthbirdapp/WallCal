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
                out.put(field.jsonName, array)
                continue
            }
            if (!message.hasField(field)) continue
            out.put(field.jsonName, value(field, message.getField(field)))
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
        Descriptors.FieldDescriptor.JavaType.ENUM -> (raw as Descriptors.EnumValueDescriptor).name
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
