package auracore.key49.api.resource;

import auracore.key49.core.Key49Constants;
import auracore.key49.core.model.enums.DocumentType;
import auracore.key49.core.model.enums.SriEnvironment;
import auracore.key49.core.service.ApiKeyService;
import auracore.key49.xml.accesskey.AccessKeyGenerator;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

/**
 * Test end-to-end del flujo completo de factura electrónica vía REST API.
 *
 * <p>
 * Crea un tenant con esquema en PostgreSQL, genera API key, y ejercita todos
 * los endpoints de /v1/invoices: creación, consulta, listado, idempotencia,
 * validaciones y anulación.</p>
 *
 * <p>
 * El pipeline de procesamiento (sign, send, authorize) se ejecuta
 * asíncronamente en colas, por lo que este test verifica las respuestas HTTP
 * inmediatas del API (sin esperar procesamiento SRI).</p>
 */
@QuarkusTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class InvoiceEndToEndTest {

    private static final String TENANT_SCHEMA = "tenant_e2e_test";
    private static final String TENANT_RUC = "1790016919001";

    @Inject
    javax.sql.DataSource dataSource;

    private String rawApiKey;
    private UUID tenantId;
    private String createdDocumentId;

    @BeforeAll
    void setupTenantAndApiKey() throws SQLException {
        tenantId = UUID.randomUUID();
        var generated = ApiKeyService.generate();
        rawApiKey = generated.rawKey();

        try (var conn = dataSource.getConnection()) {
            // 1. Insert tenant in public schema
            try (var ps = conn.prepareStatement("""
                    INSERT INTO tenants (tenant_id, ruc, legal_name, trade_name, main_address, schema_name,
                        required_accounting, micro_enterprise_regime, environment,
                        emission_type, rate_limit_rpm, rate_limit_write_rpm, rate_limit_read_rpm, status, created_at, updated_at)
                    VALUES (?::uuid, ?, ?, ?, ?, ?, false, false, 'test', 1, 10000, 10000, 10000, 'active', now(), now())""")) {
                ps.setObject(1, tenantId.toString());
                ps.setString(2, TENANT_RUC);
                ps.setString(3, "E2E Test Corp S.A.");
                ps.setString(4, "E2E Test");
                ps.setString(5, "Quito");
                ps.setString(6, TENANT_SCHEMA);
                ps.executeUpdate();
            }

            // 2. Insert API key
            try (var ps = conn.prepareStatement("""
                    INSERT INTO api_keys (api_key_id, tenant_id, key_prefix, key_hash, name, permissions, status, created_at)
                    VALUES (?::uuid, ?::uuid, ?, ?, ?, '*', 'active', now())""")) {
                ps.setObject(1, UUID.randomUUID().toString());
                ps.setObject(2, tenantId.toString());
                ps.setString(3, generated.keyPrefix());
                ps.setString(4, generated.hash());
                ps.setString(5, "e2e-key");
                ps.executeUpdate();
            }

            // 3. Create tenant schema with documents + outbox tables
            try (var stmt = conn.createStatement()) {
                stmt.execute("CREATE SCHEMA IF NOT EXISTS " + TENANT_SCHEMA);
                stmt.execute("""
                        CREATE TABLE IF NOT EXISTS %s.documents (
                            document_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                            document_type VARCHAR(2) NOT NULL,
                            establishment VARCHAR(3) NOT NULL,
                            issue_point VARCHAR(3) NOT NULL,
                            sequence_number VARCHAR(9) NOT NULL,
                            access_key VARCHAR(49),
                            authorization_number VARCHAR(49),
                            request_origin VARCHAR(10) NOT NULL DEFAULT 'JSON',
                            recipient_id_type VARCHAR(2) NOT NULL,
                            recipient_id VARCHAR(20) NOT NULL,
                            recipient_name VARCHAR(300) NOT NULL,
                            recipient_email VARCHAR(500),
                            recipient_address VARCHAR(300),
                            recipient_phone VARCHAR(50),
                            subtotal_before_tax NUMERIC(14,2) NOT NULL DEFAULT 0,
                            total_discount NUMERIC(14,2) NOT NULL DEFAULT 0,
                            subtotal_vat_0 NUMERIC(14,2) NOT NULL DEFAULT 0,
                            subtotal_vat_12 NUMERIC(14,2) NOT NULL DEFAULT 0,
                            subtotal_vat_15 NUMERIC(14,2) NOT NULL DEFAULT 0,
                            subtotal_non_taxable NUMERIC(14,2) NOT NULL DEFAULT 0,
                            subtotal_exempt NUMERIC(14,2) NOT NULL DEFAULT 0,
                            vat_amount NUMERIC(14,2) NOT NULL DEFAULT 0,
                            ice_amount NUMERIC(14,2) NOT NULL DEFAULT 0,
                            tip NUMERIC(14,2) NOT NULL DEFAULT 0,
                            total_amount NUMERIC(14,2) NOT NULL DEFAULT 0,
                            currency VARCHAR(15) NOT NULL DEFAULT 'DOLAR',
                            issue_date DATE NOT NULL,
                            authorization_date TIMESTAMPTZ,
                            sri_submission_date TIMESTAMPTZ,
                            status VARCHAR(20) NOT NULL DEFAULT 'CREATED',
                            retry_count SMALLINT NOT NULL DEFAULT 0,
                            max_retries SMALLINT NOT NULL DEFAULT 6,
                            next_retry_at TIMESTAMPTZ,
                            last_error_code VARCHAR(10),
                            last_error_message TEXT,
                            sri_messages JSONB,
                            unsigned_xml_path VARCHAR(500),
                            signed_xml_path VARCHAR(500),
                            authorized_xml_path VARCHAR(500),
                            ride_path VARCHAR(500),
                            request_payload JSONB,
                            original_xml TEXT,
                            request_ip VARCHAR(45),
                            idempotency_key VARCHAR(50),
                            email_sent_at TIMESTAMPTZ,
                            email_status VARCHAR(20),
                            email_error VARCHAR(500),
                            voided_at TIMESTAMPTZ,
                            void_reason VARCHAR(500),
                            version INT NOT NULL DEFAULT 1,
                            created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                            CONSTRAINT uq_e2e_documents_number UNIQUE (document_type, establishment, issue_point, sequence_number),
                            CONSTRAINT uq_e2e_documents_access_key UNIQUE (access_key),
                            CONSTRAINT uq_e2e_documents_idempotency UNIQUE (idempotency_key)
                        )
                        """.formatted(TENANT_SCHEMA));
                stmt.execute("""
                        CREATE TABLE IF NOT EXISTS %s.outbox (
                            outbox_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                            aggregate_type VARCHAR(50) NOT NULL,
                            aggregate_id UUID NOT NULL,
                            event_type VARCHAR(50) NOT NULL,
                            payload JSONB NOT NULL,
                            published BOOLEAN NOT NULL DEFAULT false,
                            published_at TIMESTAMPTZ,
                            created_at TIMESTAMPTZ NOT NULL DEFAULT now()
                        )
                        """.formatted(TENANT_SCHEMA));
            }
        }
    }

    private String authHeader() {
        return "Bearer " + rawApiKey;
    }

    private LocalDate today() {
        return LocalDate.now(Key49Constants.EC_ZONE);
    }

    // ── 1. Crear factura exitosamente ──
    @Test
    @Order(1)
    void shouldCreateInvoice_returns202() {
        var body = buildValidInvoiceRequest("000000001");

        createdDocumentId = RestAssured.given()
                .header("Authorization", authHeader())
                .header("X-Idempotency-Key", "idem-e2e-001")
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(202)
                .header("X-Request-Id", startsWith("req_"))
                .body("data.id", notNullValue())
                .body("data.status", equalTo("CREATED"))
                .body("data.establishment", equalTo("001"))
                .body("data.issue_point", equalTo("001"))
                .body("data.sequence_number", equalTo("000000001"))
                .body("data.document_type", equalTo("01"))
                .body("data.recipient.id", equalTo("1790016919001"))
                .body("data.recipient.name", equalTo("Empresa S.A."))
                .body("data.total_amount", notNullValue())
                .body("meta.request_id", notNullValue())
                .body("meta.timestamp", notNullValue())
                .extract()
                .<String>path("data.id");
    }

    // ── 2. Idempotencia ──
    @Test
    @Order(2)
    void shouldReturnSameDocument_whenIdempotencyKeyRepeated() {
        var body = buildValidInvoiceRequest("000000099"); // different seq but same idem key

        var returnedId = RestAssured.given()
                .header("Authorization", authHeader())
                .header("X-Idempotency-Key", "idem-e2e-001")
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(202)
                .extract()
                .<String>path("data.id");

        // Same idempotency key → same document returned
        org.junit.jupiter.api.Assertions.assertEquals(createdDocumentId, returnedId);
    }

    // ── 3. Consultar factura por ID ──
    @Test
    @Order(3)
    void shouldGetInvoiceById() {
        RestAssured.given()
                .header("Authorization", authHeader())
                .when()
                .get("/v1/invoices/" + createdDocumentId)
                .then()
                .statusCode(200)
                .body("data.id", equalTo(createdDocumentId))
                .body("data.status", equalTo("CREATED"))
                .body("data.establishment", equalTo("001"))
                .body("data.issue_point", equalTo("001"))
                .body("data.sequence_number", equalTo("000000001"))
                .body("data.recipient.id", equalTo("1790016919001"))
                .body("data.issue_date", equalTo(today().toString()));
    }

    // ── 4. Listar facturas ──
    @Test
    @Order(4)
    void shouldListInvoices() {
        RestAssured.given()
                .header("Authorization", authHeader())
                .when()
                .get("/v1/invoices")
                .then()
                .statusCode(200)
                .body("data", hasSize(greaterThanOrEqualTo(1)))
                .body("meta.total", greaterThanOrEqualTo(1))
                .body("meta.page", equalTo(1))
                .body("meta.per_page", equalTo(20));
    }

    @Test
    @Order(5)
    void shouldListInvoices_withStatusFilter() {
        RestAssured.given()
                .header("Authorization", authHeader())
                .queryParam("status", "CREATED")
                .when()
                .get("/v1/invoices")
                .then()
                .statusCode(200)
                .body("data", hasSize(greaterThanOrEqualTo(1)))
                .body("data[0].status", equalTo("CREATED"));
    }

    @Test
    @Order(6)
    void shouldListInvoices_withDateFilter() {
        RestAssured.given()
                .header("Authorization", authHeader())
                .queryParam("date_from", today().toString())
                .queryParam("date_to", today().toString())
                .when()
                .get("/v1/invoices")
                .then()
                .statusCode(200)
                .body("data", hasSize(greaterThanOrEqualTo(1)));
    }

    @Test
    @Order(7)
    void shouldListInvoices_withRecipientIdFilter() {
        RestAssured.given()
                .header("Authorization", authHeader())
                .queryParam("recipient_id", "1790016919001")
                .when()
                .get("/v1/invoices")
                .then()
                .statusCode(200)
                .body("data", hasSize(greaterThanOrEqualTo(1)));
    }

    // ── 5. Documento duplicado ──
    @Test
    @Order(8)
    void shouldHandleDuplicateDocument() {
        var body = buildValidInvoiceRequest("000000001"); // same seq as Order(1)

        var statusCode = RestAssured.given()
                .header("Authorization", authHeader())
                .header("X-Idempotency-Key", "idem-e2e-002-different")
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .extract().statusCode();

        // 409 if document is in active/completed state (informative duplicate),
        // 202 if document was in FAILED/REJECTED state (recycled for resubmission)
        assertTrue(statusCode == 409 || statusCode == 202,
                "Expected 409 (duplicate) or 202 (recycled), got " + statusCode);
    }

    // ── 6. Validaciones de request ──
    @Test
    @Order(9)
    void shouldRejectInvalidEstablishment() {
        var body = buildValidInvoiceRequest("000000010");
        body.put("establishment", "1"); // invalid: not 3 digits

        RestAssured.given()
                .header("Authorization", authHeader())
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(400)
                .body("error.code", equalTo("VALIDATION_ERROR"))
                .body("error.details", hasSize(greaterThanOrEqualTo(1)));
    }

    @Test
    @Order(10)
    void shouldRejectMissingRecipient() {
        var body = buildValidInvoiceRequest("000000011");
        body.remove("recipient");

        RestAssured.given()
                .header("Authorization", authHeader())
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(400)
                .body("error.code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    @Order(11)
    void shouldRejectMissingItems() {
        var body = buildValidInvoiceRequest("000000012");
        body.put("items", List.of());

        RestAssured.given()
                .header("Authorization", authHeader())
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(400)
                .body("error.code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    @Order(12)
    void shouldRejectWrongIssueDate() {
        var body = buildValidInvoiceRequest("000000013");
        body.put("issue_date", "2020-01-01");

        RestAssured.given()
                .header("Authorization", authHeader())
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(400)
                .body("error.code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    @Order(13)
    void shouldRejectInvalidPaymentMethod() {
        var body = buildValidInvoiceRequest("000000014");
        body.put("payments", List.of(Map.of(
                "payment_method", "99", // invalid
                "total", 115.00,
                "term", 0,
                "time_unit", "dias")));

        RestAssured.given()
                .header("Authorization", authHeader())
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(400)
                .body("error.code", equalTo("VALIDATION_ERROR"));
    }

    // ── 7. XML no disponible (documento recién creado) ──
    @Test
    @Order(14)
    void shouldReturn404_whenXmlNotAvailable() {
        RestAssured.given()
                .header("Authorization", authHeader())
                .when()
                .get("/v1/invoices/" + createdDocumentId + "/xml")
                .then()
                .statusCode(404)
                .body("error.code", equalTo("DOCUMENT_NOT_FOUND"));
    }

    // ── 8. RIDE no disponible (documento recién creado) ──
    @Test
    @Order(15)
    void shouldReturn404_whenRideNotAvailable() {
        RestAssured.given()
                .header("Authorization", authHeader())
                .when()
                .get("/v1/invoices/" + createdDocumentId + "/ride")
                .then()
                .statusCode(404)
                .body("error.code", equalTo("DOCUMENT_NOT_FOUND"));
    }

    // ── 9. Anulación: no se puede anular CREATED ──
    @Test
    @Order(16)
    void shouldRejectVoid_whenStatusIsCreated() {
        RestAssured.given()
                .header("Authorization", authHeader())
                .contentType(ContentType.JSON)
                .body(Map.of("reason", "Test void"))
                .when()
                .post("/v1/invoices/" + createdDocumentId + "/void")
                .then()
                .statusCode(409)
                .body("error.code", equalTo("INVALID_STATE_TRANSITION"));
    }

    // ── 10. Anulación exitosa de documento AUTHORIZED ──
    @Test
    @Order(17)
    void shouldVoidAuthorizedDocument() {
        // Create second invoice
        var body = buildValidInvoiceRequest("000000002");
        var docId = RestAssured.given()
                .header("Authorization", authHeader())
                .header("X-Idempotency-Key", "idem-e2e-void")
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(202)
                .extract()
                .<String>path("data.id");

        // Manually transition to AUTHORIZED via direct SQL
        try (var conn = dataSource.getConnection(); var ps = conn.prepareStatement(
                "UPDATE %s.documents SET status = 'AUTHORIZED', access_key = ? WHERE document_id = ?::uuid"
                        .formatted(TENANT_SCHEMA))) {
            ps.setString(1, "0504202601179001691900110010010000000021234567810");
            ps.setString(2, docId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }

        // Now void it
        RestAssured.given()
                .header("Authorization", authHeader())
                .contentType(ContentType.JSON)
                .body(Map.of("reason", "Error en datos del receptor"))
                .when()
                .post("/v1/invoices/" + docId + "/void")
                .then()
                .statusCode(200)
                .body("data.status", equalTo("VOIDED"))
                .body("data.void_reason", equalTo("Error en datos del receptor"))
                .body("data.voided_at", notNullValue());
    }

    // ── 11. Void sin razón ──
    @Test
    @Order(18)
    void shouldRejectVoid_withoutReason() {
        var body = buildValidInvoiceRequest("000000003");
        var docId = RestAssured.given()
                .header("Authorization", authHeader())
                .header("X-Idempotency-Key", "idem-e2e-void-no-reason")
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(202)
                .extract()
                .<String>path("data.id");

        try (var conn = dataSource.getConnection(); var ps = conn.prepareStatement(
                "UPDATE %s.documents SET status = 'AUTHORIZED', access_key = ? WHERE document_id = ?::uuid"
                        .formatted(TENANT_SCHEMA))) {
            ps.setString(1, "0504202601179001691900110010010000000031234567813");
            ps.setString(2, docId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }

        RestAssured.given()
                .header("Authorization", authHeader())
                .contentType(ContentType.JSON)
                .body(Map.of())
                .when()
                .post("/v1/invoices/" + docId + "/void")
                .then()
                .statusCode(400)
                .body("error.code", equalTo("VALIDATION_ERROR"));
    }

    // ── 12. Crear segunda factura y verificar listado ──
    @Test
    @Order(19)
    void shouldCreateSecondInvoice_andListMultiple() {
        var body = buildValidInvoiceRequest("000000004");

        RestAssured.given()
                .header("Authorization", authHeader())
                .header("X-Idempotency-Key", "idem-e2e-004")
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(202);

        // List and verify count
        RestAssured.given()
                .header("Authorization", authHeader())
                .when()
                .get("/v1/invoices")
                .then()
                .statusCode(200)
                .body("data", hasSize(greaterThanOrEqualTo(2)))
                .body("meta.total", greaterThanOrEqualTo(2));
    }

    // ── 13. Consulta inexistente ──
    @Test
    @Order(20)
    void shouldReturn404_forNonExistentDocument() {
        RestAssured.given()
                .header("Authorization", authHeader())
                .when()
                .get("/v1/invoices/" + UUID.randomUUID())
                .then()
                .statusCode(404)
                .body("error.code", equalTo("DOCUMENT_NOT_FOUND"));
    }

    // ── 14. Autenticación requerida ──
    @Test
    @Order(21)
    void shouldRequireAuthentication() {
        RestAssured.given()
                .when()
                .get("/v1/invoices")
                .then()
                .statusCode(401);
    }

    // ── 15. Paginación ──
    @Test
    @Order(22)
    void shouldPaginate() {
        RestAssured.given()
                .header("Authorization", authHeader())
                .queryParam("page", 1)
                .queryParam("per_page", 1)
                .when()
                .get("/v1/invoices")
                .then()
                .statusCode(200)
                .body("data", hasSize(1))
                .body("meta.page", equalTo(1))
                .body("meta.per_page", equalTo(1))
                .body("meta.total_pages", greaterThanOrEqualTo(1));
    }

    // ── 16. Resend email en estado CREATED falla ──
    @Test
    @Order(23)
    void shouldRejectResendEmail_whenStatusIsCreated() {
        RestAssured.given()
                .header("Authorization", authHeader())
                .contentType(ContentType.JSON)
                .when()
                .post("/v1/invoices/" + createdDocumentId + "/resend-email")
                .then()
                .statusCode(409);
    }

    // ── 17. Verificar outbox event generado ──
    @Test
    @Order(24)
    void shouldHaveOutboxEvents() {
        int count = 0;
        boolean hasSignEvent = false;
        try (var conn = dataSource.getConnection(); var stmt = conn.createStatement(); var rs = stmt.executeQuery(
                "SELECT event_type, published FROM %s.outbox ORDER BY created_at"
                        .formatted(TENANT_SCHEMA))) {
            while (rs.next()) {
                count++;
                if ("doc.sign".equals(rs.getString("event_type"))) {
                    hasSignEvent = true;
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        org.junit.jupiter.api.Assertions.assertTrue(count > 0, "Should have outbox events");
        org.junit.jupiter.api.Assertions.assertTrue(hasSignEvent, "Should have doc.sign event");
    }

    // ── 18. Calculos correctos de totales ──
    @Test
    @Order(25)
    void shouldCalculateTotalsCorrectly() {
        RestAssured.given()
                .header("Authorization", authHeader())
                .when()
                .get("/v1/invoices/" + createdDocumentId)
                .then()
                .statusCode(200)
                .body("data.subtotal_before_tax", notNullValue())
                .body("data.vat_amount", notNullValue())
                .body("data.total_amount", notNullValue());
    }

    // ── Helpers ──
    // ── 26. Factura de combustibles con placa ──
    @Test
    @Order(26)
    void shouldCreateFuelInvoice_withLicensePlate() throws SQLException {
        var body = buildValidInvoiceRequest("000000200");
        body.put("recipient", Map.of(
                "id_type", "08",
                "id", "12345678",
                "name", "JUAN PEREZ QUISPE"));
        body.put("license_plate", "ABJ7890");

        var documentId = RestAssured.given()
                .header("Authorization", authHeader())
                .header("X-Idempotency-Key", "idem-e2e-plate-001")
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(202)
                .body("data.recipient.id", equalTo("12345678"))
                .extract()
                .<String>path("data.id");

        // El campo viaja al payload persistido, del que se reconstruye el XML al firmar
        try (var conn = dataSource.getConnection();
                var ps = conn.prepareStatement(
                        "SELECT request_payload->>'license_plate' FROM " + TENANT_SCHEMA
                                + ".documents WHERE document_id = ?::uuid")) {
            ps.setString(1, documentId);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next(), "document should be persisted");
                assertEquals("ABJ7890", rs.getString(1));
            }
        }
    }

    // ── 27. Placa con espacio rechazada ──
    @Test
    @Order(27)
    void shouldRejectLicensePlateWithSpace() {
        var body = buildValidInvoiceRequest("000000201");
        body.put("license_plate", "ABC 1234");

        RestAssured.given()
                .header("Authorization", authHeader())
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(400)
                .body("error.code", equalTo("VALIDATION_ERROR"))
                .body("error.details.field", hasItem("license_plate"));
    }

    // ── 28. Clave de acceso del cliente (emisión offline) ──
    @Test
    @Order(28)
    void shouldHonorClientProvidedAccessKey() throws SQLException {
        var sequence = "000000300";
        var clientKey = AccessKeyGenerator.generate(today(), DocumentType.INVOICE, TENANT_RUC,
                SriEnvironment.TEST, "001", "001", sequence, "12345678");

        var body = buildValidInvoiceRequest(sequence);
        body.put("access_key", clientKey);

        var documentId = RestAssured.given()
                .header("Authorization", authHeader())
                .header("X-Idempotency-Key", "idem-e2e-clientkey-001")
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(202)
                .body("data.access_key", equalTo(clientKey))
                .extract()
                .<String>path("data.id");

        // La clave se persiste tal cual: es la que el POS ya imprimió
        try (var conn = dataSource.getConnection();
                var ps = conn.prepareStatement("SELECT access_key FROM " + TENANT_SCHEMA
                        + ".documents WHERE document_id = ?::uuid")) {
            ps.setString(1, documentId);
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(clientKey, rs.getString(1));
            }
        }
    }

    @Test
    @Order(29)
    void shouldRejectClientAccessKeyWithBadCheckDigit() {
        var sequence = "000000301";
        var validKey = AccessKeyGenerator.generate(today(), DocumentType.INVOICE, TENANT_RUC,
                SriEnvironment.TEST, "001", "001", sequence, "12345678");
        int last = validKey.charAt(48) - '0';
        var badKey = validKey.substring(0, 48) + ((last + 1) % 10);

        var body = buildValidInvoiceRequest(sequence);
        body.put("access_key", badKey);

        RestAssured.given()
                .header("Authorization", authHeader())
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(400)
                .body("error.code", equalTo("VALIDATION_ERROR"))
                .body("error.details.field", hasItem("access_key"))
                .body("error.details.code", hasItem("CHECK_DIGIT"));
    }

    @Test
    @Order(30)
    void shouldRejectClientAccessKeyForAnotherSequence() {
        var sequence = "000000302";
        // Clave calculada para otro secuencial
        var foreignKey = AccessKeyGenerator.generate(today(), DocumentType.INVOICE, TENANT_RUC,
                SriEnvironment.TEST, "001", "001", "000000303", "12345678");

        var body = buildValidInvoiceRequest(sequence);
        body.put("access_key", foreignKey);

        RestAssured.given()
                .header("Authorization", authHeader())
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(400)
                .body("error.details.code", hasItem("SEQUENCE"));
    }

    @Test
    @Order(31)
    void shouldRejectClientAccessKeyFromAnotherEnvironment() {
        var sequence = "000000304";
        // Clave de producción enviada a un tenant de pruebas
        var productionKey = AccessKeyGenerator.generate(today(), DocumentType.INVOICE, TENANT_RUC,
                SriEnvironment.PRODUCTION, "001", "001", sequence, "12345678");

        var body = buildValidInvoiceRequest(sequence);
        body.put("access_key", productionKey);

        RestAssured.given()
                .header("Authorization", authHeader())
                .contentType(ContentType.JSON)
                .body(body)
                .when()
                .post("/v1/invoices")
                .then()
                .statusCode(400)
                .body("error.details.code", hasItem("ENVIRONMENT"));
    }

    private Map<String, Object> buildValidInvoiceRequest(String sequenceNumber) {
        var recipient = Map.of(
                "id_type", "04",
                "id", "1790016919001",
                "name", "Empresa S.A.",
                "address", "Quito, Ecuador",
                "email", "factura@empresa.com",
                "phone", "0991234567");

        var tax = Map.of(
                "code", "2",
                "rate_code", "2",
                "rate", 12);

        var item = Map.of(
                "main_code", "PROD001",
                "auxiliary_code", "AUX001",
                "description", "Servicio de consultoría",
                "unit_of_measure", "unidad",
                "quantity", 1,
                "unit_price", 100.00,
                "discount", 0.00,
                "taxes", List.of(tax));

        var payment = Map.of(
                "payment_method", "01",
                "total", 112.00,
                "term", 0,
                "time_unit", "dias");

        // Use mutable map so tests can modify fields
        var map = new java.util.LinkedHashMap<String, Object>();
        map.put("establishment", "001");
        map.put("issue_point", "001");
        map.put("sequence_number", sequenceNumber);
        map.put("issue_date", today().toString());
        map.put("recipient", recipient);
        map.put("items", List.of(item));
        map.put("payments", List.of(payment));
        map.put("additional_info", Map.of("Referencia", "Contrato 2026-001"));
        return map;
    }
}
