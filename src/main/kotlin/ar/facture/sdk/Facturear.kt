package ar.facture.sdk

import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandlers
import java.util.UUID
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

public const val VERSION: String = "0.1.1"
private val MAX_WAIT = 60.seconds

internal val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
}

/**
 * Cliente de la API de facture.ar. La clave define el entorno: `test_sk_` prueba, `prod_sk_` emite de verdad.
 *
 * @param apiKey por defecto, la variable de entorno FACTUREAR_API_KEY
 * @param timeout tiempo máximo de cada pedido
 * @param maxRetries reintentos ante cortes, 5xx y 429
 */
public class Facturear(
    apiKey: String? = null,
    baseUrl: String = "https://www.facture.ar",
    private val timeout: Duration = 30.seconds,
    private val maxRetries: Int = 3,
) {
    public val invoices: Invoices = Invoices(this)
    public val batches: Batches = Batches(this)
    public val webhooks: Webhooks = Webhooks(this)
    private val apiKey: String
    private val baseUrl = baseUrl.trimEnd('/')

    // Sin redirecciones: la clave no puede terminar en otro servidor
    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(timeout.toJavaDuration()).build()

    init {
        val key = (apiKey ?: System.getenv("FACTUREAR_API_KEY"))?.trim()
        if (key.isNullOrEmpty()) {
            throw FacturearException("Falta la API key. Creala en https://www.facture.ar/app/api-keys y pasala en apiKey o en FACTUREAR_API_KEY.")
        }
        if (!key.isPrintableAscii()) throw FacturearException("La API key tiene caracteres inválidos. Copiala de nuevo de https://www.facture.ar/app/api-keys.")
        this.apiKey = key
    }

    /**
     * Un pedido a la API, con reintentos. Sirve para operaciones que el SDK todavía no cubre.
     * Un POST sin [idempotencyKey] no se reintenta ante un corte o un 5xx.
     */
    public suspend fun request(
        method: String,
        path: String,
        query: Map<String, Any?> = emptyMap(),
        body: JsonElement? = null,
        idempotencyKey: String? = null,
        accept: String = "application/json",
    ): HttpResponse<ByteArray> {
        if (idempotencyKey != null && (idempotencyKey.isBlank() || idempotencyKey.length > 255 || !idempotencyKey.isPrintableAscii())) {
            throw FacturearException("La clave de idempotencia tiene que tener entre 1 y 255 caracteres ASCII imprimibles")
        }
        val uri = URI.create(baseUrl + path + queryString(query))
        val request = HttpRequest.newBuilder(uri)
            .timeout(timeout.toJavaDuration())
            .header("x-api-key", apiKey)
            .header("accept", accept)
            .header("user-agent", "facturear-kotlin/$VERSION")
            .apply {
                if (body != null) header("content-type", "application/json")
                if (idempotencyKey != null) header("idempotency-key", idempotencyKey)
            }
            .method(method, if (body == null) BodyPublishers.noBody() else BodyPublishers.ofString(body.toString()))
            .build()
        // Un POST sin clave podría repetir la operación: ese no se reintenta ante un corte o un 5xx
        val repeatable = !method.equals("POST", ignoreCase = true) || idempotencyKey != null

        var attempt = 0
        while (true) {
            val last = attempt >= maxRetries
            val response = try {
                // HttpRequest.timeout solo cubre hasta los headers: acá el límite vale también para el cuerpo
                withTimeoutOrNull(timeout) { http.sendAsync(request, BodyHandlers.ofByteArray()).await() } ?: throw IOException("Se acabó el tiempo")
            } catch (cause: IOException) {
                if (last || !repeatable) throw ConnectionException("No hubo respuesta de ${uri.authority}", idempotencyKey, cause)
                delay(backoff(attempt++))
                continue
            }
            val status = response.statusCode()
            if (status in 200..299) return response

            val problem = parseProblem(response.body())
            val code = problem.text("code") ?: "http_$status"
            val retryAfter = response.headers().firstValue("retry-after").orElse(null)?.toDoubleOrNull()?.takeIf { it >= 0 }?.seconds
            val retry = (status == 429 && retryAfter != null) ||
                (status == 409 && code == "IDEMPOTENCY_KEY_IN_PROGRESS") ||
                (status >= 500 && repeatable)
            if (last || !retry) {
                val message = problem.text("detail") ?: problem.text("message") ?: problem.text("error") ?: "HTTP $status"
                throw ApiException(status, code, message, problem, idempotencyKey)
            }
            delay(retryAfter?.coerceAtMost(MAX_WAIT) ?: backoff(attempt))
            attempt++
        }
    }

    internal suspend inline fun <reified T> json(method: String, path: String, query: Map<String, Any?> = emptyMap(), body: JsonElement? = null): T =
        request(method, path, query, body).decode { json.decodeFromJsonElement(it) }

    internal suspend inline fun <reified T> queue(method: String, path: String, body: JsonElement?, idempotencyKey: String?): T {
        val key = idempotencyKey ?: UUID.randomUUID().toString()
        val response = request(method, path, body = body, idempotencyKey = key)
        val replayed = response.headers().firstValue("idempotent-replayed").orElse("") == "true"
        return response.decode(key) {
            json.decodeFromJsonElement(JsonObject(it.jsonObject + mapOf("idempotencyKey" to JsonPrimitive(key), "replayed" to JsonPrimitive(replayed))))
        }
    }
}

/** El CAE y su vencimiento, o null si ARCA no la autorizó. */
public fun caeOf(invoice: Invoice): Cae? {
    val detail = (invoice.feCabResp?.get("FeDetResp") as? JsonObject)?.get("FECAEDetResponse")
    val first = (if (detail is JsonArray) detail.firstOrNull() else detail) as? JsonObject
    return first?.text("CAE")?.ifEmpty { null }?.let { Cae(it, first.text("CAEFchVto") ?: "") }
}

/** Por qué falló un ítem de un lote. */
public fun errorMessagesOf(item: BatchItem): List<String> {
    val response = item.responseBody as? JsonObject ?: return emptyList()
    val reason = response["errorMessages"].takeUnless { it is JsonNull || it == JsonArray(emptyList()) } ?: response["error"]
    if (reason is JsonArray) return reason.map { it.text() ?: "null" }
    return listOfNotNull(reason?.text()?.ifEmpty { null })
}

internal inline fun <T> HttpResponse<ByteArray>.decode(idempotencyKey: String? = null, convert: (JsonElement) -> T): T = try {
    convert(json.parseToJsonElement(body().decodeToString()))
} catch (cause: IllegalArgumentException) {
    throw ApiException(statusCode(), "http_${statusCode()}", "La respuesta de ${uri().authority} no es el JSON esperado", JsonObject(emptyMap()), idempotencyKey, cause)
}

/** Un id dentro de la ruta. */
internal fun segment(id: String): String {
    require(id.isNotBlank()) { "Falta el id" }
    return encode(id)
}

internal fun JsonObject.text(name: String): String? = this[name]?.text()

private fun JsonElement.text(): String? = when (this) {
    is JsonNull -> null
    is JsonPrimitive -> content
    else -> toString()
}

/** Suma la respuesta completa en el campo `raw`. */
internal fun withRaw(element: JsonElement): JsonObject = JsonObject(element.jsonObject + ("raw" to element))

private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

private fun queryString(query: Map<String, Any?>) =
    query.filterValues { it != null }.map { (name, value) -> "${encode(name)}=${encode(value.toString())}" }.joinToString("&").let { if (it.isEmpty()) "" else "?$it" }

private fun String.isPrintableAscii() = all { it in ' '..'~' }

private fun parseProblem(data: ByteArray) = try {
    json.parseToJsonElement(data.decodeToString()) as? JsonObject
} catch (_: IllegalArgumentException) {
    null
} ?: JsonObject(emptyMap())

private fun backoff(attempt: Int) = (min(0.5 * 2.0.pow(attempt), 8.0) * Random.nextDouble(0.75, 1.25)).seconds
