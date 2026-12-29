package ar.facture.sdk

import java.security.MessageDigest
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

private const val PATH = "/api/webhooks"

/** Avisos a tu servidor. Para comprobar los que llegan, usá [verifyWebhook]. */
public class Webhooks internal constructor(private val client: Facturear) {
    public suspend fun list(): List<Webhook> = client.json("GET", PATH)

    /**
     * Necesita una clave de producción. [Webhook.secret] viene una sola vez: guardalo.
     *
     * @param events ver [WebhookEvent]
     * @param headers headers que facture.ar suma a cada aviso
     */
    public suspend fun create(url: String, events: List<String>, headers: Map<String, String>? = null): Webhook =
        client.json("POST", PATH, body = body(url, events, headers))

    /** Cambia solo lo que se manda. Con [clearHeaders] borra los headers que tenía. */
    public suspend fun update(
        id: String,
        url: String? = null,
        events: List<String>? = null,
        headers: Map<String, String>? = null,
        isActive: Boolean? = null,
        clearHeaders: Boolean = false,
    ): Webhook {
        val changes = body(url, events, headers).toMutableMap()
        if (clearHeaders) changes["headers"] = JsonNull
        if (isActive != null) changes["isActive"] = JsonPrimitive(isActive)
        return client.json("PUT", "$PATH/${segment(id)}", body = JsonObject(changes))
    }

    public suspend fun delete(id: String): Boolean = client.json<JsonObject>("DELETE", "$PATH/${segment(id)}").text("success") == "true"

    private fun body(url: String?, events: List<String>?, headers: Map<String, String>?) = buildJsonObject {
        if (url != null) put("url", JsonPrimitive(url))
        if (events != null) put("events", json.encodeToJsonElement(events))
        if (headers != null) put("headers", json.encodeToJsonElement(headers))
    }
}

/**
 * Verifica el header `Facturear-Signature` y devuelve el aviso, o lanza [WebhookSignatureException].
 *
 * @param rawBody el cuerpo tal como llegó, antes de convertirlo de JSON
 * @param tolerance antigüedad máxima del aviso; [Duration.ZERO] la ignora
 * @param now la hora actual, para pruebas
 */
public fun verifyWebhook(rawBody: ByteArray, signature: String?, secret: String, tolerance: Duration = 300.seconds, now: Instant = Instant.now()): WebhookPayload {
    if (secret.isEmpty()) throw WebhookSignatureException("Falta el secreto de firma (whsec_...)")
    val parts = signature.orEmpty().split(',').map { it.trim().substringBefore('=') to it.substringAfter('=', "").trim() }
    val timestamp = parts.lastOrNull { (key, value) -> key == "t" && value.matches(Regex("[0-9]{1,18}")) }?.second
    val received = parts.filter { (key, value) -> key == "v1" && value.isNotEmpty() }.map { it.second }
    if (timestamp == null || received.isEmpty()) throw WebhookSignatureException("El header Facturear-Signature falta o está mal formado")

    val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.encodeToByteArray(), "HmacSHA256")) }
    mac.update("$timestamp.".encodeToByteArray())
    val expected = mac.doFinal(rawBody).joinToString("") { "%02x".format(it) }.encodeToByteArray()
    // MessageDigest.isEqual compara en tiempo constante
    if (received.count { MessageDigest.isEqual(expected, it.lowercase().encodeToByteArray()) } == 0) throw WebhookSignatureException("La firma no coincide")

    val age = abs(now.epochSecond - timestamp.toLong())
    if (tolerance > Duration.ZERO && age > tolerance.inWholeSeconds) throw WebhookSignatureException("El aviso es demasiado viejo")
    return try {
        json.decodeFromJsonElement(withRaw(json.parseToJsonElement(rawBody.decodeToString())))
    } catch (cause: IllegalArgumentException) {
        throw FacturearException("El aviso no tiene el JSON esperado", cause)
    }
}

/** Igual que la otra, con el cuerpo como texto. */
public fun verifyWebhook(rawBody: String, signature: String?, secret: String, tolerance: Duration = 300.seconds, now: Instant = Instant.now()): WebhookPayload =
    verifyWebhook(rawBody.encodeToByteArray(), signature, secret, tolerance, now)
