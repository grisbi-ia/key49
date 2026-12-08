package auracore.key49.api.service;

import auracore.key49.api.dto.CreateInvoiceRequest;
import auracore.key49.api.dto.CreateInvoiceRequest.ItemRequest;
import auracore.key49.api.dto.CreateInvoiceRequest.TaxRequest;
import auracore.key49.api.exception.BusinessException;
import auracore.key49.api.exception.DuplicateDocumentException;
import auracore.key49.api.exception.BusinessException.FieldError;
import auracore.key49.admin.metrics.DocumentMetrics;
import auracore.key49.core.Key49Constants;
import auracore.key49.core.service.QuotaService;
import auracore.key49.core.model.Document;
import auracore.key49.core.model.OutboxEvent;
import auracore.key49.core.model.enums.DocumentStatus;
import auracore.key49.core.model.enums.DocumentType;
import auracore.key49.core.model.enums.IdentificationType;
import auracore.key49.core.model.enums.PaymentMethod;
import auracore.key49.core.model.enums.TaxType;
import auracore.key49.core.model.enums.VatRate;
import auracore.key49.core.tenant.TenantConnectionManager;
import auracore.key49.core.tenant.TenantContext;
import auracore.key49.core.repository.TenantRepository;
import auracore.key49.core.model.enums.SriEnvironment;
import auracore.key49.core.validation.SriValidator;
import auracore.key49.xml.accesskey.AccessKeyGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Servicio de negocio para operaciones sobre facturas electrónicas.
 */
@ApplicationScoped
public class InvoiceService {

    @Inject
    Logger log;

    @Inject
    TenantContext tenantContext;

    @Inject
    TenantConnectionManager tcm;

    @Inject
    ObjectMapper objectMapper;

    @Inject
    DocumentMetrics documentMetrics;

    @Inject
    QuotaService quotaService;

    @Inject
    TenantRepository tenantRepository;

    /**
     * Antigüedad máxima aceptada para {@code issue_date}. En operación normal la
     * factura se envía el mismo día, pero la emisión offline (POS que imprime y
     * sincroniza después) puede retrasarse horas o días por fuerza mayor.
     */
    @ConfigProperty(name = "key49.invoice.max-issue-date-age-days", defaultValue = "3")
    int maxIssueDateAgeDays;

    // ── Crear factura ──
    public Document createInvoice(CreateInvoiceRequest request, String idempotencyKey, String requestIp) {
        validateCreateRequest(request);
        validateClientAccessKey(request);

        final boolean[] created = {false};
        var doc = tcm.withTenantTransaction(tenantContext.getSchemaName(), em -> {
            if (idempotencyKey != null) {
                Document existing = em.createQuery(
                        "FROM Document d WHERE d.idempotencyKey = :key", Document.class)
                        .setParameter("key", idempotencyKey)
                        .getResultStream().findFirst().orElse(null);
                if (existing != null) {
                    log.infof("Idempotent request found | docId=%s key=%s", existing.id, idempotencyKey);
                    return existing;
                }
            }
            created[0] = true;
            return checkUniquenessAndPersist(em, request, idempotencyKey, requestIp);
        });
        if (created[0]) {
            documentMetrics.recordCreated(tenantContext.getSchemaName(), doc.documentType);
        }
        return doc;
    }

    /**
     * Valida la clave de acceso enviada por el cliente contra los datos del tenant.
     *
     * <p>Regla del contrato de emisión offline: si el cliente envía su clave, Key49
     * la acepta tal cual cuando es correcta y **rechaza** el request cuando no lo
     * es. Key49 <b>nunca</b> sustituye una clave enviada por otra: el comprobante
     * ya fue impreso con esa clave en el punto de venta.</p>
     *
     * <p>Si la clave no se envía, no se valida aquí: Key49 la genera al firmar.</p>
     */
    void validateClientAccessKey(CreateInvoiceRequest request) {
        var accessKey = request.accessKey();
        if (accessKey == null || accessKey.isBlank()) {
            return; // Key49 generará la clave al firmar
        }

        var tenant = tenantRepository.findBySchemaName(tenantContext.getSchemaName());
        if (tenant == null) {
            throw new BusinessException("TENANT_NOT_FOUND",
                    "Tenant not found: " + tenantContext.getSchemaName(), 500);
        }

        var environment = "production".equals(tenant.environment)
                ? SriEnvironment.PRODUCTION : SriEnvironment.TEST;

        var rejection = AccessKeyGenerator.validate(
                accessKey, request.issueDate(), DocumentType.INVOICE, tenant.ruc, environment,
                request.establishment(), request.issuePoint(), request.sequenceNumber());

        if (rejection != AccessKeyGenerator.AccessKeyRejection.NONE) {
            log.warnf("InvoiceService: client access_key rejected (%s) | tenant=%s est=%s pto=%s sec=%s key=%s",
                    rejection, tenantContext.getSchemaName(), request.establishment(),
                    request.issuePoint(), request.sequenceNumber(), accessKey);
            throw new BusinessException("VALIDATION_ERROR", "Request contains invalid fields", 400,
                    List.of(new FieldError("access_key",
                            "Client-provided access key is invalid for this tenant: " + rejection.name(),
                            rejection.name())));
        }
    }

    private Document checkUniquenessAndPersist(EntityManager em, CreateInvoiceRequest request,
            String idempotencyKey, String requestIp) {
        Document existing = em.createQuery(
                "FROM Document d WHERE d.documentType = :dt AND d.establishment = :est "
                + "AND d.issuePoint = :ip AND d.sequenceNumber = :sn", Document.class)
                .setParameter("dt", DocumentType.INVOICE.sriCode())
                .setParameter("est", request.establishment())
                .setParameter("ip", request.issuePoint())
                .setParameter("sn", request.sequenceNumber())
                .getResultStream().findFirst().orElse(null);

        if (existing == null) {
            quotaService.reserveQuota(em, tenantContext.getTenantId());
            return persistNewDocument(em, request, idempotencyKey, requestIp);
        }

        if (existing.status.isRetryableTerminal()) {
            quotaService.reserveQuota(em, tenantContext.getTenantId());
            return recycleDocument(em, existing, request, idempotencyKey, requestIp);
        }

        var docNumber = "%s-%s-%s".formatted(request.establishment(), request.issuePoint(), request.sequenceNumber());
        throw new DuplicateDocumentException(
                "DUPLICATE_DOCUMENT",
                "Invoice %s already exists with status %s".formatted(docNumber, existing.status.name()),
                existing.id, existing.status.name(), existing.accessKey, existing.authorizationDate);
    }

    private Document recycleDocument(EntityManager em, Document doc, CreateInvoiceRequest request,
            String idempotencyKey, String requestIp) {
        log.infof("Recycling failed document %s (was %s) for resubmission", doc.id, doc.status);

        doc.issueDate = request.issueDate();
        // La clave ya impresa en el ticket no se reemplaza por otra: si el reenvío
        // trae una clave distinta se registra el cambio (el comprobante anterior
        // nunca fue autorizado) y, si no trae, se conserva la que ya estaba.
        var incomingKey = request.accessKey();
        if (incomingKey != null && !incomingKey.isBlank()) {
            if (doc.accessKey != null && !doc.accessKey.equals(incomingKey)) {
                log.warnf("InvoiceService: recycling document %s with a DIFFERENT access_key (was %s, now %s)",
                        doc.id, doc.accessKey, incomingKey);
            }
            doc.accessKey = incomingKey;
        } else if (doc.accessKey == null) {
            log.infof("InvoiceService: recycling document %s without access_key — Key49 will generate one", doc.id);
        }
        doc.recipientIdType = request.recipient().idType();
        doc.recipientId = request.recipient().id();
        doc.recipientName = request.recipient().name();
        doc.recipientEmail = request.recipient().email();
        doc.recipientAddress = request.recipient().address();
        doc.recipientPhone = request.recipient().phone();
        doc.idempotencyKey = idempotencyKey;
        doc.requestIp = requestIp;

        computeAndSetTotals(doc, request.items());

        try {
            doc.requestPayload = objectMapper.writeValueAsString(request);
        } catch (Exception e) {
            throw new RuntimeException("Failed to serialize request payload", e);
        }

        doc.status = DocumentStatus.CREATED;
        doc.authorizationNumber = null;
        doc.authorizationDate = null;
        doc.sriSubmissionDate = null;
        doc.lastErrorCode = null;
        doc.lastErrorMessage = null;
        doc.sriMessages = null;
        doc.unsignedXmlPath = null;
        doc.signedXmlPath = null;
        doc.authorizedXmlPath = null;
        doc.ridePath = null;
        doc.retryCount = 0;
        doc.nextRetryAt = null;
        doc.updatedAt = Instant.now();

        em.merge(doc);
        var outbox = OutboxEvent.create(doc.id, "doc.sign", "{}");
        em.persist(outbox);
        em.flush();
        return doc;
    }

    private Document persistNewDocument(EntityManager em, CreateInvoiceRequest request,
            String idempotencyKey, String requestIp) {
        var doc = new Document();
        doc.documentType = DocumentType.INVOICE.sriCode();
        doc.establishment = request.establishment();
        doc.issuePoint = request.issuePoint();
        doc.sequenceNumber = request.sequenceNumber();
        doc.issueDate = request.issueDate();
        // Clave enviada por el cliente (emisión offline): se persiste tal cual para
        // que el firmador la use. Si no viene, queda null y Key49 la genera.
        doc.accessKey = request.accessKey();
        doc.recipientIdType = request.recipient().idType();
        doc.recipientId = request.recipient().id();
        doc.recipientName = request.recipient().name();
        doc.recipientEmail = request.recipient().email();
        doc.recipientAddress = request.recipient().address();
        doc.recipientPhone = request.recipient().phone();
        doc.requestOrigin = "JSON";
        doc.idempotencyKey = idempotencyKey;
        doc.requestIp = requestIp;
        doc.status = DocumentStatus.CREATED;
        doc.createdAt = Instant.now();
        doc.updatedAt = Instant.now();

        computeAndSetTotals(doc, request.items());

        try {
            doc.requestPayload = objectMapper.writeValueAsString(request);
        } catch (Exception e) {
            throw new RuntimeException("Failed to serialize request payload", e);
        }

        em.persist(doc);
        var outbox = OutboxEvent.create(doc.id, "doc.sign", "{}");
        em.persist(outbox);
        em.flush();
        return doc;
    }

    // ── Consultar factura por ID ──
    public Document findById(UUID id) {
        Document doc = tcm.withTenantSession(tenantContext.getSchemaName(), em
                -> em.find(Document.class, id));
        if (doc == null) {
            throw new BusinessException("DOCUMENT_NOT_FOUND", "Document not found: " + id, 404);
        }
        return doc;
    }

    // ── Listar facturas con filtros y paginación ──
    public PagedResult listInvoices(String status, LocalDate dateFrom, LocalDate dateTo,
            String recipientId, String accessKey, String documentType,
            int page, int perPage, String sort) {
        int safePage = Math.max(1, page);
        int safePerPage = Math.max(1, Math.min(100, perPage));

        return tcm.withTenantSession(tenantContext.getSchemaName(), em -> {
            var hql = new StringBuilder("FROM Document d WHERE d.documentType = :dt");
            Map<String, Object> params = new HashMap<>();
            params.put("dt", documentType != null ? documentType : DocumentType.INVOICE.sriCode());

            if (status != null && !status.isBlank()) {
                hql.append(" AND d.status = :status");
                params.put("status", DocumentStatus.valueOf(status));
            }
            if (dateFrom != null) {
                hql.append(" AND d.issueDate >= :dateFrom");
                params.put("dateFrom", dateFrom);
            }
            if (dateTo != null) {
                hql.append(" AND d.issueDate <= :dateTo");
                params.put("dateTo", dateTo);
            }
            if (recipientId != null && !recipientId.isBlank()) {
                hql.append(" AND d.recipientId = :recipientId");
                params.put("recipientId", recipientId);
            }
            if (accessKey != null && !accessKey.isBlank()) {
                hql.append(" AND d.accessKey = :accessKey");
                params.put("accessKey", accessKey);
            }

            String countHql = "SELECT count(d) " + hql;
            hql.append(resolveOrderBy(sort));

            var countQuery = em.createQuery(countHql, Long.class);
            var dataQuery = em.createQuery(hql.toString(), Document.class)
                    .setFirstResult((safePage - 1) * safePerPage)
                    .setMaxResults(safePerPage);

            params.forEach((k, v) -> {
                countQuery.setParameter(k, v);
                dataQuery.setParameter(k, v);
            });

            Long total = countQuery.getSingleResult();
            List<Document> docs = dataQuery.getResultList();
            return new PagedResult(docs, total);
        });
    }

    // ── Anular factura localmente ──
    public Document voidInvoice(UUID id, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new BusinessException("VALIDATION_ERROR", "Void reason is required", 400);
        }

        return tcm.withTenantTransaction(tenantContext.getSchemaName(), em -> {
            Document doc = em.find(Document.class, id);
            if (doc == null) {
                throw new BusinessException("DOCUMENT_NOT_FOUND", "Document not found: " + id, 404);
            }

            if (doc.status != DocumentStatus.AUTHORIZED && doc.status != DocumentStatus.NOTIFIED) {
                throw new BusinessException("INVALID_STATE_TRANSITION",
                        "Cannot void document in state " + doc.status, 409);
            }

            LocalDate today = LocalDate.now(Key49Constants.EC_ZONE);
            LocalDate deadline = doc.issueDate.plusMonths(1).withDayOfMonth(7);
            if (today.isAfter(deadline)) {
                throw new BusinessException("VOID_PERIOD_EXPIRED",
                        "Void period has expired (deadline was %s)".formatted(deadline), 422);
            }

            if ("07".equals(doc.recipientIdType)) {
                throw new BusinessException("FINAL_CONSUMER_NOT_VOIDABLE",
                        "Invoices to final consumers cannot be voided", 422);
            }

            doc.transitionTo(DocumentStatus.VOIDED);
            doc.voidedAt = Instant.now();
            doc.voidReason = reason;
            doc.updatedAt = Instant.now();
            return doc;
        });
    }

    // ── Reenviar email ──
    public Instant resendEmail(UUID id) {
        return tcm.withTenantTransaction(tenantContext.getSchemaName(), em -> {
            Document doc = em.find(Document.class, id);
            if (doc == null) {
                throw new BusinessException("DOCUMENT_NOT_FOUND", "Document not found: " + id, 404);
            }

            if (doc.status != DocumentStatus.AUTHORIZED && doc.status != DocumentStatus.NOTIFIED) {
                throw new BusinessException("INVALID_STATE_TRANSITION",
                        "Cannot resend email for document in state " + doc.status, 409);
            }
            if (doc.recipientEmail == null || doc.recipientEmail.isBlank()) {
                throw new BusinessException("VALIDATION_ERROR",
                        "Document has no recipient email configured", 400);
            }

            var outbox = OutboxEvent.create(doc.id, "doc.notify", "{}");
            em.persist(outbox);
            return Instant.now();
        });
    }

    // ── Validaciones ──
    void validateCreateRequest(CreateInvoiceRequest request) {
        var errors = new ArrayList<FieldError>();

        if (!SriValidator.isValidEstablishment(request.establishment())) {
            errors.add(new FieldError("establishment", "Must be 3 digits", "INVALID_ESTABLISHMENT"));
        }
        if (!SriValidator.isValidIssuePoint(request.issuePoint())) {
            errors.add(new FieldError("issue_point", "Must be 3 digits", "INVALID_ISSUE_POINT"));
        }
        if (!SriValidator.isValidSequenceNumber(request.sequenceNumber())) {
            errors.add(new FieldError("sequence_number", "Must be 9 digits", "INVALID_SEQUENCE_NUMBER"));
        }

        LocalDate today = LocalDate.now(Key49Constants.EC_ZONE);
        if (request.issueDate() == null) {
            errors.add(new FieldError("issue_date", "Required", "REQUIRED"));
        } else if (request.issueDate().isAfter(today)) {
            errors.add(new FieldError("issue_date",
                    "Cannot be in the future (today is %s)".formatted(today), "INVALID_ISSUE_DATE"));
        } else if (request.issueDate().isBefore(today.minusDays(maxIssueDateAgeDays))) {
            // Emisión offline: el POS puede sincronizar con horas o días de atraso
            // (p. ej. corte de fibra óptica). El límite es configurable.
            errors.add(new FieldError("issue_date",
                    "Cannot be older than %d days (today is %s)".formatted(maxIssueDateAgeDays, today),
                    "INVALID_ISSUE_DATE"));
        }

        if (request.accessKey() != null && !request.accessKey().isBlank()
                && !request.accessKey().matches("\\d{49}")) {
            errors.add(new FieldError("access_key",
                    "Must be exactly 49 digits", "FORMAT"));
        }

        validateRecipient(request.recipient(), errors);
        validateItems(request.items(), errors);
        validatePayments(request.payments(), errors);
        validateLicensePlate(request.licensePlate(), errors);

        if (!errors.isEmpty()) {
            throw new BusinessException("VALIDATION_ERROR", "Request contains invalid fields", 400, errors);
        }
    }

    private void validateRecipient(CreateInvoiceRequest.RecipientRequest recipient, List<FieldError> errors) {
        if (recipient == null) {
            errors.add(new FieldError("recipient", "Required", "REQUIRED"));
            return;
        }
        if (recipient.idType() == null || recipient.idType().isBlank()) {
            errors.add(new FieldError("recipient.id_type", "Required", "REQUIRED"));
        } else {
            try {
                IdentificationType.fromSriCode(recipient.idType());
            } catch (IllegalArgumentException e) {
                errors.add(new FieldError("recipient.id_type", "Invalid identification type code", "INVALID_FORMAT"));
            }
        }
        if (!SriValidator.isValidIdentification(recipient.idType(), recipient.id())) {
            errors.add(new FieldError("recipient.id",
                    "Invalid identification for type " + recipient.idType(), "INVALID_RECIPIENT_ID"));
        }
        if (recipient.name() == null || recipient.name().isBlank()) {
            errors.add(new FieldError("recipient.name", "Required", "REQUIRED"));
        }
    }

    private void validateLicensePlate(String licensePlate, List<FieldError> errors) {
        // Campo opcional: las facturas que no son de combustibles no lo envían y se
        // comportan exactamente igual que antes (no se emite el tag <placa>).
        // Una cadena vacía o en blanco se trata como ausente, igual que el resto de
        // campos opcionales del builder.
        if (licensePlate == null || licensePlate.isBlank()) {
            return;
        }
        if (!SriValidator.isValidLicensePlate(licensePlate)) {
            errors.add(new FieldError("license_plate",
                    "Must be 1 to 20 alphanumeric characters without spaces",
                    "INVALID_LICENSE_PLATE"));
        }
    }

    private void validateItems(List<ItemRequest> items, List<FieldError> errors) {
        if (items == null || items.isEmpty()) {
            errors.add(new FieldError("items", "At least one item is required", "REQUIRED"));
            return;
        }
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            if (item.description() == null || item.description().isBlank()) {
                errors.add(new FieldError("items[%d].description".formatted(i), "Required", "REQUIRED"));
            }
            if (item.quantity() == null || item.quantity().compareTo(BigDecimal.ZERO) <= 0) {
                errors.add(new FieldError("items[%d].quantity".formatted(i), "Must be positive", "INVALID_FORMAT"));
            }
            if (item.unitPrice() == null || item.unitPrice().compareTo(BigDecimal.ZERO) < 0) {
                errors.add(new FieldError("items[%d].unit_price".formatted(i), "Must be non-negative", "INVALID_FORMAT"));
            }
            if (item.taxes() != null) {
                for (int j = 0; j < item.taxes().size(); j++) {
                    validateTax(item.taxes().get(j), i, j, errors);
                }
            }
        }
    }

    private void validateTax(TaxRequest tax, int itemIdx, int taxIdx, List<FieldError> errors) {
        String prefix = "items[%d].taxes[%d]".formatted(itemIdx, taxIdx);
        if (tax.code() == null) {
            errors.add(new FieldError(prefix + ".code", "Required", "REQUIRED"));
            return;
        }
        try {
            TaxType.fromSriCode(tax.code());
        } catch (IllegalArgumentException e) {
            errors.add(new FieldError(prefix + ".code", "Invalid tax type code", "INVALID_FORMAT"));
        }
        if ("2".equals(tax.code()) && tax.rateCode() != null) {
            try {
                VatRate.fromSriCode(tax.rateCode());
            } catch (IllegalArgumentException e) {
                errors.add(new FieldError(prefix + ".rate_code", "Invalid VAT rate code", "INVALID_FORMAT"));
            }
        }
    }

    private void validatePayments(List<CreateInvoiceRequest.PaymentRequest> payments, List<FieldError> errors) {
        if (payments == null || payments.isEmpty()) {
            errors.add(new FieldError("payments", "At least one payment is required", "REQUIRED"));
            return;
        }
        for (int i = 0; i < payments.size(); i++) {
            var payment = payments.get(i);
            if (payment.paymentMethod() == null) {
                errors.add(new FieldError("payments[%d].payment_method".formatted(i), "Required", "REQUIRED"));
                continue;
            }
            try {
                PaymentMethod.fromSriCode(payment.paymentMethod());
            } catch (IllegalArgumentException e) {
                errors.add(new FieldError("payments[%d].payment_method".formatted(i),
                        "Invalid payment method code", "INVALID_FORMAT"));
            }
        }
    }

    // ── Cálculo de totales ──
    void computeAndSetTotals(Document doc, List<ItemRequest> items) {
        BigDecimal subtotalBeforeTax = BigDecimal.ZERO;
        BigDecimal totalDiscount = BigDecimal.ZERO;
        BigDecimal subtotalVat0 = BigDecimal.ZERO;
        BigDecimal subtotalVat12 = BigDecimal.ZERO;
        BigDecimal subtotalVat15 = BigDecimal.ZERO;
        BigDecimal subtotalNonTaxable = BigDecimal.ZERO;
        BigDecimal subtotalExempt = BigDecimal.ZERO;
        BigDecimal vatAmount = BigDecimal.ZERO;
        BigDecimal iceAmount = BigDecimal.ZERO;

        for (var item : items) {
            BigDecimal lineTotal = item.quantity().multiply(item.unitPrice());
            BigDecimal discount = item.discount() != null ? item.discount() : BigDecimal.ZERO;
            BigDecimal discountedTotal = lineTotal.subtract(discount);

            subtotalBeforeTax = subtotalBeforeTax.add(discountedTotal);
            totalDiscount = totalDiscount.add(discount);

            if (item.taxes() != null) {
                for (var tax : item.taxes()) {
                    if ("2".equals(tax.code())) {
                        BigDecimal taxBase = discountedTotal;
                        BigDecimal taxRate = tax.rate() != null ? tax.rate() : BigDecimal.ZERO;
                        BigDecimal taxValue = taxBase
                                .multiply(taxRate)
                                .divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);

                        String rateCode = tax.rateCode() != null ? tax.rateCode() : "";
                        switch (rateCode) {
                            case "0" ->
                                subtotalVat0 = subtotalVat0.add(taxBase);
                            case "2" ->
                                subtotalVat12 = subtotalVat12.add(taxBase);
                            case "4" ->
                                subtotalVat15 = subtotalVat15.add(taxBase);
                            case "6" ->
                                subtotalNonTaxable = subtotalNonTaxable.add(taxBase);
                            case "7" ->
                                subtotalExempt = subtotalExempt.add(taxBase);
                            default -> {
                                /* other rates: 14%, 5%, etc. */ }
                        }
                        vatAmount = vatAmount.add(taxValue);
                    } else if ("3".equals(tax.code())) {
                        BigDecimal taxRate = tax.rate() != null ? tax.rate() : BigDecimal.ZERO;
                        iceAmount = iceAmount.add(
                                discountedTotal.multiply(taxRate)
                                        .divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP));
                    }
                }
            }
        }

        doc.subtotalBeforeTax = subtotalBeforeTax.setScale(2, RoundingMode.HALF_UP);
        doc.totalDiscount = totalDiscount.setScale(2, RoundingMode.HALF_UP);
        doc.subtotalVat0 = subtotalVat0.setScale(2, RoundingMode.HALF_UP);
        doc.subtotalVat12 = subtotalVat12.setScale(2, RoundingMode.HALF_UP);
        doc.subtotalVat15 = subtotalVat15.setScale(2, RoundingMode.HALF_UP);
        doc.subtotalNonTaxable = subtotalNonTaxable.setScale(2, RoundingMode.HALF_UP);
        doc.subtotalExempt = subtotalExempt.setScale(2, RoundingMode.HALF_UP);
        doc.vatAmount = vatAmount.setScale(2, RoundingMode.HALF_UP);
        doc.iceAmount = iceAmount.setScale(2, RoundingMode.HALF_UP);
        doc.totalAmount = subtotalBeforeTax.add(vatAmount).add(iceAmount).setScale(2, RoundingMode.HALF_UP);
    }

    // ── Utilidades ──
    private String resolveOrderBy(String sort) {
        if (sort == null || sort.isBlank()) {
            sort = "-issue_date";
        }
        boolean desc = sort.startsWith("-");
        String field = desc ? sort.substring(1) : sort;
        String column = switch (field) {
            case "issue_date" ->
                "d.issueDate";
            case "created_at" ->
                "d.createdAt";
            case "total_amount" ->
                "d.totalAmount";
            case "status" ->
                "d.status";
            default ->
                "d.issueDate";
        };
        return " ORDER BY " + column + (desc ? " DESC" : " ASC");
    }

    /**
     * Resultado paginado para uso interno.
     */
    public record PagedResult(List<Document> items, long total) {

    }
}
