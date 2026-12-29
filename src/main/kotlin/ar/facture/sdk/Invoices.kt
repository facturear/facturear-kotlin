package ar.facture.sdk

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

private const val PATH = "/api/invoices"

/** Facturas, notas de crédito y notas de débito. */
public class Invoices internal constructor(private val client: Facturear) {
    /**
     * Encola una factura. Responde enseguida, antes que ARCA: el resultado llega al lote o por webhook.
     *
     * @param idempotencyKey una clave por factura; si no la mandás, el SDK genera un UUID
     */
    public suspend fun create(invoice: CreateInvoice, idempotencyKey: String? = null): Queued =
        client.queue("POST", PATH, json.encodeToJsonElement(invoice), idempotencyKey)

    /** Encola de 1 a 500 facturas en un lote. La clave vale para el lote entero. */
    public suspend fun createBatch(invoices: List<CreateInvoice>, idempotencyKey: String? = null): Queued =
        client.queue("POST", PATH, json.encodeToJsonElement(invoices), idempotencyKey)

    /**
     * Emite una factura y espera a ARCA. Devuelve la factura autorizada, o lanza [InvoiceRejectedException]
     * si la rechazó y [BatchTimeoutException] si tarda más de [wait].
     */
    public suspend fun createAndWait(invoice: CreateInvoice, idempotencyKey: String? = null, wait: Duration = 60.seconds, poll: Duration = 1.seconds): Invoice {
        val queued = create(invoice, idempotencyKey)
        return client.batches.firstInvoice(queued.batchId, queued.idempotencyKey, wait, poll)
    }

    /**
     * Busca facturas.
     *
     * @param limit de 1 a 100
     * @param status `success`, `error` o `processing`
     * @param comprobante número de comprobante, sin el punto de venta
     * @param tipo código de ARCA, ver [InvoiceType]
     */
    public suspend fun list(
        page: Int? = null,
        limit: Int? = null,
        status: String? = null,
        cuit: String? = null,
        cuitId: String? = null,
        comprobante: Long? = null,
        tipo: Int? = null,
        receptor: String? = null,
        search: String? = null,
    ): InvoicePage {
        val query = mapOf(
            "page" to page, "limit" to limit, "status" to status, "cuit" to cuit, "cuitId" to cuitId,
            "comprobante" to comprobante, "tipo" to tipo, "receptor" to receptor, "search" to search,
        )
        return client.request("GET", PATH, query).decode {
            val answer = it.jsonObject
            InvoicePage(
                answer["invoices"]?.jsonArray.orEmpty().map { invoice -> json.decodeFromJsonElement(withRaw(invoice)) },
                json.decodeFromJsonElement(answer["pagination"] ?: JsonObject(emptyMap())),
            )
        }
    }

    public suspend fun get(id: String): Invoice = client.request("GET", path(id)).decode { json.decodeFromJsonElement(withRaw(it)) }

    /** El PDF del comprobante. */
    public suspend fun pdf(id: String): ByteArray = client.request("GET", "${path(id)}/pdf", mapOf("download" to true), accept = "application/pdf").body()

    /** La respuesta de ARCA en XML. */
    public suspend fun xml(id: String): String = client.request("GET", "${path(id)}/xml", accept = "application/xml").body().decodeToString()

    /** Manda el PDF por mail, a entre 1 y 5 direcciones. */
    public suspend fun email(id: String, to: List<String>, message: String? = null): EmailResult = client.json(
        "POST",
        "${path(id)}/email",
        body = buildJsonObject {
            put("to", JsonArray(to.map(::JsonPrimitive)))
            if (message != null) put("message", JsonPrimitive(message))
        },
    )

    /** Anula la factura entera con una nota de crédito. En producción no se puede deshacer. */
    public suspend fun void(id: String, idempotencyKey: String? = null): QueuedCreditNote = client.queue("POST", "${path(id)}/credit-note", null, idempotencyKey)

    /** Anula la factura y espera la nota de crédito autorizada. */
    public suspend fun voidAndWait(id: String, idempotencyKey: String? = null, wait: Duration = 60.seconds, poll: Duration = 1.seconds): Invoice {
        val queued = void(id, idempotencyKey)
        return client.batches.firstInvoice(queued.batchId, queued.idempotencyKey, wait, poll)
    }

    private fun path(id: String) = "$PATH/${segment(id)}"
}
