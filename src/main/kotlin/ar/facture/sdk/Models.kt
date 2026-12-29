package ar.facture.sdk

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Un pedido aceptado y encolado. */
@Serializable
public data class Queued(
    val batchId: String,
    /** La clave con la que se mandó. Guardala: reenviar con la misma no duplica la factura. */
    val idempotencyKey: String,
    /** true si es la respuesta guardada de un pedido anterior con la misma clave. */
    val replayed: Boolean,
    val status: String = "processing",
    val batch: Boolean = false,
    val count: Int? = null,
    val message: String? = null,
)

/** Una anulación encolada. */
@Serializable
public data class QueuedCreditNote(
    val batchId: String,
    /** La factura que se anula, por ejemplo "Factura C 0003-00000012". */
    val voids: String,
    /** La clave con la que se mandó. Guardala: reenviar con la misma no anula dos veces. */
    val idempotencyKey: String,
    /** true si es la respuesta guardada de un pedido anterior con la misma clave. */
    val replayed: Boolean,
    val status: String = "processing",
    val message: String? = null,
)

/** Un comprobante emitido. */
@Serializable
public data class Invoice(
    val id: String,
    /** `success`, `error` o `processing`. */
    val status: String,
    /** `production` o `homologation`. */
    val environment: String? = null,
    val amount: Amount? = null,
    val voucherNumber: Int? = null,
    val ptoVta: Int? = null,
    /** Código de ARCA, ver [InvoiceType]. */
    val invoiceType: Int? = null,
    val description: String? = null,
    val errorMessage: String? = null,
    /** Lo que se mandó a ARCA. */
    val feCAEReq: JsonObject? = null,
    /** Lo que respondió ARCA. Para el CAE, usá [caeOf]. */
    val feCabResp: JsonObject? = null,
    /** El CUIT emisor; el número está en `number`. */
    val cuit: JsonObject? = null,
    /** Id de la nota de crédito que la anuló, si hay una (solo en [Invoices.list]). */
    val voidedBy: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    /** La respuesta completa, con los campos que el SDK no conoce. */
    val raw: JsonObject = JsonObject(emptyMap()),
)

/** Una página de facturas. */
public data class InvoicePage(val invoices: List<Invoice>, val pagination: Pagination)

/** Una página de lotes en resumen. Para ver las facturas de uno, usá [Batches.get]. */
@Serializable
public data class BatchPage(val batches: List<JsonObject> = emptyList(), val pagination: Pagination = Pagination())

@Serializable
public data class Pagination(
    val page: Int = 1,
    val limit: Int = 0,
    val totalCount: Int = 0,
    val totalPages: Int = 0,
    val hasNextPage: Boolean = false,
    val hasPrevPage: Boolean = false,
)

/** Un lote de facturas. */
@Serializable
public data class Batch(
    val id: String,
    /** `pending`, `processing`, `completed`, `completed_with_errors` o `error`. */
    val status: String,
    val totalItems: Int = 0,
    val processedItems: Int = 0,
    val successfulItems: Int = 0,
    val failedItems: Int = 0,
    val environment: String? = null,
    val items: List<BatchItem> = emptyList(),
    val createdAt: String? = null,
    val updatedAt: String? = null,
)

/** Una factura dentro de un lote. */
@Serializable
public data class BatchItem(
    val id: String,
    /** `pending`, `processing`, `completed` o `error`. */
    val status: String,
    /** Posición en el pedido. */
    val order: Int = 0,
    /** La factura como se encoló. */
    val requestBody: JsonObject? = null,
    /** El resultado, o null si todavía no hay. Para los rechazos, usá [errorMessagesOf]. */
    val responseBody: JsonElement? = null,
    val cuit: JsonObject? = null,
)

@Serializable
public data class EmailResult(val sent: Boolean = false, val to: List<String> = emptyList())

@Serializable
public data class RetryResult(val success: Boolean, val itemId: String? = null, val newStatus: String? = null, val manualRetryCount: Int? = null)

/** Eventos que puede avisar un webhook. */
public object WebhookEvent {
    public const val INVOICE_COMPLETED: String = "invoice.completed"
    public const val INVOICE_FAILED: String = "invoice.failed"
    public const val BATCH_COMPLETED: String = "batch.completed"
    public const val DRAFT_REVIEW_REQUIRED: String = "draft.review_required"
    public const val DFE_MESSAGE_RECEIVED: String = "dfe.message.received"
    public const val TAX_ACCOUNT_UPDATED: String = "tax_account.updated"
}

@Serializable
public data class Webhook(
    val id: String,
    val url: String,
    /** Ver [WebhookEvent]. */
    val events: List<String> = emptyList(),
    val headers: Map<String, String>? = null,
    val isActive: Boolean = false,
    /** El secreto de firma. Viene solo al crear el webhook. */
    val secret: String? = null,
)

/** Lo que llega a tu servidor. Los campos propios de cada evento están en [raw]. */
@Serializable
public data class WebhookPayload(
    /** El mismo en cada reintento: usalo para no procesar dos veces el mismo evento. */
    val id: String,
    /** Ver [WebhookEvent]. */
    val event: String,
    val environment: String? = null,
    val timestamp: String? = null,
    val raw: JsonObject = JsonObject(emptyMap()),
)

/** Código de Autorización Electrónico de ARCA. [expiresAt] es el vencimiento, AAAAMMDD. */
public data class Cae(val cae: String, val expiresAt: String)
