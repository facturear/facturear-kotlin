package ar.facture.sdk

import java.math.BigDecimal
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.jsonPrimitive

/** Un importe o una cantidad. Viaja como número JSON, con los mismos dígitos. */
public typealias Amount = @Serializable(AmountSerializer::class) BigDecimal

/** Códigos de ARCA para `invoiceType`. */
public object InvoiceType {
    public const val FACTURA_A: Int = 1
    public const val NOTA_DEBITO_A: Int = 2
    public const val NOTA_CREDITO_A: Int = 3
    public const val FACTURA_B: Int = 6
    public const val NOTA_DEBITO_B: Int = 7
    public const val NOTA_CREDITO_B: Int = 8
    public const val FACTURA_C: Int = 11
    public const val NOTA_DEBITO_C: Int = 12
    public const val NOTA_CREDITO_C: Int = 13
    public const val FACTURA_E: Int = 19
    public const val NOTA_DEBITO_E: Int = 20
    public const val NOTA_CREDITO_E: Int = 21
}

/** Códigos de ARCA para `docTipo`. */
public object DocType {
    public const val CUIT: Int = 80
    public const val CUIL: Int = 86
    public const val DNI: Int = 96
    public const val CONSUMIDOR_FINAL: Int = 99
}

/** Códigos de ARCA para [Iva.id]. */
public object IvaRate {
    public const val IVA_0: Int = 3
    public const val IVA_10_5: Int = 4
    public const val IVA_21: Int = 5
    public const val IVA_27: Int = 6
    public const val IVA_5: Int = 8
    public const val IVA_2_5: Int = 9
}

/** Una factura para emitir. Solo [impTotal] es obligatorio: el resto sale de la configuración del CUIT. */
@Serializable
public data class CreateInvoice(
    /** Total, con IVA y tributos incluidos. */
    val impTotal: Amount,
    /** CUIT emisor. Si no se manda, se usa el CUIT por defecto de la cuenta. */
    val cuit: String? = null,
    val cuitId: String? = null,
    val description: String? = null,
    /** Código de ARCA, ver [DocType]. Por defecto 99, consumidor final. */
    val docTipo: Int? = null,
    val docNro: Long? = null,
    /** Condición frente al IVA del receptor: 1 responsable inscripto, 5 consumidor final, 6 monotributo. */
    val condicionIVAReceptorId: Int? = null,
    val clientName: String? = null,
    val clientAddress: String? = null,
    /** `contado`, `cuenta_corriente`, `tarjeta_debito`, `tarjeta_credito`, `transferencia`, `cheque` u `otra`. */
    val condicionVenta: String? = null,
    /** Manda el PDF a estos mails cuando ARCA autoriza (hasta 5). */
    val emailTo: List<String>? = null,
    /** Código de ARCA, ver [InvoiceType]. */
    val invoiceType: Int? = null,
    val ptoVta: Int? = null,
    /** 1 productos, 2 servicios, 3 los dos. */
    val concepto: Int? = null,
    /** Fecha del comprobante, AAAAMMDD. */
    val cbteFch: String? = null,
    val fchServDesde: String? = null,
    val fchServHasta: String? = null,
    val fchVtoPago: String? = null,
    /** Moneda, código de ARCA: PES, DOL, 060 (euro). */
    val monId: String? = null,
    val monCotiz: Amount? = null,
    /** Datos del cliente del exterior, para la Factura E. */
    val export: ExportData? = null,
    val impNeto: Amount? = null,
    val impIVA: Amount? = null,
    val impTrib: Amount? = null,
    val impTotConc: Amount? = null,
    val impOpEx: Amount? = null,
    /** Desglose por alícuota. */
    val iva: List<Iva>? = null,
    val tributos: List<Tributo>? = null,
    val opcionales: List<Opcional>? = null,
    val compradores: List<Comprador>? = null,
    val periodoAsoc: PeriodoAsoc? = null,
    val actividades: List<Actividad>? = null,
    /** Renglones que se imprimen en el comprobante. */
    val items: List<InvoiceLine>? = null,
    /** Comprobantes asociados: ARCA los exige en notas de crédito y débito. */
    val cbtesAsoc: List<CbteAsoc>? = null,
)

/** Un renglón del comprobante. */
@Serializable
public data class InvoiceLine(
    val description: String,
    val quantity: Amount,
    val unitPrice: Amount,
    /** Porcentaje de descuento, de 0 a 100. */
    val discount: Amount,
    /** Porcentaje de IVA. En comprobantes C va 0. */
    val ivaRate: Amount,
    val subtotal: Amount,
)

/** Datos del cliente del exterior, para la Factura E. */
@Serializable
public data class ExportData(
    /** Código de país de ARCA (212 es Estados Unidos). */
    val country: Int,
    /** CUIT país de ARCA. */
    val countryCuit: Long,
    val clientAddress: String,
    /** 1 bienes, 2 servicios, 4 otros. */
    val kind: Int? = null,
    val taxId: String? = null,
    /** 1 español, 2 inglés, 3 portugués. */
    val language: Int? = null,
    val paymentDate: String? = null,
    val paymentTerms: String? = null,
    val incoterms: String? = null,
    val incotermsDetail: String? = null,
    /** `S` o `N`. */
    val permit: String? = null,
    val paidInSameCurrency: Boolean? = null,
    val commercialNotes: String? = null,
)

/** IVA de una alícuota. [id] es el código de ARCA, ver [IvaRate]. */
@Serializable
public data class Iva(val id: Int, val baseImp: Amount, val importe: Amount)

/** Otro tributo de ARCA, por ejemplo una percepción. [alic] es el porcentaje. */
@Serializable
public data class Tributo(val id: Int, val desc: String, val baseImp: Amount, val alic: Amount, val importe: Amount)

/** Un dato opcional de ARCA, por ejemplo el CBU en una Factura de Crédito MiPyME. */
@Serializable
public data class Opcional(val id: String, val valor: String)

/** Uno de varios receptores del mismo comprobante. */
@Serializable
public data class Comprador(val docTipo: Int, val docNro: Long, val porcentaje: Amount)

/** El período al que se refiere una nota de crédito o débito, en AAAAMMDD. */
@Serializable
public data class PeriodoAsoc(val fchDesde: String, val fchHasta: String)

/** Código de actividad del emisor. */
@Serializable
public data class Actividad(val id: Long)

/** Un comprobante asociado. */
@Serializable
public data class CbteAsoc(val tipo: Int, val ptoVta: Int, val nro: Long, val cuit: String? = null, val cbteFch: String? = null)

/** Escribe un [BigDecimal] como número JSON, sin pasar por `Double`. */
public object AmountSerializer : KSerializer<BigDecimal> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("ar.facture.sdk.Amount", PrimitiveKind.DOUBLE)

    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: BigDecimal) {
        (encoder as JsonEncoder).encodeJsonElement(JsonUnquotedLiteral(value.toPlainString()))
    }

    override fun deserialize(decoder: Decoder): BigDecimal = (decoder as JsonDecoder).decodeJsonElement().jsonPrimitive.content.toBigDecimal()
}
