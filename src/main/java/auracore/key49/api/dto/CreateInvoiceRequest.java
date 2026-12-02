package auracore.key49.api.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * DTO de request para crear una factura electrónica.
 * Los nombres de campo se serializan a snake_case automáticamente por la configuración global de Jackson.
 */
public record CreateInvoiceRequest(
        String establishment,
        String issuePoint,
        String sequenceNumber,
        LocalDate issueDate,
        String accessKey,
        RecipientRequest recipient,
        List<ItemRequest> items,
        List<PaymentRequest> payments,
        String licensePlate,
        Map<String, String> additionalInfo) {

    /**
     * Constructor de compatibilidad para los requests que no informan placa
     * (clientes que no venden combustibles). Mantiene el contrato previo.
     */
    public CreateInvoiceRequest(
            String establishment,
            String issuePoint,
            String sequenceNumber,
            LocalDate issueDate,
            String accessKey,
            RecipientRequest recipient,
            List<ItemRequest> items,
            List<PaymentRequest> payments,
            Map<String, String> additionalInfo) {
        this(establishment, issuePoint, sequenceNumber, issueDate, accessKey, recipient,
                items, payments, null, additionalInfo);
    }

    public record RecipientRequest(
            String idType,
            String id,
            String name,
            String address,
            String email,
            String phone) {
    }

    public record ItemRequest(
            String mainCode,
            String auxiliaryCode,
            String description,
            String unitOfMeasure,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal discount,
            List<TaxRequest> taxes) {
    }

    public record TaxRequest(
            String code,
            String rateCode,
            BigDecimal rate) {
    }

    public record PaymentRequest(
            String paymentMethod,
            BigDecimal total,
            int term,
            String timeUnit) {
    }
}
