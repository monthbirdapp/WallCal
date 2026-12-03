package com.monthbird.app.hub.lan

import com.google.protobuf.Message
import com.google.protobuf.Parser
import dcc.v0.HubApi

/**
 * The one place a request body becomes a typed message, and a typed message
 * becomes a response body.
 *
 * Routes never look at text. They receive a generated protobuf message and
 * return one; everything about how that message is spelled on the wire is
 * decided here. That is what keeps a single schema: there is no second,
 * hand-written shape for a route to accidentally depend on.
 *
 * Both encodings exist for one reason — a person holding curl. Protobuf is the
 * default and the only one the app uses; JSON is produced from the same
 * descriptor by [ProtoJson] and accepted here so a hand-written request is
 * possible during debugging. Neither is a separate protocol.
 */
object Wire {

    /** Result of decoding a request body: a message, or why it was rejected. */
    sealed interface Decoded<out T : Message> {
        data class Ok<T : Message>(val message: T) : Decoded<T>
        data class Bad(val reason: String) : Decoded<Nothing>
    }

    /**
     * Decodes [bytes] as [T].
     *
     * An empty body decodes to the message's default instance, because most
     * mutations are legitimately body-less on the read side and every write
     * message tolerates absent fields.
     *
     * JSON is detected by its first non-whitespace byte. A body that is neither
     * is reported as bad rather than retried as the other encoding: silently
     * reinterpreting bytes is how an encoding downgrade attack stays invisible.
     */
    fun <T : Message> decode(bytes: ByteArray, prototype: T): Decoded<T> {
        if (bytes.isEmpty()) {
            return Decoded.Ok(prototype.defaultInstanceForType as T)
        }
        if (looksLikeJson(bytes)) return decodeJson(bytes, prototype)
        return runCatching { prototype.parserForType.parseFrom(bytes) }
            .map { Decoded.Ok(it) as Decoded<T> }
            .getOrElse { Decoded.Bad("malformed protobuf body") }
    }

    /** JSON via the same descriptor that [Wire.respond] prints from. */
    private fun <T : Message> decodeJson(bytes: ByteArray, prototype: T): Decoded<T> =
        runCatching {
            val builder = (prototype as Message).newBuilderForType()
            ProtoJson.merge(String(bytes, Charsets.UTF_8), builder)
            @Suppress("UNCHECKED_CAST")
            builder.build() as T
        }.fold({ Decoded.Ok(it) }, { Decoded.Bad(it.message ?: "malformed JSON body") })

    fun looksLikeJson(bytes: ByteArray): Boolean {
        val first = bytes.firstOrNull { !it.toInt().toChar().isWhitespace() } ?: return false
        return first == '{'.code.toByte() || first == '['.code.toByte()
    }

    /** Encodes a message as the response body, honouring the caller's encoding. */
    fun <T : Message> respond(
        message: T,
        protobuf: Boolean,
        status: Int = LanResponse.OK,
    ): LanResponse = if (protobuf) {
        LanResponse(status, message.toByteArray(), LanResponse.PROTOBUF)
    } else {
        LanResponse(
            status = status,
            body = ProtoJson.print(message).toByteArray(Charsets.UTF_8),
            contentType = LanResponse.JSON,
        )
    }

    /**
     * The error envelope. Errors are messages too, so a 400 is not a special
     * case in the wire layer.
     */
    fun error(
        status: Int,
        message: String,
        revision: Long = 0,
        protobuf: Boolean = false,
    ): LanResponse = respond(
        HubApi.HubError.newBuilder()
            .setCode(codeFor(status))
            .setMessage(message)
            .setRevision(revision)
            .build(),
        protobuf,
        status,
    )

    private fun codeFor(status: Int): HubApi.HubErrorCode = when (status) {
        LanResponse.BAD_REQUEST -> HubApi.HubErrorCode.HUB_ERROR_BAD_REQUEST
        LanResponse.UNAUTHORIZED -> HubApi.HubErrorCode.HUB_ERROR_UNAUTHORIZED
        LanResponse.FORBIDDEN -> HubApi.HubErrorCode.HUB_ERROR_FORBIDDEN
        LanResponse.NOT_FOUND -> HubApi.HubErrorCode.HUB_ERROR_NOT_FOUND
        LanResponse.CONFLICT -> HubApi.HubErrorCode.HUB_ERROR_CONFLICT
        else -> HubApi.HubErrorCode.HUB_ERROR_UNSPECIFIED
    }
}
