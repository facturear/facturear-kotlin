# facturear-kotlin

SDK de [facture.ar](https://www.facture.ar) para Kotlin, con corrutinas. Emite facturas electrónicas de ARCA (ex AFIP) con CAE: A, B, C, E y M, con sus notas de crédito y débito.

- Sin certificados ni WSAA en tu código: el CUIT se configura una vez en facture.ar.
- No duplica facturas: cada pedido lleva una `Idempotency-Key` y los reintentos usan la misma.
- Tipos completos y solo dos dependencias: kotlinx.coroutines y kotlinx.serialization.
- Las pruebas en homologación son gratis y no tienen límite.

*In English: [below](#in-english).*

## Instalación

Necesita Kotlin 2.1 y Java 11, o más nuevos. Se instala desde GitHub con [JitPack](https://jitpack.io). En `build.gradle.kts`:

```kotlin
repositories {
    mavenCentral()
    maven("https://jitpack.io")
}

dependencies {
    implementation("com.github.facturear:facturear-kotlin:v0.1.0")
}
```

Creá una API key en [facture.ar/app/api-keys](https://www.facture.ar/app/api-keys) y guardala en `FACTUREAR_API_KEY`. La clave define el entorno: con `test_sk_` las facturas son de prueba, sin valor fiscal; con `prod_sk_` son comprobantes reales. Emitir en producción por API necesita un [plan pago](https://www.facture.ar/precios).

## Emitir una factura

```kotlin
import ar.facture.sdk.*

suspend fun main() {
    val api = Facturear() // lee FACTUREAR_API_KEY

    val factura = api.invoices.createAndWait(
        CreateInvoice(
            impTotal = 15000.toBigDecimal(), // con centavos: "15000.50".toBigDecimal()
            description = "Clase de guitarra",
        ),
    )

    println("${factura.voucherNumber} ${caeOf(factura)?.cae}")
}
```

Solo `impTotal` es obligatorio: el tipo de comprobante, el punto de venta y el concepto salen de la configuración de tu CUIT. Los campos tienen los nombres de ARCA y están todos en la [referencia de la API](https://docs.facture.ar/es/api-reference/index).

Una Factura B a un DNI, con el IVA discriminado y envío por mail:

```kotlin
api.invoices.createAndWait(
    CreateInvoice(
        invoiceType = InvoiceType.FACTURA_B,
        docTipo = DocType.DNI,
        docNro = 30111222,
        condicionIVAReceptorId = 5,
        clientName = "Juan Pérez",
        impNeto = 10000.toBigDecimal(),
        impIVA = 2100.toBigDecimal(),
        impTotal = 12100.toBigDecimal(),
        iva = listOf(Iva(IvaRate.IVA_21, baseImp = 10000.toBigDecimal(), importe = 2100.toBigDecimal())),
        emailTo = listOf("cliente@example.com"),
    ),
)
```

## Reintentar sin duplicar

El SDK reintenta solo los cortes, los `5xx` y los `429`, siempre con la misma clave. Si tu proceso se puede caer en el medio, usá una clave propia, por ejemplo el número de pedido, y repetí el mismo pedido con ella:

```kotlin
api.invoices.createAndWait(factura, idempotencyKey = "pedido-${pedido.id}")
```

## Errores

Todos extienden `FacturearException`.

| Error | Qué pasó | Qué hacer |
| --- | --- | --- |
| `InvoiceRejectedException` | ARCA la rechazó. El motivo está en `messages` | Corregila y mandala con una clave nueva |
| `BatchTimeoutException` | ARCA todavía no respondió | Seguí el lote con `api.batches.wait(error.batchId)`. No la emitas de nuevo: puede salir autorizada |
| `ApiException` | La API no aceptó el pedido: `status`, `code`, `message`, `resolution` | Decidí según `code` |
| `ConnectionException` | No hubo respuesta | Reintentá con `error.idempotencyKey` |

## Todo lo que hace

| Método | Para qué |
| --- | --- |
| `invoices.create`, `createAndWait`, `createBatch` | Emitir una factura o hasta 500 juntas |
| `invoices.list`, `get`, `pdf`, `xml` | Buscar facturas y bajar el PDF o la respuesta de ARCA |
| `invoices.email` | Mandar el PDF por mail |
| `invoices.void`, `voidAndWait` | Anular con una nota de crédito por el total |
| `batches.get`, `list`, `add`, `wait`, `retryItem` | Seguir y completar lotes |
| `webhooks.list`, `create`, `update`, `delete` | Administrar avisos (con clave de producción) |
| `verifyWebhook` | Comprobar la firma de un aviso |

## Webhooks

`verifyWebhook` necesita el cuerpo tal como llegó, antes de convertirlo de JSON. Con Ktor:

```kotlin
routing {
    post("/webhooks/facturear") {
        val firma = call.request.headers["Facturear-Signature"]
        val aviso = verifyWebhook(call.receive<ByteArray>(), firma, System.getenv("FACTUREAR_WEBHOOK_SECRET"))
        if (aviso.event == WebhookEvent.INVOICE_COMPLETED) println(aviso.raw["invoice"])
        call.respond(HttpStatusCode.OK)
    }
}
```

## In English

Kotlin SDK, with coroutines, for [facture.ar](https://www.facture.ar): issue Argentine electronic invoices (ARCA, formerly AFIP) and get the CAE, without handling WSAA certificates. Create a free test key at [facture.ar/app/api-keys](https://www.facture.ar/app/api-keys), set `FACTUREAR_API_KEY` and call `api.invoices.createAndWait(CreateInvoice(impTotal = 15000.toBigDecimal()))`. Retries reuse the same `Idempotency-Key`, so a network failure never issues the same invoice twice. Test keys run in ARCA homologation, free and without limits; production keys issue real vouchers.

## Más

- [Otros lenguajes](https://github.com/facturear)
- [Facturar desde Claude, ChatGPT o Cursor (MCP)](https://github.com/facturear/facturear-mcp)
- [Documentación](https://docs.facture.ar) y [OpenAPI](https://www.facture.ar/openapi.json)
- Ayuda: [facture.ar/soporte](https://www.facture.ar/soporte)

## Desarrollo

```bash
python3 src/test/mock_server.py &   # imita la API; no emite nada
./gradlew build
```

Licencia MIT.
