package ar.facture.sdk

import com.sun.net.httpserver.HttpServer
import java.math.BigDecimal
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray

/** Corre contra src/test/mock_server.py o la URL de FACTUREAR_TEST_BASE_URL. */
class FacturearTest {
    private val baseUrl = System.getenv("FACTUREAR_TEST_BASE_URL") ?: "http://127.0.0.1:8765"
    private val poll = 10.milliseconds
    private val api = Facturear("test_sk_mock", baseUrl)

    private fun invoice(total: Int, description: String? = null) = CreateInvoice(impTotal = total.toBigDecimal(), description = description)

    @Test
    fun `emite y espera el CAE`() = runBlocking {
        val invoice = api.invoices.createAndWait(invoice(15000, "Clase de guitarra"), poll = poll)
        assertEquals("success", invoice.status)
        assertEquals(Cae("75123456789012", "20270110"), caeOf(invoice))
        assertEquals(invoice, api.invoices.get(invoice.id))
    }

    @Test
    fun `la misma clave no duplica la factura`() = runBlocking {
        val key = UUID.randomUUID().toString()
        val first = api.invoices.create(invoice(100), key)
        val second = api.invoices.create(invoice(100), key)
        assertEquals(first.batchId, second.batchId)
        assertEquals(listOf(false, true, key), listOf(first.replayed, second.replayed, second.idempotencyKey))
        val error = assertFailsWith<ApiException> { api.invoices.create(invoice(200), key) }
        assertEquals(listOf(422, "IDEMPOTENCY_KEY_REUSED", key), listOf(error.status, error.code, error.idempotencyKey))
    }

    @Test
    fun `reintenta un 503, un 429 y un corte sin duplicar`() = runBlocking {
        assertFalse(api.invoices.create(invoice(1, "flaky")).replayed)
        assertFalse(api.invoices.create(invoice(1, "rate")).replayed)
        // La primera vez se encoló y se cortó la conexión: el reintento recibe esa misma respuesta
        assertTrue(api.invoices.create(invoice(1, "drop")).replayed)
    }

    @Test
    fun `sin reintentos, un corte avisa con la clave usada`() = runBlocking {
        val once = Facturear("test_sk_mock", baseUrl, maxRetries = 0)
        val key = "pedido-${UUID.randomUUID()}"
        val error = assertFailsWith<ConnectionException> { once.invoices.create(invoice(1, "drop"), key) }
        assertEquals(key, error.idempotencyKey)
        assertNotNull(error.cause)
        Unit
    }

    @Test
    fun `un rechazo de ARCA trae el motivo`() = runBlocking {
        val error = assertFailsWith<InvoiceRejectedException> { api.invoices.createAndWait(invoice(1, "reject"), poll = poll) }
        assertTrue(error.messages.first().startsWith("10016"))
        assertTrue(error.message!!.startsWith("10016"))
        assertEquals("error", error.item.status)
    }

    @Test
    fun `el motivo puede ser texto o lista`() {
        fun messages(responseBody: String?) = errorMessagesOf(BatchItem("job", "error", responseBody = responseBody?.let(json::parseToJsonElement)))
        assertEquals(listOf("uno"), messages("""{"errorMessages":"uno","error":"otro"}"""))
        assertEquals(listOf("uno", """{"code":1}"""), messages("""{"errorMessages":["uno",{"code":1}]}"""))
        assertEquals(listOf("otro"), messages("""{"errorMessages":null,"error":"otro"}"""))
        assertEquals(listOf("otro"), messages("""{"errorMessages":[],"error":"otro"}"""))
        assertEquals(emptyList(), messages(null))
        assertEquals(emptyList(), messages("\"texto\""))
    }

    @Test
    fun `si el lote no termina, avisa cuál es`() = runBlocking {
        val error = assertFailsWith<BatchTimeoutException> { api.invoices.createAndWait(invoice(1, "stuck"), wait = 30.milliseconds, poll = poll) }
        assertTrue(error.batchId.startsWith("bat_"))
    }

    @Test
    fun `los errores de la API traen código y qué hacer`() = runBlocking {
        val plan = assertFailsWith<ApiException> { api.invoices.create(invoice(1, "plan")) }
        assertEquals(listOf<Any?>(403, "PLAN_REQUIRED", "https://www.facture.ar/app/planes"), listOf(plan.status, plan.code, plan.body.text("upgradeUrl")))
        assertNotNull(plan.resolution)
        val invalid = assertFailsWith<ApiException> { api.invoices.create(invoice(0)) }
        assertEquals(400, invalid.status)
        assertEquals(1, invalid.details!!.jsonArray.size)
        val unauthorized = assertFailsWith<ApiException> { Facturear("mala", baseUrl).invoices.list() }
        assertEquals(listOf<Any>(401, "unauthorized"), listOf(unauthorized.status, unauthorized.code))
    }

    @Test
    fun `lotes - crear, agregar, esperar y reintentar`() = runBlocking {
        val queued = api.invoices.createBatch(listOf(invoice(10), invoice(20, "reject")))
        api.batches.add(queued.batchId, listOf(invoice(30)))
        val batch = api.batches.wait(queued.batchId, poll = poll)
        assertEquals(listOf<Any>("completed_with_errors", 2, 1), listOf(batch.status, batch.successfulItems, batch.failedItems))
        val failed = batch.items.first { it.status == "error" }
        assertEquals("pending", api.batches.retryItem(batch.id, failed.id).newStatus)
        assertEquals("completed", api.batches.wait(batch.id, poll = poll).status)
        assertEquals(1, api.batches.list(limit = 1).batches.size)
    }

    @Test
    fun `listar, PDF, XML, mail y anular`() = runBlocking {
        // El receptor es único para que otra corrida contra el mismo mock no cambie el resultado
        val receptor = "Ana Ñandú ${UUID.randomUUID()}"
        val invoice = api.invoices.createAndWait(invoice(500).copy(clientName = receptor), poll = poll)
        val page = api.invoices.list(receptor = receptor, limit = 5, status = "success")
        assertEquals(invoice, page.invoices.first())
        assertEquals(5, page.pagination.limit)
        assertEquals("%PDF-", api.invoices.pdf(invoice.id).decodeToString(0, 5))
        assertContains(api.invoices.xml(invoice.id), "FECAESolicitarResponse")
        assertEquals(listOf("ana@example.com"), api.invoices.email(invoice.id, listOf("ana@example.com")).to)
        assertEquals(InvoiceType.NOTA_CREDITO_C, api.invoices.voidAndWait(invoice.id, poll = poll).invoiceType)
        val error = assertFailsWith<ApiException> { api.invoices.void(invoice.id) }
        assertEquals(409, error.status)
        assertNotNull(error.body["creditNoteId"])
        Unit
    }

    @Test
    fun `manda todos los campos`() = runBlocking {
        val full = CreateInvoice(
            impTotal = BigDecimal("12100.10"), cuit = "20111111112", cuitId = "c1", description = "Venta", docTipo = DocType.CUIT, docNro = 20123456789,
            condicionIVAReceptorId = 1, clientName = "Juan Pérez", clientAddress = "Calle 1", condicionVenta = "contado", emailTo = listOf("ana@example.com"),
            invoiceType = InvoiceType.FACTURA_B, ptoVta = 3, concepto = 3, cbteFch = "20261228", fchServDesde = "20261201", fchServHasta = "20261231",
            fchVtoPago = "20270110", monId = "PES", monCotiz = BigDecimal.ONE,
            export = ExportData(
                212, 55000002126, "1 Main St", kind = 2, taxId = "12-3", language = 2, paymentDate = "20270110", paymentTerms = "30 días",
                incoterms = "FOB", incotermsDetail = "Buenos Aires", permit = "N", paidInSameCurrency = true, commercialNotes = "Nada",
            ),
            impNeto = BigDecimal("10000.10"), impIVA = 2100.toBigDecimal(), impTrib = BigDecimal.ZERO, impTotConc = BigDecimal.ZERO, impOpEx = BigDecimal.ZERO,
            iva = listOf(Iva(IvaRate.IVA_21, BigDecimal("10000.10"), 2100.toBigDecimal())),
            tributos = listOf(Tributo(7, "Percepción IIBB", 10000.toBigDecimal(), BigDecimal("3.5"), 350.toBigDecimal())),
            opcionales = listOf(Opcional("2101", "0000003100000000000001")), compradores = listOf(Comprador(80, 20123456789, 100.toBigDecimal())),
            periodoAsoc = PeriodoAsoc("20261201", "20261231"), actividades = listOf(Actividad(620100)),
            items = listOf(InvoiceLine("Clase", BigDecimal("0.1"), 100000.toBigDecimal(), BigDecimal.ZERO, 21.toBigDecimal(), 10000.toBigDecimal())),
            cbtesAsoc = listOf(CbteAsoc(6, 3, 12, "20111111112", "20261201")),
        )
        // El mock rechaza cualquier campo que no conozca y devuelve lo que recibió
        val sent = assertNotNull(api.invoices.createAndWait(full, poll = poll).feCAEReq)
        assertEquals(34, sent.size)
        assertEquals("20123456789", sent.text("docNro"))
        assertEquals(12100.1, sent.text("impTotal")!!.toDouble())
        val small = CreateInvoice(impTotal = BigDecimal("15000.10"), impNeto = BigDecimal("1.5E4"))
        assertEquals("""{"impTotal":15000.10,"impNeto":15000}""", json.encodeToJsonElement(small).toString())
    }

    @Test
    fun `webhooks - administrar`() = runBlocking {
        val url = "https://example.com/facturear"
        val events = listOf(WebhookEvent.INVOICE_COMPLETED)
        assertEquals("TEST_KEY_READ_ONLY", assertFailsWith<ApiException> { api.webhooks.create(url, events) }.code)
        val production = Facturear("prod_sk_mock", baseUrl)
        val created = production.webhooks.create(url, events)
        assertEquals("whsec_mock", created.secret)
        assertFalse(production.webhooks.update(created.id, isActive = false).isActive)
        assertTrue(production.webhooks.list().any { it.id == created.id })
        assertTrue(production.webhooks.delete(created.id))
    }

    @Test
    fun `webhooks - verificar la firma`() {
        val body = """{"id":"evt_1","event":"invoice.completed","nota":"ñ"}"""
        val v1 = "2f31fa4796029b784fe9935a545ef51042e48ecc01c8635cd97ccb195532bbfa"
        val signature = "t=1700000000,v1=$v1"
        val now = Instant.ofEpochSecond(1700000100)
        assertEquals("evt_1", verifyWebhook(body, signature, "whsec_test", now = now).id)
        assertEquals("evt_1", verifyWebhook(body.encodeToByteArray(), signature, "whsec_test", now = now).id)
        assertEquals("ñ", verifyWebhook(body, "t=1700000000,v1=00,v1=$v1", "whsec_test", now = now).raw.text("nota"))
        assertEquals("evt_1", verifyWebhook(body, signature, "whsec_test", tolerance = Duration.ZERO).id)

        fun rejected(body: String, signature: String?, secret: String, now: Long = 1700000100) =
            assertFailsWith<WebhookSignatureException> { verifyWebhook(body, signature, secret, now = Instant.ofEpochSecond(now)) }
        rejected("$body ", signature, "whsec_test")
        rejected(body, signature, "whsec_otro")
        rejected(body, signature, "")
        rejected(body, signature, "whsec_test", now = 1700000301)
        rejected(body, signature, "whsec_test", now = 1699999699)
        for (bad in listOf(null, "", "t=1700000000", "v1=00", "t=x,v1=zz")) rejected(body, bad, "whsec_test")
    }

    @Test
    fun `sin clave o con clave inválida avisa`() = runBlocking {
        assertContains(assertFailsWith<FacturearException> { Facturear("") }.message!!, "https://www.facture.ar/app/api-keys")
        assertFalse(assertFailsWith<FacturearException> { Facturear("test_sk_\nmala") }.message!!.contains("mala"))
        assertFailsWith<FacturearException> { api.invoices.create(invoice(1), "") }
        assertFailsWith<FacturearException> { api.invoices.create(invoice(1), "x".repeat(256)) }
        assertFalse(api.toString().contains("test_sk_mock"))
    }

    @Test
    fun `no sigue redirecciones y tolera errores sin JSON`() = withServer({ Answer(302, "<html>", "Location" to "/otro") }) { url, paths ->
        val error = assertFailsWith<ApiException> { Facturear("test_sk_mock", url).invoices.get("a/b") }
        assertEquals(listOf<Any>(302, "http_302", "HTTP 302"), listOf(error.status, error.code, error.message))
        assertEquals(listOf("/api/invoices/a%2Fb"), paths)
    }

    @Test
    fun `un POST sin clave no se reintenta`() = withServer({ Answer(503, "{}") }) { url, paths ->
        assertFailsWith<ApiException> { Facturear("test_sk_mock", url).invoices.email("inv_1", listOf("ana@example.com")) }
        assertEquals(1, paths.size)
        assertFailsWith<ApiException> { Facturear("test_sk_mock", url).request("post", "/api/x") }
        assertEquals(2, paths.size)
    }

    @Test
    fun `el tiempo máximo incluye el cuerpo`() = withServer({ Answer(200, null) }) { url, _ ->
        val slow = Facturear("test_sk_mock", url, timeout = 300.milliseconds, maxRetries = 0)
        withTimeout(5.seconds) { assertFailsWith<ConnectionException> { slow.invoices.get("inv_1") } }
    }

    @Test
    fun `cancelar la corrutina corta el pedido`() = withServer({ Answer(200, null) }) { url, paths ->
        val job = async { Facturear("test_sk_mock", url).invoices.get("inv_1") }
        while (paths.isEmpty()) delay(10)
        job.cancel()
        withTimeout(5.seconds) { assertFailsWith<CancellationException> { job.await() } }
        assertEquals(1, paths.size)
    }

    @Test
    fun `si se corta la espera, el error trae la clave de la factura`() =
        withServer({ path -> if ("batches" in path) Answer(500, "no es JSON") else Answer(200, """{"batchId":"bat_1"}""") }) { url, _ ->
            val error = assertFailsWith<ApiException> { Facturear("test_sk_mock", url, maxRetries = 0).invoices.createAndWait(invoice(1), "pedido-1") }
            assertEquals(listOf("http_500", "pedido-1"), listOf(error.code, error.idempotencyKey))
            for (description in listOf("reject", "stuck")) {
                val key = java.util.UUID.randomUUID().toString()
                val failure = assertFailsWith<FacturearException> { api.invoices.createAndWait(invoice(1, description), key, 500.milliseconds, poll) }
                assertEquals(key, failure.idempotencyKey)
            }
        }

    @Test
    fun `una respuesta que no es JSON trae la clave`() = withServer({ Answer(200, "<html>") }) { url, _ ->
        val error = assertFailsWith<ApiException> { Facturear("test_sk_mock", url).invoices.create(invoice(1), "pedido-1") }
        assertEquals(listOf("http_200", "pedido-1"), listOf(error.code, error.idempotencyKey))
    }

    /** Sin cuerpo, la respuesta queda a medias. */
    private class Answer(val status: Int, val body: String?, vararg val headers: Pair<String, String>)

    /** Un servidor para lo que el mock no cubre. */
    private fun withServer(answer: (String) -> Answer, block: suspend CoroutineScope.(String, List<String>) -> Unit) {
        val paths = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { exchange ->
            val reply = answer(exchange.requestURI.rawPath)
            reply.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
            val body = (reply.body ?: "{").encodeToByteArray()
            exchange.sendResponseHeaders(reply.status, if (reply.body == null) 100 else body.size.toLong())
            exchange.responseBody.write(body)
            exchange.responseBody.flush()
            paths.add(exchange.requestURI.rawPath)
            if (reply.body != null) exchange.close()
        }
        server.start()
        try {
            runBlocking { block("http://127.0.0.1:${server.address.port}", paths) }
        } finally {
            server.stop(0)
        }
    }
}
