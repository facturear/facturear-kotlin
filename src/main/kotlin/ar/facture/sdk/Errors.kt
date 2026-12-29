package ar.facture.sdk

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Base de todos los errores del SDK. */
public open class FacturearException(message: String, cause: Throwable? = null, idempotencyKey: String? = null) : RuntimeException(message, cause) {
    /** La clave del pedido, si llevaba una. Reintentá con la misma: con otra saldría una segunda factura. */
    public var idempotencyKey: String? = idempotencyKey
        internal set
}

/** La API respondió con un error. [code] es estable: usalo para decidir qué hacer. */
public class ApiException(
    public val status: Int,
    public val code: String,
    override val message: String,
    /** El cuerpo entero de la respuesta. Queda vacío si no era JSON. */
    public val body: JsonObject,
    idempotencyKey: String? = null,
    cause: Throwable? = null,
) : FacturearException(message, cause, idempotencyKey) {
    /** Qué conviene hacer, en palabras de la API. */
    public val resolution: String? get() = body.text("resolution")

    /** Errores de validación, si los hay. */
    public val details: JsonElement? get() = body["details"]
}

/** No hubo respuesta: se cortó la conexión o se acabó el tiempo. */
public class ConnectionException(
    message: String,
    idempotencyKey: String? = null,
    cause: Throwable? = null,
) : FacturearException(message, cause, idempotencyKey)

/** ARCA rechazó la factura, o no pasó la validación. Corregila y mandala con una clave nueva. */
public class InvoiceRejectedException(
    public val messages: List<String>,
    public val batchId: String,
    public val item: BatchItem,
) : FacturearException(messages.joinToString("; ").ifEmpty { "La factura fue rechazada" })

/**
 * El lote no terminó en el tiempo pedido. La factura todavía puede salir autorizada: seguí el lote con
 * [Batches.wait] y no la emitas de nuevo con otra clave.
 */
public class BatchTimeoutException(public val batchId: String) :
    FacturearException("El lote $batchId no terminó a tiempo. Seguilo con batches.wait() y no emitas la factura de nuevo: todavía puede salir autorizada.")

/** El aviso no está firmado por facture.ar, o es viejo. No lo proceses. */
public class WebhookSignatureException(message: String) : FacturearException(message)
