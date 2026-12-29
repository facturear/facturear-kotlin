package ar.facture.sdk

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement

private const val PATH = "/api/invoices/batches"

/** Lotes: toda factura que se emite por API pasa por uno. */
public class Batches internal constructor(private val client: Facturear) {
    public suspend fun get(id: String): Batch = client.json("GET", path(id))

    public suspend fun list(page: Int? = null, limit: Int? = null): BatchPage = client.json("GET", PATH, mapOf("page" to page, "limit" to limit))

    /** Agrega facturas a un lote que todavía no terminó. */
    public suspend fun add(id: String, invoices: List<CreateInvoice>, idempotencyKey: String? = null): Queued =
        client.queue("PATCH", path(id), json.encodeToJsonElement(invoices), idempotencyKey)

    /** Vuelve a encolar un ítem en error, con los mismos datos. Hasta 5 veces por ítem. */
    public suspend fun retryItem(batchId: String, itemId: String): RetryResult = client.json("POST", "${path(batchId)}/items/${segment(itemId)}/retry")

    /**
     * Espera a que el lote termine, con o sin errores. Consulta cada [poll] y lanza [BatchTimeoutException]
     * si tarda más de [wait].
     */
    public suspend fun wait(id: String, wait: Duration = 60.seconds, poll: Duration = 1.seconds): Batch {
        val deadline = TimeSource.Monotonic.markNow() + wait
        while (true) {
            val batch = get(id)
            if (batch.status != "pending" && batch.status != "processing") return batch
            if (deadline.hasPassedNow()) throw BatchTimeoutException(id)
            delay(minOf(poll, -deadline.elapsedNow()).coerceAtLeast(1.milliseconds))
        }
    }

    internal suspend fun firstInvoice(batchId: String, idempotencyKey: String, wait: Duration, poll: Duration): Invoice = try {
        val batch = wait(batchId, wait, poll)
        val item = batch.items.firstOrNull() ?: throw FacturearException("El lote ${batch.id} no tiene facturas")
        val invoiceId = ((item.responseBody as? JsonObject)?.get("invoiceId") as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (item.status != "completed" || invoiceId == null) throw InvoiceRejectedException(errorMessagesOf(item), batch.id, item)
        client.invoices.get(invoiceId)
    } catch (e: FacturearException) {
        // La factura ya está encolada: quien reintente necesita la clave con la que se mandó
        e.idempotencyKey = idempotencyKey
        throw e
    }

    private fun path(id: String) = "$PATH/${segment(id)}"
}
