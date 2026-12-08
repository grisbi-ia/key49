# Changelog

Todos los cambios notables de este proyecto se documentan en este archivo.

El formato está basado en [Keep a Changelog](https://keepachangelog.com/es/1.1.0/),
y este proyecto adhiere a [Semantic Versioning](https://semver.org/lang/es/).

## [Unreleased]

## [0.32.2] - 2026-12-08

### Corregido

- **La clave de acceso enviada por el cliente nunca se guardaba al crear la factura** (crítico para emisión offline): `InvoiceService.persistNewDocument` no asignaba `doc.accessKey`, por lo que el documento se insertaba con `access_key = NULL` y `SignConsumer` generaba una clave nueva al firmar. La clave del cliente solo se respetaba en el camino de reciclado (reenvío de un documento `REJECTED`/`FAILED`), lo que explica que en producción se hayan reemplazado **41.667 de 41.700** claves enviadas por NEOGUAYAS/PAUTE (solo las 30 recicladas conservaron la del cliente). Con el POS imprimiendo la clave en el ticket, el comprobante autorizado quedaba con una clave distinta a la impresa.
- **`SignConsumer` regeneraba en silencio una clave inválida**: ahora, si el documento trae clave del cliente, se valida y, si no cuadra, el documento pasa a `FAILED` con `last_error_code = AK_INVALID` y el motivo (`CHECK_DIGIT`, `SEQUENCE`, ...). **Key49 no emite nunca un comprobante con una clave distinta a la enviada.**
- **`recycleDocument` sobrescribía la clave** (incluso con `null`) al reenviar un documento fallido: ahora conserva la clave registrada si el reenvío no la trae y deja traza (`WARN`) si llega una distinta.

### Agregado

- **Validación de la `access_key` del cliente en la creación** (`InvoiceService.validateClientAccessKey`): se contrasta con el RUC, ambiente, fecha, tipo de comprobante, establecimiento, punto de emisión, secuencial y tipo de emisión `1` del tenant. Si no coincide, el request se rechaza con `400 VALIDATION_ERROR`, `details[].field = "access_key"` y `details[].code` con el motivo. Antes se aceptaba cualquier clave y se decidía al firmar.
- `AccessKeyGenerator.validate(...)` devuelve el motivo del rechazo (`AccessKeyRejection`: `FORMAT`, `CHECK_DIGIT`, `DATE`, `DOCUMENT_TYPE`, `RUC`, `ENVIRONMENT`, `ESTABLISHMENT`, `ISSUE_POINT`, `SEQUENCE`, `EMISSION_TYPE`). `validateAgainst(...)` se conserva delegando en el nuevo método.
- **Ventana de `issue_date` para sincronización diferida** (`KEY49_MAX_ISSUE_DATE_AGE_DAYS`, default `3`, `0` = solo hoy): la emisión offline puede enviarse con horas o días de atraso (corte de internet en el punto de venta). Se sigue rechazando cualquier fecha futura. Aplica también al envío de XML crudo (`RawDocumentService`).

### Cambio de comportamiento ⚠️

- **Un cliente que envíe una `access_key` inválida ahora recibe `400`** en lugar de que Key49 emita el comprobante con una clave regenerada. Es el comportamiento acordado con el equipo de Powerfin POS GAS (emisión offline). Los clientes que **no** envían `access_key` no ven ningún cambio: Key49 la genera como siempre.
- Antes de este release, una `access_key` inválida enviada por un POS con el bug del dígito verificador (`11 − resto = 10` → emitía `0` en lugar de `1`) se silenciaba; ahora se rechaza explícitamente. El POS debe corregir ese cálculo antes de operar contra este release.

## [0.32.1] - 2026-12-02

### Agregado

- **Placa del vehículo en facturas (`license_plate`)**: nuevo campo opcional en `POST /v1/invoices` que emite el tag `<placa>` en `infoFactura`, entre `<moneda>` y `<pagos>`, tal como exige el **ANEXO 12** de la ficha técnica del SRI para facturas de combustibles líquidos derivados de hidrocarburos y biocombustibles. Se valida con `^[A-Za-z0-9-]{1,20}$` (Tabla 29 / disposiciones ARCERNNR: sin espacios) y se imprime en el RIDE de factura. La guía de integración documenta los formatos por caso (vehículo ecuatoriano, placa internacional para vehículos extranjeros, cuantía doméstica, maquinaria MTOP y `ZZZ9999` para ventas sin vehículo).

### Notas de compatibilidad

- `license_plate` es **opcional**: los requests que no lo envían generan el XML y el RIDE idénticos a la versión anterior (sin tag `<placa>`). No se modifica la tabla `documents` ni requiere migración: el valor vive en `request_payload`.
- Los payloads ya persistidos (sin `license_plate`) se siguen firmando y reprocesando sin cambios.
- Enviar la placa como campo adicional (`additional_info.placa`) sigue funcionando, pero **no** cumple el ANEXO 12: no genera el tag `<placa>`. Es solo el workaround previo, documentado para la migración de los ERP.
- `CreateInvoiceRequest`, `InvoiceData` y `RideData` incorporan constructores de compatibilidad para no alterar el código de los comprobantes que no manejan placa.

## [0.32.0] - 2026-12-02

### Agregado

- **Identificación del exterior (código SRI `08`) en facturas**: `IdentificationType` incorpora `FOREIGN("08")` y `SriValidator.isValidForeignIdentification` valida el identificador con la única regla que impone el SRI (1 a 20 caracteres, sin caracteres de control; el XSD de factura declara `maxLength=20` y `pattern=[^\n]*`, sin validar contenido). Permite emitir facturas a compradores no residentes en Ecuador identificados con un documento de su país: DNI de Perú (RENIEC), RUC peruano (SUNAT), CPF de Brasil, etc. Antes, `POST /v1/invoices` respondía `400 VALIDATION_ERROR` / `Invalid identification for type 08` y `IdentificationType.fromSriCode("08")` lanzaba excepción. El RIDE de factura muestra el rótulo "IDENTIFICACIÓN DEL EXTERIOR".

### Notas

- `08` **no** implica exportación: es un tipo de identificación, no un régimen. La venta local a un extranjero lleva el IVA que corresponda (en este caso combustible con tarifa distinta de 0%).
- Los RIDE de nota de crédito y nota de débito siguen sin traducir el código `08` (muestran el código crudo); su etiqueta se ajustará cuando se habilite esos comprobantes para receptores extranjeros. La validación compartida ya los acepta, en línea con la ficha técnica (numeral 5.7), que exige identificar al receptor con RUC, cédula, pasaporte o identificación del exterior en NC/ND/retención.

## [0.31.27] - 2026-09-23

### Corregido

- **Comprobante atascado en `REJECTED`/`NO_REG` cuando el SRI respondió `70` "en procesamiento" en recepción**: la recepción podía devolver `DEVUELTA` con código `70` (el SRI aún procesa la clave). Key49 marcaba `sriSubmissionDate` de todos modos, por lo que el `RetryPoller` asumía que el comprobante ya había sido enviado y reencolaba `doc.authorize` en lugar de **reenviar a recepción** (`doc.send`). Como la autorización seguía devolviendo `numeroComprobantes=0`, al superar `KEY49_SRI_NOT_REG_MIN_AGE` (10 min) el documento se marcaba `NO_REG` → `REJECTED` de forma **terminal**, aun cuando el SRI nunca lo había registrado. Ahora `sriSubmissionDate` se marca **solo** cuando el SRI confirma la recepción (`RECIBIDA` o código `43`); una `DEVUELTA` transitoria reintenta el envío. (Incidente NEOGUAYAS, doc `003-502-000000015`.)
- **`NO_REG` falsos por recepción no confirmada**: `AuthorizeConsumer` ya no marca `NO_REG` (terminal) cuando el documento no tiene recepción confirmada por el SRI; en ese caso permanece `RECEIVED` y se reconcilia.
- **`NO_REG` atascado sin intervención humana**: `ReconciliationPoller` ahora **re-emite automáticamente** los documentos `REJECTED` con código `NO_REG` (re-firma y reenvía a recepción), acotado por cooldown (`KEY49_RECOVER_NO_REG_COOLDOWN_MINUTES`, 15 min), ventana (`KEY49_RECOVER_NO_REG_MAX_AGE_HOURS`, 24 h) e intentos (`KEY49_RECOVER_NO_REG_MAX_ATTEMPTS`, 3). Reenviar es seguro: si el SRI ya lo tuviera responde `43` y se reconcilia. El reproceso en lote (`/v1/documents/reprocess`) también re-emite los `NO_REG` sin recepción confirmada en lugar de solo reconciliar.

## [0.31.26] - 2026-09-12

### Corregido

- **Falsos rechazos de RUC válidos (tipo `04`)**: la validación de RUC ya **no aplica módulo 11**. El SRI comunicó oficialmente (Programa de optimización de generación y validación del número de RUC) que existen RUC válidos y activos que **no** cumplen módulo 11 y que esa validación no debe aplicarse, recomendando validar contra la fuente de datos. `SriValidator.isValidRuc` ahora valida solo la estructura (13 dígitos y terminación `001`), sin aplicar módulo 11 ni inferir el tipo de contribuyente por el tercer dígito (una persona naturalizada puede tener RUC con tercer dígito 6, el de su cédula), y delega la verificación final al SRI. Corrige el `HTTP 400 VALIDATION_ERROR` / `Invalid identification for type 04` (p. ej. RUC `1793200847001`, CLICK SOLUCIONES S.A.S., activo en el SRI).
- **Falsos rechazos de cédulas de personas naturalizadas (tipo `05`)**: la validación de cédula acepta tercer dígito `6`. Las personas naturalizadas / refugiadas ceduladas en Ecuador reciben del Registro Civil números que cumplen módulo 10 pero cuyo tercer dígito es `6` (la regla 0-5 aplica solo a personas naturales ecuatorianas). Corrige el `HTTP 400 VALIDATION_ERROR` / `Invalid identification for type 05` (p. ej. cédula `1760612893`, GARCIA GARCIA JUDITH MAIGUALIDA, cedulada el 28/03/2025).

## [0.31.25] - 2026-09-12

### Corregido

- **El error `35` de desajuste de ambiente del SRI es transitorio, no de negocio**: el servicio de Recepción **de producción** del SRI devuelve de forma intermitente el error `35` con detalle "El ambiente de la solicitud PRODUCCIÓN no coincide con el de ejecución PRUEBAS" para comprobantes válidos (el mismo XML responde `RECIBIDA`, `43` y `35` en segundos). Antes se clasificaba como error de negocio terminal, dejando el documento `REJECTED`/`FAILED` — a veces cuando el SRI **ya lo había registrado**. Ahora `SriMessage.isEnvironmentMismatch()` lo detecta y lo trata como transitorio: el documento va a `RETRY`; si el SRI ya lo registró, el reintento devuelve `43` y se reconcilia. El `35` sin detalle de ambiente sigue siendo error de negocio.

## [0.31.24] - 2026-09-12

### Corregido

- **Desalineación de ambiente SRI (código `35`)**: el endpoint SOAP de Recepción/Autorización ahora se resuelve con el ambiente embebido en la **clave de acceso firmada** del documento, no con el ambiente actual del tenant. Antes, la firma leía el tenant de la base de datos y el envío lo releía de la caché Redis; si el tenant cambiaba de ambiente entre la firma y el envío (o la caché estaba desactualizada), el comprobante se enviaba al servicio del ambiente equivocado y el SRI lo rechazaba con `35` ("el ambiente de la solicitud no coincide con el de ejecución"). Ahora el `<ambiente>` del XML y el servicio destino siempre coinciden, porque ambos derivan de la misma firma.
- **Guarda de consistencia de ambiente en `SendConsumer`**: antes de enviar, se valida que el `<ambiente>` del XML firmado coincida con el ambiente del endpoint destino. Si no coincide, el documento pasa a `FAILED` con un mensaje explícito en lugar de generar rechazos silenciosos del SRI. Se registra un `WARN` cuando el ambiente con el que se firmó el documento difiere del ambiente actual del tenant.

## [0.31.23] - 2026-09-11

### Agregado

- **Recuperación automática de documentos `FAILED` por infraestructura**: `ReconciliationPoller` reencola los `FAILED` sin código de negocio (circuit breaker, timeout, conexión) tras `KEY49_RECOVER_FAILED_COOLDOWN_MINUTES` (15 min), dentro de `KEY49_RECOVER_FAILED_MAX_AGE_HOURS` (24 h). Si el documento ya fue enviado se reconcilia; si no, se re-firma. Los `FAILED`/`REJECTED` por error de negocio no se tocan. Antes, un `FAILED` por una caída temporal del SRI requería reproceso manual.

## [0.31.22] - 2026-09-11

### Agregado

- **Búsqueda por N.º de documento en el portal**: el buscador del dashboard ahora también encuentra por `establecimiento-puntoEmisión-secuencial` (p. ej. `003-502-000002423`) y por secuencial, además de nombre, RUC y clave de acceso.

## [0.31.21] - 2026-09-11

### Corregido

- **Autorización**: al autorizar un documento se limpian `last_error_code`, `last_error_message` y `next_retry_at` previos, para que un documento `NOTIFIED`/`AUTHORIZED` no muestre un error antiguo (p. ej. `NO_REG`).

## [0.31.20] - 2026-09-11

### Corregido

- **`NO_REG` prematuro (falso rechazo)**: la autorización del SRI es **asíncrona**; una consulta inmediata tras el envío puede devolver `numeroComprobantes=0` aunque el comprobante ya esté (o esté por quedar) autorizado. Ahora `numeroComprobantes=0` se considera **`NO_REG` solo si el envío tiene más de `KEY49_SRI_NOT_REG_MIN_AGE` (10 min)**; si es reciente, el documento permanece en `RECEIVED` y se reconcilia. Esto evitaba marcar como rechazados documentos que sí estaban autorizados.
- **Reproceso de `REJECTED`/`NO_REG`**: el reproceso en lote ahora reconcilia los documentos `REJECTED` con código `NO_REG` (re-consulta su autorización). Los rechazos de negocio del SRI siguen sin reprocesarse. Se habilita la transición `REJECTED → RECEIVED` para reconciliación.

## [0.31.19] - 2026-09-11

### Agregado

- **Recuperación de documentos atascados**: `ReconciliationPoller` ahora también detecta documentos en estados transitorios (`CREATED`, `SIGNED`, `SENT`) sin avance desde `KEY49_RECONCILE_STALE_MINUTES` (10 min) y reencola su etapa (`doc.sign`, `doc.send` o `RECEIVED` + `doc.authorize`). Cubre casos como un reinicio del proceso entre etapas (p. ej. un documento que quedó en `SIGNED` sin enviarse).
- **Reproceso en lote** extendido a `CREATED`/`SIGNED`/`SENT` (antes solo `FAILED`/`RECEIVED`/`RETRY`).

## [0.31.18] - 2026-09-11

### Corregido

- **Métricas del portal (`/portal/metrics`)**: se separa **"Rechazados"** de **"Fallidos"** (antes el portal agrupaba `REJECTED + FAILED` bajo "Fallidos", lo que confundía). La tarjeta "Rechazados" ahora muestra el desglose:
  - **Ya en el SRI** (códigos `45`/`35`/`43`: secuencial o clave ya registrada) → **no re-emitir** (el comprobante ya está emitido).
  - **A revisar** (códigos `NO_REG`, `52`, `65`, `96`, ...).
- **`VOIDED`** ahora cuenta como autorizado en las métricas del portal (consistente con el API `/v1/metrics/summary`).

## [0.31.17] - 2026-09-11

### Corregido

- **Circuit breaker de autorización**: el resultado `NO_REGISTRADA` (`numeroComprobantes=0`) ya no abre el circuit breaker. Se agrega `skipOn = SriNotRegisteredException.class` para que los resultados permanentes esperados no cuenten como fallos. Con muchos comprobantes no registrados, el CB se abría y bloqueaba la reconciliación de los comprobantes que sí estaban autorizados.

## [0.31.16] - 2026-09-11

### Corregido

- **SRI `302` intermitente**: los clientes de Recepción y Autorización reintentan el endpoint ante el `302` transitorio del SRI (que redirige a una IP cuyo certificado no coincide con el host) en lugar de fallar. Era la causa raíz de los circuit breakers abiertos y de documentos marcados `FAILED`.
- **Consultas de autorización secuenciales**: prefetch de la cola de autorización reducido a `1` y espaciado configurable (`key49.sri.authorization.throttle-ms`, 300 ms por defecto). El SRI rechaza/redirige las consultas paralelas.
- **`numeroComprobantes=0` → `NO_REGISTRADA` (permanente)**: el SRI no tiene la clave registrada; el documento pasa a `REJECTED` con código `NO_REG` (no se reintenta ni reconcilia). `NO AUTORIZADO` sin código `70` también es permanente. Solo el código `70` ("en procesamiento") se reconcilia.
- **Timeouts SRI**: subidos a 25 s (conexión 5 s) en ambos clientes, alineados con el tiempo real de respuesta del servicio.

## [0.31.15] - 2026-09-11

### Corregido

- **Autorización SRI**: los errores de infraestructura (circuit breaker abierto, timeout, HTTP 302) ya no marcan el documento como `FAILED`; se mantiene en `RECEIVED` y se reconcilia. Un comprobante ya emitido no debe quedar en fallo porque el SRI esté momentáneamente inaccesible. Los documentos en `RETRY`/`FAILED` que el SRI reporta como pendientes vuelven a `RECEIVED`.

## [0.31.14] - 2026-09-11

### Agregado

- **Reproceso en lote de documentos**: `POST /v1/documents/reprocess` (tenant) y `POST /v1/admin/documents/reprocess?tenant_id=<uuid>` (admin) reencolan documentos `FAILED`/`RECEIVED`/`RETRY` con filtros por estado, tipo de documento y rango de fechas. Los documentos ya enviados al SRI se **reconcilian** (se consulta su autorización) sin reenviarse; los nunca enviados se re-firman y reenvían. Página de portal en `/portal/settings/reprocess`.
- **Reconciliación automática de autorización**: `ReconciliationPoller` reintenta periódicamente la consulta de autorización de documentos `RECEIVED` pendientes en el SRI, sin convertirlos en `FAILED` y sin reenviarlos.

### Corregido

- **Código SRI 43 (`CLAVE ACCESO REGISTRADA`)**: ya no se trata como error. El comprobante ya está en el SRI, por lo que se transiciona a `RECEIVED` y se reconcilia su autorización (antes agotaba reintentos, quedaba `FAILED` y contaminaba las métricas).
- **Autorización pendiente en el SRI** (código 70 `EN PROCESAMIENTO` o respuesta sin `<autorizacion>`): el documento permanece en `RECEIVED` con una reconciliación programada, en lugar de agotar reintentos y pasar a `FAILED`.

## [0.31.13] - 2026-09-11

### Corregido

- **Tests**: `AdminAuthFilterTest` y `AuditLogAdminResourceTest` leen el token de admin desde la configuración (`key49.admin.token`) en vez de hardcodearlo, evitando la contaminación del archivo `.env` local. `NotifyConsumerTest` alineado con el reprocesamiento de documentos `NOTIFIED` (reenvío de email).
- **Pipeline de fin de vida del comprobante**: al agotar reintentos (`RetryPoller`) o al procesar la DLQ se despacha el webhook `document.failed` al tenant y se registra el fallo en `audit_log` (antes no se notificaba el fallo definitivo). El XML autorizado devuelto por el SRI se persiste como XML autorizado (antes se descartaba y se almacenaba/adjuntaba el XML firmado localmente).

### Cambiado

- **Documentación**: guía de despliegue en VPS reescrita (`docs/DEPLOY-VPS.md`) con los métodos manual y asistido por agente, verificación, rollback y acceso a la base de datos por túnel SSH. Consolidación de la documentación en `docs/` y eliminación de archivos duplicados u obsoletos.
- **Scripts**: los ejecutables operativos se centralizan en `scripts/` y las claves de API de los scripts de prueba se parametrizan vía `KEY49_API_KEY` / `KEY49_BASE_URL`.

### Eliminado

- Script obsoleto `docker/deploy.sh` y documentos `DEPLOY-NOVEDADES.md` y `docker/README.md`, reemplazados por la documentación actual.

## [0.31.12] - 2026-06-12

### Corregido

- **`AlertStateRepository`**: migrado de API Redis de bajo nivel (`io.vertx.mutiny.redis.client.Redis`) a API de alto nivel (`io.quarkus.redis.datasource.RedisDataSource`) para compatibilidad con RESP3. Corrige error `Multi is a Map` que impedía persistir estado de alertas y causaba spam de emails cada 60s.
- **`AuthorizeConsumer`**: agregado mensaje de error del SRI al log de scheduling de reintentos (`error=%s`). Agregado WARN cuando el SRI responde sin autorizar pero sin errores de negocio. Agregado método `summarizeMessages()` que captura todos los mensajes del SRI (ERROR, ADVERTENCIA, INFORMATIVO) para diagnóstico inmediato.
- **`SriMessage.isBusinessError()`**: agregado código 96 (*"El contribuyente no es Agente de Retención"*) como error de negocio no reintentable. Evita 6 reintentos innecesarios para tenants que emiten comprobantes de retención sin ser agentes de retención.

## [0.31.11] - 2026-06-10

### Corregido

- **Validación de RUC (persona jurídica)**: se acepta el dígito verificador tanto en la posición 9 como en la 10 del RUC, cubriendo sociedades que antes eran rechazadas por una validación demasiado estricta.

## [0.31.10] - 2026-06-10

### Corregido

- **Módulo 11 para RUC**: cuando el residuo del cálculo es 10 u 11, el dígito verificador se mapea a `0` según el estándar del SRI.

### Agregado

- **Documentación**: guía de integración de la clave de acceso pre-generada, con ejemplo y tabla de validación de componentes.

## [0.31.9] - 2026-06-10

### Corregido

- **Reenvío de email**: se limpia `emailError` al reenviar con éxito, evitando que el usuario vea un mensaje de error antiguo.

## [0.31.8] - 2026-06-10

### Corregido

- **`NotifyConsumer`**: permite reprocesar documentos ya en estado `NOTIFIED`, habilitando el reenvío de email para comprobantes previamente notificados.

## [0.31.7] - 2026-06-10

### Corregido

- **Portal**: la sección de estado del email se muestra aunque el envío falle, con el mensaje de error y un botón para reintentar.

## [0.31.6] - 2026-06-10

### Agregado

- **Portal**: botón **"Reenviar email"** en el detalle de un documento autorizado.

### Corregido

- **Empaquetado para VPS**: el tar incluye el prefijo `key49/` para extraerlo directamente en `/opt`.

## [0.31.5] - 2026-06-10

### Cambiado

- **`PlunkClient`**: se reutiliza el `HttpClient` entre peticiones, evitando la resolución DNS y el handshake TLS en cada envío de email.

## [0.31.4] - 2026-06-10

### Corregido

- **Plunk**: timeout de conexión aumentado a 15 s para evitar fallos por handshake SSL lento.

## [0.31.3] - 2026-06-10

### Cambiado

- **RIDE**: se reemplaza el código QR por **código de barras Code 128** en todos los comprobantes electrónicos.

## [0.31.2] - 2026-06-10

### Cambiado

- **OpenTelemetry**: la exportación OTLP se deshabilita por defecto en producción para evitar advertencias de conexión al arranque.
- **Documentación**: procedimiento seguro de actualización en el VPS con protección de secretos.

### Corregido

- **Tests**: `InvoiceServiceTest` corregido para el nuevo parámetro `accessKey`.

## [0.31.1] - 2026-06-10

### Agregado

- **Portal**: la versión del aplicativo se muestra al pie de la página de login, permitiendo verificar rápidamente qué versión está desplegada.

## [0.31.0] - 2026-06-09

### Agregado

- **Clave de acceso pre-generada por el cliente (POS)**
  - `CreateInvoiceRequest.accessKey`: campo opcional para que el cliente envíe una clave de 49 dígitos pre-generada
  - `AccessKeyGenerator.validateAgainst()`: valida todos los componentes de la clave contra `establishment`, `issue_point`, `sequence_number`, `issue_date`, RUC del tenant y ambiente SRI; si el dígito verificador módulo 11 es inválido o algún componente no coincide, se regenera
  - `SignConsumer`: antes de generar la clave, verifica si el documento ya tiene una válida del cliente; si es válida la usa, si no la regenera con warning en log
  - Caso de uso: punto de venta (POS) necesita imprimir el ticket con la clave de acceso de inmediato, sin esperar al flujo asíncrono de firma

- **Reenvío de email de verificación**
  - `EmailVerificationService.resendVerification(email)`: reenvía verificación buscando tenant por email (auto-servicio, no revela si el email existe)
  - `EmailVerificationService.resendVerificationByTenantId(id)`: reenvío manual desde panel admin sin rate limiting
  - `POST /portal/resend-verification`: endpoint portal para que el usuario solicite reenvío
  - `POST /portal/admin/tenants/{id}/resend-verification`: endpoint admin para reenviar manualmente

- **Endpoint de prueba de email**
  - `POST /portal/admin/test-email`: envía un email de prueba vía Plunk con token de admin, útil para validar configuración

- **Guía de integración para agentes Pi**
  - `docs/INTEGRATION-GUIDE.md`: instrucciones completas para enviar facturas desde otro proyecto, con ejemplos en curl y JavaScript, manejo de errores, polling, catálogos SRI

- **Tests de integración Plunk**
  - `PlunkIntegrationTest`: 15 tests con servidor HTTP fake simulando la API de Plunk (`/v1/verify`, `/v1/send`, `/v1/track`), cubriendo flujos completos de `sendPlatform` y `sendDocumentDelivery`

### Cambiado

- `PlunkClient.BASE_URL`: de `static final` a `static` para permitir tests con servidor fake

### Corregido

- `KEY49_EMAIL_ENABLED=false` en `.env.prod` bloqueaba todos los emails de plataforma; documentado y corregido
- `docker-compose.prod.yml`: expuesto puerto `127.0.0.1:5432` de PostgreSQL para conexiones con túnel SSH
- `package-for-vps.sh`: corregido `--exclude` que eliminaba `target/quarkus-app/` del tar
- `EmailVerificationServiceTest`: corregido `status` esperado de `"active"` a `"pending_approval"`

## [0.30.0] - 2026-06-08

### Agregado

- **Despliegue Docker de Producción**
  - `docker-compose.prod.yml`: orquestación completa con 7 servicios (Key49, PostgreSQL, PgBouncer, Redis, RabbitMQ, MinIO, Traefik)
  - `Dockerfile.jvm`: build runtime-only con artefacto pre-compilado, sin Maven (10 segundos)
  - `setup-vps.sh`: script de instalación todo-en-uno para VPS Ubuntu (instala Docker, configura firewall, genera secretos, despliega)
  - `package-for-vps.sh`: script de build local + empaquetado para envío al VPS
  - `docker/traefik/traefik.yml`: reverse proxy con SSL automático Let's Encrypt (dominio key49.apx5.com)
  - `docker/pgbouncer/pgbouncer.prod.ini`: connection pooler para producción
  - `docker/postgres/init-prod.sh`: inicialización automática de BD con tablas, clone_schema, compatibilidad PgBouncer MD5
  - `docker/postgres/init-dev-docker.sh`: inicialización de BD para desarrollo con tenant demo
  - `docker/generate-secrets.sh`: generador de contraseñas seguras
  - `docker/README.md`: documentación completa de ambos entornos (dev + prod)
  - `DEPLOY-VPS.md`: instrucciones para el agente Pi en el VPS

- **Flujo de Aprobación de Tenants**
  - Nuevo estado `pending_approval`: tenant verifica email pero requiere aprobación admin antes de emitir documentos
  - Migración `V014__add_pending_approval_status.sql`: agrega `pending_approval` al CHECK constraint de `tenants.status`
  - `TenantAdminService.approve()` / `reject()`: métodos de aprobación y rechazo con notas/motivo
  - `PortalAdminResource`: nuevos endpoints `GET /portal/admin/tenants`, `POST /portal/admin/tenants/{id}/approve`, `POST /portal/admin/tenants/{id}/reject`
  - Template `portal/admin/tenants.html`: panel admin con lista de tenants pendientes, botones aprobar/rechazar con diálogo de motivo
  - `EmailVerificationService`: después de verificar email, el tenant pasa a `pending_approval` en vez de `active`

- **Root Redirect**
  - `RootRedirectResource.java`: endpoint `GET /` que redirige con HTTP 303 a `/portal/login`
  - `ApiKeyAuthFilter.isPublicPath()`: agrega `/` como ruta pública (sin requerir API key)

### Cambiado

- **Dockerfile**: actualizado con perfil prod, JVM flags optimizados, healthcheck
- **docker-compose.yml**: servicios de desarrollo descomentados (PostgreSQL, Redis) con init automático
- **.env.prod**: configurado con Plunk como proveedor de email, SMTP deshabilitado para despliegue inicial
- **application.properties**: OpenTelemetry exporter por defecto cambiado de `otlp` a `cdi` (compatible nativo Quarkus 3.34)
- **OpenTelemetry**: exporter default `cdi` en vez de `otlp` (no requiere dependencia extra)

### Corregido

- **Traefik v3.3 → v3.7**: compatibilidad con Docker Engine 29.x
- **RabbitMQ**: eliminadas variables de entorno deprecadas (`RABBITMQ_VM_MEMORY_HIGH_WATERMARK`, `RABBITMQ_DISK_FREE_LIMIT`)
- **SMTP**: host vacío causaba error de validación en Quarkus; configurado con mock para despliegue sin SMTP
- **PgBouncer**: compatibilidad MD5 forzada en PostgreSQL 16 (SCRAM-SHA-256 → MD5)
- **ACM Email**: hardcodeado `patriciovalarezo@gmail.com` en `traefik.yml` (expansión de variables no funciona en todas las versiones)
- **Docker Compose**: symlink `.env` → `.env.prod` automático en `setup-vps.sh` para resolver variables

### Documentación

- `DEPLOY-NOVEDADES.md`: bitácora de los 9 problemas encontrados y resueltos durante el despliegue inicial

## [0.29.0] - 2026-04-16

### Agregado

- **Soporte de Plunk como proveedor de email** (T-110)
  - `PlunkClient`: cliente HTTP stateless para la API REST de Plunk (`/v1/verify`, `/v1/send`, `/v1/track`). Validación de destino con soft-fail, adjuntos Base64, rastreo de eventos
  - `PlunkEmailSender`: orquesta el flujo verify → send → track para envíos de documentos y plataforma
  - `PlatformEmailService`: nuevo CDI bean que unifica SMTP compartido y Plunk para emails de plataforma (verificación de cuenta, recuperación de contraseña, alertas de plan). Canal seleccionable vía `KEY49_PLATFORM_EMAIL_PROVIDER` (smtp | plunk)
  - `EmailProvider`: enum `SMTP` | `PLUNK`
  - `Tenant.emailProvider` y `Tenant.plunkApiKeyEnc`: cada tenant puede configurar su propio canal de envío (SMTP propio o Plunk)
  - **Portal settings**: selector de proveedor (SMTP / Plunk) con campo de API key siempre visible
  - **Migraciones**: `V011__add_plunk_email_provider.sql` — columnas `email_provider` y `plunk_api_key_enc` en `tenants`
  - **Variables de entorno** para canal de plataforma: `KEY49_PLATFORM_EMAIL_PROVIDER`, `KEY49_PLUNK_PLATFORM_API_KEY`, `KEY49_PLUNK_PLATFORM_FROM_EMAIL`, `KEY49_PLUNK_PLATFORM_FROM_NAME`

- **Omisión de notificaciones a Consumidor Final** (T-110)
  - `Tenant.notifyFinalConsumer` (default `true`): si `false`, el `NotifyConsumer` omite el envío de email cuando el receptor tiene identificación de todo nines (`9999999999` o `9999999999999`)
  - `NotifyConsumer.isFinalConsumer()`: helper estático con detección por longitud (10 o 13 dígitos) y caracteres
  - **Portal settings**: nuevo checkbox "Notificar a Consumidor Final" con descripción
  - **Migración**: `V013__add_notify_final_consumer.sql`

### Cambiado

- **`EmailService`: sin fallback al SMTP compartido de Key49 para documentos de tenant**
  - Cada tenant usa exclusivamente su canal configurado (Plunk o SMTP propio)
  - Si no hay SMTP configurado (`smtp_host` ausente), el envío se omite con log de advertencia
  - Eliminado overload `sendDocumentDelivery(EmailData)` sin tenant — el parámetro tenant es ahora obligatorio
  - `sendViaTenantSmtp()`: lanza `EmailSendException` al agotar reintentos (antes retornaba `false`)

- **`PlanAlertService`, `EmailVerificationService`, `PasswordResetService`**: migrados de inyección directa de `ReactiveMailer` a `PlatformEmailService`

- **`smtp_enabled` eliminado** (simplificación)
  - Columna eliminada de `tenants` — era redundante con la presencia de `smtp_host`
  - El SMTP se considera configurado si `smtp_host` está presente
  - **Migración**: `V012__remove_smtp_enabled.sql`
  - `SmtpConfigRequest`: campo `enabled` eliminado del DTO
  - Portal settings: eliminado checkbox "Habilitar SMTP personalizado" y referencia al servidor de Key49

### Corregido

- **`TenantCacheService`**: campos `email_provider` y `plunk_api_key_enc` ahora se serializan/deserializan en Redis. Sin este fix, tenants cacheados siempre usaban SMTP aunque tuvieran Plunk configurado
- **`PlunkClient.buildSendBody()`**: campo `from` enviado como string plano (antes como objeto `{name, email}`). Plunk rechazaba el formato objeto con HTTP 422
- **`PlunkClient.buildAttachmentsJson()`**: campo renombrado `type` → `contentType`. Plunk requiere `contentType` en adjuntos (HTTP 422 sin este fix)
- **`EmailService.sendViaPlunk()`**: lanza `EmailSendException` si `smtp_from` no está configurado (antes usaba el `fromAddress` global de Key49 como fallback)

### Tests

- `PlunkClientTest`: 14 tests — parseo de respuestas, escaping JSON, construcción de adjuntos
- `PlunkEmailSenderTest`: 7 tests — flujo verify/send/track con `mockStatic(PlunkClient.class)`
- `EmailServiceTest`: reescrito para el nuevo comportamiento sin SMTP compartido
- `NotifyConsumerTest`: 9 tests para `isFinalConsumer` + 5 casos para la lógica de omisión por Consumidor Final
- `TenantAdminServiceTest`: adaptado a DTOs sin `enabled`, con `notifyFinalConsumer`

---

## [0.28.0] - 2026-04-13

### Cambiado

- **Email SMTP: migración de Vert.x MailClient a Jakarta Mail** (T-109)
  - `SmtpClientFactory`: reescrito completamente — cachea `jakarta.mail.Session` (record `TenantSmtpSession`) en vez de `MailClient` de Vert.x. Eliminada dependencia de `Vertx`. Timeouts explícitos: connection=10s, read=30s, write=10s
  - `EmailService.sendViaTenantSmtp()`: usa `MimeMessage` + `MimeMultipart` + `Transport.send()` sincrónico. Eliminados imports de Vert.x (`MailMessage`, `MailClient`, `MailAttachment`, `Buffer`)
  - `TenantAdminResource.sendTestEmail()`: migrado a Jakarta Mail, eliminada inyección de `Vertx`
  - **Motivo**: Vert.x MailClient nunca completaba conexiones SSL (puerto 465) en worker threads de SmallRye — se bloqueaba 60s+ por deadlock interno con el event loop
  - Dependencia `angus-mail` agregada al POM (versión gestionada por Quarkus BOM 2.0.5)

- **API Key: prefijo unificado `k49_`**
  - `ApiKeyService`: eliminados prefijos `fec_test_`/`fec_live_`, reemplazados por `k49_`
  - `CreateApiKeyRequest`: eliminado campo `environment` del DTO
  - `ApiKeyManagementService`: eliminada validación de environment (test/production)

- **Wizard de registro: simplificado de 4 pasos a 3**
  - Eliminado paso 3 (configuración SMTP + webhook) — se pospone al portal post-registro
  - Paso 3 ahora es confirmación (resumen empresa + certificado + plan)
  - Schema del tenant generado como `tenant_<ruc>` (antes `tenant_<uuid>`)
  - Eliminado template `register-step4.html` (-193 líneas)
  - `RegistrationService`: eliminados `Step3Result`, `saveStep3()` (~100 líneas removidas)
  - `PortalResource`: eliminados endpoints de SMTP en registro y paso 4

- **Login: simplificado a solo email + contraseña**
  - Eliminadas pestañas "Email y Contraseña" / "API Key" con JavaScript
  - Formulario directo de email + password

### Agregado

- **Portal Settings: páginas de configuración post-registro**
  - `PortalSettingsResource`: nuevo controlador para settings del tenant
  - Templates: `settings-profile.html`, `settings-certificate.html`, `settings-smtp.html`, `settings-webhook.html`, `settings-delete.html`

- **Logo en RIDE (PDF)**
  - `RideDataMapper`: inyecta `ObjectStorageService`, descarga logo del tenant desde MinIO
  - Logo se pasa a todos los generadores RIDE (Invoice, CreditNote, DebitNote, Withholding, Waybill, PurchaseClearance) — antes se pasaba `null`
  - `TenantAdminService.UpdateTenantData`: nuevo campo `logoUrl` para persistir URL del logo

- **Handler 404 JSON en API**
  - `CatchAllExceptionMapper`: nuevo handler `NotFoundException` retorna JSON `{"error":{"code":"NOT_FOUND","message":"Resource not found"}}` con status 404 (antes devolvía HTML de Quarkus)

### Corregido

- **Webhook: NPE cuando no hay secreto configurado**
  - `WebhookDispatcher`: header `X-Webhook-Signature` ahora solo se agrega si `webhookSecret` no es null/blank

- **Caché SMTP en Redis**
  - `TenantCacheService`: campos SMTP (`smtp_host`, `smtp_port`, `smtp_user`, `smtp_password_enc`, `smtp_from`, `smtp_enabled`, `email_notifications_enabled`) ahora se serializan/deserializan correctamente en Redis. Antes un tenant cacheado perdía su configuración SMTP

- **OutboxPoller: shutdown limpio**
  - Nuevo flag `shutdownRequested` + listener `@Observes ShutdownEvent`. El scheduler ya no ejecuta queries después del shutdown de DataSource

- **Estandarización de fuente en portal**
  - Todas las páginas standalone (login, wizard, forgot-password, reset-password, register-success, verify-result) usan `--pico-font-size: 15px` (variable oficial de Pico CSS), consistente con `layout.html` del portal

- **Tests adaptados**: 2285 tests, 0 failures, 0 errors
  - `RegistrationServiceTest`: eliminados tests de `saveStep3` (SMTP/webhook en registro)
  - `ApiKeyServiceTest`, `ApiKeyManagementServiceTest`: adaptados a prefijo `k49_`
  - `PortalEndToEndTest`: login busca campo `email` (antes `api_key`)
  - `ApiKeyDtoTest`: eliminada validación de `environment`

## [0.27.12] - 2026-04-12

### Corregido

- **14 tests fallidos en suite completa** (T-108)
  - `DocumentMetrics`: renombrado contador global `key49.documents.failed` → `key49.documents.failed.global` para evitar `IllegalArgumentException` de Prometheus por colisión de tag keys con contadores dimensionados (`tenant`, `reason`). Corrige fallos en `SendConsumer`, `AuthorizeConsumer`, `DlqConsumer` y `DocumentMetricsTest`
  - `AuditLogAdminResource.parseDate()`: cambiado `ZoneOffset.UTC` → `Key49Constants.EC_ZONE` para que el filtro de fecha use zona Ecuador. Corrige fallo nocturno en `AuditLogAdminResourceTest`
  - Tests de repositorio (`QueryOptimizationTest`, `DocumentPartitionTest`, `PostgresMaintenanceTest`): agregado `RESET search_path` en `@AfterAll` para evitar polución del connection pool
  - `QuotaServiceTest` y `ApiKeyCacheServiceTest`: calificadas tablas con `public.` para prevenir dependencia de `search_path`. Corrige 10 errores por `relation "tenants" does not exist`
  - Suite completa: 2308 tests, 0 failures, 0 errors

## [0.27.11] - 2026-04-12

### Agregado

- **Documentación de planes y autoregistro** (T-107)
  - `API.md`: sección Rate Limiting actualizada con tabla de límites por plan (DEMO/STARTER/BUSINESS/ENTERPRISE); nueva sección "Gestión de Planes y Renovación" con endpoints de portal y admin; tabla de rutas del Portal ampliada con autoregistro (wizard 4 pasos) y verificación de email
  - `DEVELOPER-GUIDE.md`: sección Rate Limiting actualizada con límites por plan; nueva sección "Autoregistro y Planes" con flujo del wizard, verificación de email, tabla de planes, y ciclo de renovación; TOC actualizado
  - `PLANS.md` (nuevo): detalle de planes comerciales — cuotas, rate limits, precios placeholder, políticas de renovación, auto-renovación ENTERPRISE, ciclo de vida del plan, referencia al enum `PlanType`
  - `OPERATIONS.md`: nueva sección "Gestión de tenants y planes" — ciclo de vida del tenant, job de expiración, flujo de renovación, administración de renovaciones, verificación de email, rate limits por plan; índice actualizado

## [0.27.10] - 2026-04-12

### Agregado

- **Rate limiting por plan** (T-106)
  - `PlanType` enum: nuevos campos `writeRpm()`, `readRpm()`, `totalRpm()` con límites por plan:
    - DEMO: 10 write / 30 read rpm
    - STARTER: 30 write / 100 read rpm
    - BUSINESS: 60 write / 200 read rpm
    - ENTERPRISE: 200 write / 600 read rpm
  - Rate limits se aplican automáticamente al registrar tenant (DEMO), aprobar renovación de plan (`RenewalAdminService`), y al crear tenant vía autoregistro
  - Tests: 4 nuevos tests de rate limits en `PlanTypeTest`, 1 nuevo test en `RenewalAdminServiceTest`, assertion de rate limits en `RegistrationServiceTest` (121 tests total, 0 failures)

## [0.27.9] - 2026-04-12

### Agregado

- **Email de verificación en autoregistro** (T-105)
  - `EmailVerificationService` — genera token UUID (Redis, TTL 24h), envía email con enlace de verificación, verifica token y activa tenant (`email_verified = true`, `status = 'active'`)
  - Rate limiting: máximo 3 solicitudes de verificación por email por hora
  - `GET /portal/verify?token=...` — endpoint público de verificación con página de resultado (éxito/error)
  - Template HTML `email-verification.html` — email con enlace de verificación (24h expiración)
  - Template HTML `verify-result.html` — página de resultado de verificación
  - Tenant queda en `status = 'pending'` tras registro hasta verificar email
  - Página de registro exitoso muestra aviso de verificación de email pendiente
  - `PortalAuthFilter` — ruta `/portal/verify` exenta de autenticación
  - 18 tests unitarios: validación de inputs, rate limiting, generación y envío de token, normalización de email, verificación exitosa, token expirado, datos incompletos, idempotencia (ya verificado), tenant no pendiente, tenant no encontrado
  - Tests existentes actualizados: `RegistrationServiceTest` verifica nuevo flujo con `status = 'pending'` y envío de email de verificación

## [0.27.8] - 2026-04-12

### Agregado

- **Reset mensual de cuota — job programado** (T-104)
  - `PlanExpirationService` — job `@Scheduled` diario (00:05 ECT) que verifica planes expirados (`plan_expires_at <= now()`)
  - Planes no-Enterprise (DEMO, STARTER, BUSINESS): marca `status = 'expired'`, dispara webhook `plan.expired` y email de notificación
  - Planes Enterprise con auto-renovación: resetea `documents_used = 0`, extiende `plan_expires_at` 30 días, crea registro en `plan_renewals` como historial, dispara webhook `plan.renewed` y email
  - Invalidación de caché Redis del tenant en ambos flujos
  - `TenantRepository.findExpiredActive()` — nuevo método para buscar tenants activos con plan expirado
  - 25 tests unitarios: sin tenants expirados, flujo mixto expiración+renovación, continuación ante errores, expiración DEMO/STARTER/BUSINESS con invalidación de caché/webhook/sin webhook, auto-renovación Enterprise con reset cuota/extensión periodo/registro historial/webhook, detección de plan Enterprise

## [0.27.7] - 2026-04-12

### Agregado

- **Panel de administración de renovaciones** (T-103)
  - REST API admin (`/v1/admin/renewals`): listar con filtro por estado y paginación, detalle con datos del tenant, aprobar y rechazar con motivo
  - `RenewalAdminService` — lógica de negocio: aprobación (actualiza plan/cuota/documentsUsed=0, invalida caché Redis, webhook `plan.activated` + email), rechazo (webhook `plan.rejected` + email con motivo)
  - `RenewalAdminResource` — endpoint REST protegido por `AdminAuthFilter` (`X-Admin-Token`)
  - Portal admin (`/portal/admin/renewals`): tabla con filtros por estado, resumen de pendientes, botones aprobar/rechazar con confirmación, descarga de comprobantes de pago desde MinIO
  - `PortalAdminResource` — controlador del portal admin con autenticación por query parameter `token` validado contra `key49.admin.token`
  - Template `portal/admin/renewals.html` — vista Pico CSS independiente del layout tenant, con filtros, paginación y acciones inline
  - `PlanRenewalRepository` — nuevos métodos: `findByStatus()`, `countByStatus()`, `findAllPaged()`
  - `PortalAuthFilter` — exclusión de rutas `/portal/admin/*`, `/portal/forgot-password`, `/portal/reset-password`
  - 23 tests unitarios: listar sin filtro/con filtro/vacío, detalle existente/no encontrado, aprobación exitosa/plan actualizado/caché invalidada/webhook/sin webhook/documentsUsed reset/error renovación no encontrada/estado no pendiente/tenant no encontrado, rechazo exitoso/notes append/webhook/sin webhook/tenant null/no modifica plan

## [0.27.6] - 2026-04-12

### Agregado

- **Solicitud de renovación de plan desde el portal** (T-102)
  - Nueva página `/portal/plan` con vista del plan actual, barra de progreso de cuota (verde/amarillo/rojo), lista de planes disponibles y formulario de renovación
  - `PlanRenewalService` — lógica de negocio: validación de plan, verificación de renovaciones pendientes, subida de comprobante a MinIO, disparo de webhook
  - Formulario multipart: selección de plan, comprobante de pago (JPG/PNG/PDF, máx. 5 MB), observaciones
  - Comprobante almacenado en MinIO con ruta `plan-renewals/{tenant_id}/{renewal_id}.{ext}`
  - Registro en `plan_renewals` con `status = 'pending'`
  - Webhook `plan.renewal_requested` disparado al admin con datos de la solicitud + email de confirmación al tenant
  - Bloqueo de múltiples solicitudes pendientes simultáneas
  - `ObjectStorageService.storeRaw()` — nuevo método genérico para almacenar archivos con ruta y content-type explícitos
  - `PlanAlertService.fireAlert()` cambiado a `public` para uso cross-package
  - Enlace "Mi Plan" agregado a la navegación del portal
  - Historial de solicitudes con estados visuales (Pendiente/Aprobado/Rechazado)
  - 23 tests unitarios: obtención de plan, cálculo de porcentaje, solicitud exitosa con JPG/PDF, plan inválido, renovación pendiente, tenant no encontrado, archivo nulo/sobredimensionado/tipo no permitido, webhook, ruta MinIO, error de MinIO, extensiones, renovaciones pendientes

## [0.27.5] - 2026-04-12

### Agregado

- **Recuperación de contraseña del portal** (T-101b)
  - `PasswordResetService` — genera token UUID en Redis (TTL 30 min), envía email con enlace, restablece contraseña
  - Rate limiting: máximo 3 solicitudes por email por hora via contadores Redis
  - No revela si el email está registrado (seguridad contra enumeración de usuarios)
  - Token invalidado inmediatamente al usarse (antes de actualizar BD)
  - Email HTML con botón de acción y enlace de respaldo, estilo consistente con Key49
  - Template `forgot-password.html`: formulario de email, mensaje de confirmación tras envío
  - Template `reset-password.html`: formulario nueva contraseña, estados de token inválido/expirado y éxito
  - Template `password-reset-email.html`: email transaccional con enlace de recuperación
  - Endpoints: `GET/POST /portal/forgot-password`, `GET/POST /portal/reset-password`
  - Config: `key49.portal.base-url` para construir enlaces absolutos en emails
  - 21 tests unitarios: email nulo/vacío/inválido, rate limit, email no registrado, éxito, fallo de envío, token válido/expirado, contraseña corta/no coincide, tenant inactivo, orden de operaciones

## [0.27.4] - 2026-04-12

### Agregado

- **Wizard de autoregistro — Paso 4: Confirmación y creación** (T-101)
  - `RegistrationService.completeRegistration()` — orquesta creación completa del tenant desde datos en Redis
  - Crea tenant con plan DEMO (25 documentos, 30 días) via `TenantAdminService.create()`
  - Provisioning automático de esquema PostgreSQL (`clone_schema('tenant_template', ?)`)
  - Configura credenciales del portal (email + password hash del paso 1)
  - Almacena certificado cifrado (AES-256-GCM) desde datos del paso 2
  - Configura SMTP si fue proporcionado en paso 3
  - Configura webhook URL si fue proporcionada en paso 3
  - Genera API key via `ApiKeyManagementService.create()` — se muestra una sola vez
  - Limpia sesión temporal de Redis tras éxito
  - Template `register-step4.html`: resumen de configuración (empresa, certificado, ambiente, SMTP/webhook, plan DEMO) con botón "Crear mi cuenta"
  - Template `register-success.html`: muestra API key con botón copiar, advertencia de visibilidad única, próximos pasos de integración
  - Endpoints: `GET /portal/register/step4`, `POST /portal/register/step4`
  - Cookie `KEY49_REG` eliminada tras registro exitoso
  - 10 tests unitarios: sesión expirada, paso incompleto, datos faltantes (paso 1, certificado), registro exitoso, con SMTP, con webhook, TenantException, excepción inesperada, environment PRODUCTION

## [0.27.3] - 2026-04-12

### Agregado

- **Wizard de autoregistro — Paso 3: SMTP y webhook (opcional)** (T-100)
  - `RegistrationService.saveStep3()` — valida y almacena configuración opcional de SMTP y webhook
  - SMTP opcional: host + puerto obligatorios si se configura algún campo, contraseña cifrada con AES-256-GCM
  - Webhook URL opcional con validación SSRF via `WebhookUrlValidator` (bloquea redes privadas, localhost, cloud metadata)
  - Si no configura SMTP → mensaje informativo "Se usará el servicio de email de Key49"
  - Template `register-step3.html`: formulario SMTP (host, puerto, usuario, contraseña, email remitente), botón "Probar conexión SMTP" (HTMX), campo webhook URL
  - Endpoints: `GET /portal/register/step3`, `POST /portal/register/step3`, `POST /portal/register/test-smtp`
  - Prueba SMTP via socket con lectura de banner 220, timeout 5 segundos
  - 14 tests unitarios: sesión expirada, skip total, SMTP parcial, puerto inválido/fuera de rango, email remitente inválido, SMTP completo, webhook SSRF, webhook esquema inválido, SMTP+webhook juntos, SMTP sin auth

## [0.27.2] - 2026-04-12

### Agregado

- **Wizard de autoregistro — Paso 2: Certificado .p12** (T-099)
  - `RegistrationService.saveStep2()` — valida archivo .p12 (máx. 50 KB, magic byte 0x30), contraseña, ambiente
  - Extrae metadata del certificado: sujeto, emisor, serial, expiración via `CertificateMetadataExtractor`
  - Certificado expirado → rechazado con mensaje claro
  - Cifra .p12 y contraseña con AES-256-GCM (`CertificateEncryptor`) antes de guardar en Redis
  - Template `register-step2.html`: upload de archivo, contraseña, selector TEST/PRODUCCIÓN
  - Muestra resumen del certificado al usuario antes de continuar al paso 3
  - Endpoints: `GET /portal/register/step2`, `POST /portal/register/step2` (multipart)
  - Cookie `KEY49_REG` valida sesión de registro activa; redirige si expiró
  - 10 tests nuevos (SaveStep2): sesión expirada, archivo nulo/vacío/grande, magic byte, contraseña, ambiente, cert inválido, cert válido

## [0.27.1] - 2026-04-12

### Agregado

- **Wizard de autoregistro — Paso 1: Datos de empresa** (T-098)
  - `RegistrationService` — validación de RUC (módulo 11) + verificación de duplicados, almacena paso 1 en Redis (TTL 30 min)
  - Si el RUC ya está registrado → BLOQUEA el registro y sugiere recuperar contraseña
  - Verificación asíncrona de RUC via HTMX (`POST /portal/register/verify-ruc`)
  - Template `register.html` con formulario multi-paso (Pico CSS + HTMX), indicador visual de pasos 1-4
  - Validación server-side: RUC, email no duplicado, razón social mín. 3 chars, contraseña mín. 8 chars, confirmación
  - Cookie `KEY49_REG` con registrationId para continuar en paso 2
  - `PortalAuthFilter` actualizado para excluir `/portal/register` de autenticación
  - Enlace "Registrarse" agregado en página de login
  - 16 tests: RegistrationService (verificación RUC 5, paso 1 validaciones 8, datos Redis 3)
  - Nueva tarea T-101b (recuperación de contraseña del portal) agregada a TASKS.md

## [0.27.0] - 2026-04-11

### Agregado

- **Autenticación del portal por contraseña** (T-097)
  - Nuevas columnas en `public.tenants`: `email` (UNIQUE parcial), `email_verified`, `portal_password_hash`
  - Migración `V010__add_portal_auth_columns.sql`
  - `PasswordHasher` — BCrypt cost 12 con BouncyCastle (reutiliza dependencia existente)
  - `PortalSessionService.loginWithPassword(email, password)` — autenticación por email+contraseña
  - `POST /portal/login` ahora acepta email+contraseña además de API key
  - Login template actualizado con pestañas: "Email y Contraseña" / "API Key"
  - Endpoint `PUT /v1/admin/tenants/{id}/portal-credentials` para configurar email y contraseña
  - Sesión Redis existente se reutiliza (30 min TTL, misma cookie `KEY49_SESSION`)
  - Refactor: método `createSession()` extraído para evitar duplicación
  - 12 tests: PasswordHasher (5), PortalSessionService (7)

## [0.26.5] - 2026-04-11

### Agregado

- **Envío de email con SMTP del tenant** (T-096)
  - `SmtpClientFactory` con caché LRU (máx. 50 entradas) de clientes Vert.x `MailClient` por tenant
  - Descifra `smtp_password_enc` (AES-256-GCM) solo al momento de crear el cliente, no cachea en claro
  - Detección automática de cambio de configuración SMTP (hash de config) para invalidar caché
  - Fallback: si SMTP del tenant falla 3 veces → usa SMTP compartido de Key49 con log warning
  - `@PreDestroy` cierra todos los clientes SMTP al apagar la aplicación
  - `EmailService` reescrito para soportar envío tanto con SMTP compartido como con SMTP del tenant
- **Notificaciones de email opcionales por tenant**
  - Nueva columna `email_notifications_enabled` en `public.tenants` (default `true`)
  - Migración `V009__add_email_notifications_enabled.sql`
  - Si `emailNotificationsEnabled = false`, el `NotifyConsumer` salta Phase 4 (email) y marca `emailStatus = "SKIPPED"`
  - El documento transiciona a `NOTIFIED` normalmente sin intentar envío de email
  - Campo configurable desde `PUT /v1/admin/tenants/{id}/smtp` junto con el resto de la config SMTP
  - Invalidación de caché `SmtpClientFactory` al cambiar configuración desde admin endpoint
  - 19 tests nuevos/actualizados: SmtpClientFactory (5), EmailService (2), NotifyConsumer (1), TenantAdminService (2), TenantDto (ajustados)

## [0.26.4] - 2026-04-13

### Agregado

- **Configuración SMTP por tenant** (T-095)
  - Nuevas columnas en `public.tenants`: `smtp_host`, `smtp_port`, `smtp_user`, `smtp_password_enc` (AES-256-GCM), `smtp_from`, `smtp_enabled`
  - Migración `V008__add_smtp_config.sql` con constraints de validación (`chk_tenants_smtp_config`, `chk_tenants_smtp_port`)
  - Endpoint `PUT /v1/admin/tenants/{id}/smtp` para configurar SMTP personalizado del tenant
  - Endpoint `POST /v1/admin/tenants/{id}/smtp/test` para probar conexión y enviar email de prueba
  - Contraseña SMTP cifrada con AES-256-GCM usando la misma clave maestra (`KEY49_MASTER_KEY`)
  - Test de conexión via socket (5s timeout) + envío de email de prueba via Vert.x mail client
  - Audit trail para `smtp.configured` y `smtp.tested`
  - 8 tests unitarios: validaciones de habilitación SMTP, DTOs request/response

## [0.26.3] - 2026-04-13

### Agregado

- **Alertas de cuota por webhook y email** (T-094)
  - `PlanAlertService` en paquete `notify.plan`: dispara webhooks y emails al cruzar umbrales de cuota
  - Evento `plan.quota_warning` al alcanzar 80% de `document_quota`
  - Evento `plan.quota_exhausted` al agotar la cuota
  - Evento `plan.expiring` para planes que vencen en ≤7 días
  - Job `@Scheduled` diario (08:00 ECT) para verificar planes próximos a vencer
  - Integración con `QuotaService.reserveQuota()` — alertas se disparan automáticamente tras cada reserva
  - Webhooks con HMAC-SHA256 (headers `X-Key49-Event`, `X-Key49-Signature`), validación SSRF
  - Emails en texto plano con cuerpo descriptivo en español
- **20 tests nuevos** (`PlanAlertServiceTest`):
  - Detección de umbrales: `crossedWarningThreshold` (4 variantes), `justExhausted` (2)
  - Alertas end-to-end: warning, exhausted, ambos simultáneos, sin email, plan expiring
  - Planes no alertados: >7 días, ya expirados
  - Payloads: formato JSON correcto, `escapeJson`, `computeHmac` HMAC-SHA256
  - Observable `firedAlerts` para verificación sin dependencia de MockMailbox

## [0.26.2] - 2026-04-13

### Agregado

- **Validación de cuota en emisión de documentos** (T-093)
  - `QuotaService` centralizado: `reserveQuota()` con SELECT + UPDATE atómico, `releaseQuota()` con GREATEST para evitar negativos
  - Integrado en los 7 servicios de creación: Invoice, CreditNote, DebitNote, Withholding, Waybill, PurchaseClearance, RawDocument
  - HTTP 402 `PLAN_EXPIRED` cuando `plan_expires_at < now()`
  - HTTP 402 `QUOTA_EXHAUSTED` cuando `documents_used >= document_quota`
  - Liberación automática de cuota en todos los consumers al transicionar a REJECTED o FAILED (SignConsumer, SendConsumer, AuthorizeConsumer, ConsumerErrorHandler, DlqConsumer, RetryPoller)
- **10 tests nuevos** (`QuotaServiceTest`):
  - Reserva exitosa, cuota agotada (402), plan expirado (402), sin expiración, expiración futura, múltiples reservas hasta límite
  - Concurrencia: 10 hilos con 1 cuota restante → solo 1 éxito
  - Liberación correcta, no baja de 0

## [0.26.1] - 2026-04-12

### Agregado

- **Schema de planes y cuotas en BD** (T-092)
  - 5 nuevas columnas en `public.tenants`: `plan_type`, `document_quota`, `documents_used`, `plan_starts_at`, `plan_expires_at`
  - Nueva tabla `public.plan_renewals`: historial de renovaciones y cambios de plan
  - 3 CHECK constraints en tenants: `chk_tenants_plan_type`, `chk_tenants_document_quota`, `chk_tenants_documents_used`
  - 4 CHECK constraints en plan_renewals: plan_type, status, quota, amount
  - Actualizado `chk_tenants_status` para incluir estado `'failed'` (requerido por T-091)
  - Enum Java `PlanType` con cuotas por defecto: DEMO(25), STARTER(100), BUSINESS(500), ENTERPRISE(5000)
  - Entidad `PlanRenewal` y repositorio `PlanRenewalRepository`
  - Migración `db/migrations/public/V007__add_plans_and_quotas.sql`
- **22 tests nuevos**:
  - 14 tests de integración (`PlanQuotaMigrationTest`): defaults, constraints, FK cascade, índices
  - 8 tests unitarios (`PlanTypeTest`): enum values, fromCode, validaciones
- Actualizada documentación `DATABASE.md` con nuevas tablas y columnas

## [0.26.0] - 2026-04-11

### Agregado

- **Provisioning automático en `TenantAdminService`** (T-091)
  - `TenantAdminService.create()` ejecuta `clone_schema('tenant_template', :schema)` tras INSERT
  - Transición automática a `status = 'active'` tras provisioning exitoso
  - Si falla el clonado: `status = 'failed'`, lanza `TenantException(PROVISIONING_FAILED, 500)`
  - Validación de schema_name con `TenantSchemaResolver.validate()` (prevención inyección SQL)
  - Invalidación de caché Redis del tenant tras activación
  - JDBC PreparedStatement con conexión separada para DDL
- **7 tests de integración** para provisioning automático:
  - Creación + activación, verificación de tablas, accesibilidad con SET search_path
  - Duplicados de RUC y schema_name, fallo por esquema pre-existente en PG
- Actualizado Javadoc de `TenantAdminResource` para reflejar provisioning automático

## [0.25.9] - 2026-04-11

### Agregado

- **Función PL/pgSQL `clone_schema()`** (T-090): provisioning automático de tenants
  - Duplica tablas regulares, particionadas, índices, constraints y sequences
  - Valida que el esquema destino no exista (previene sobreescritura)
  - Valida formato del nombre de esquema (inyección SQL)
  - Maneja tablas particionadas: copia parent, particiones, PK, UNIQUE e índices
- **Esquema `tenant_template`**: plantilla con tablas V001–V006 en estado final
  - `documents` particionada por `issue_date` con particiones mensuales
  - `outbox`, `webhook_deliveries`, `audit_log` con todos sus índices
- **Migración** `db/migrations/public/V006__create_clone_schema_and_template.sql`
- **15 tests de integración** para `clone_schema()`: clonación, estructura, errores
- **Documentación** en `DB-ADMIN.md`: sección de provisioning automático y mantenimiento del template
- Actualizado `db/init-dev.sh` para usar `clone_schema()` en lugar de scripts manuales

## [0.25.8] - 2026-04-11

### Agregado

- **Guía operativa del sistema** (T-084A): `docs/OPERATIONS.md`
- Flujo end-to-end de un comprobante con tiempos típicos por etapa
- Topología RabbitMQ: exchanges, colas, routing keys, prefetch por consumer
- Reintentos con backoff exponencial: 5s→15s→45s→135s→405s, clasificación de errores
- Máquina de estados completa con diagrama ASCII y tabla de transiciones
- Circuit breaker: parámetros SRI/MinIO, comportamiento en apertura, semi-abierto, cierre
- Redis: qué se cachea, TTL por tipo, comportamiento ante caída (degradación graceful)
- MinIO: estructura de rutas, artefactos por documento, timeouts, circuit breaker
- PgBouncer: modo transaction, SET LOCAL search_path, sizing del pool
- Outbox pattern: flujo de publicación, FOR UPDATE SKIP LOCKED, limpieza nocturna
- Webhooks: HMAC-SHA256, validación SSRF, reintentos (10s→60s→300s), tipos de evento
- Idempotencia: flujo con X-Idempotency-Key, unicidad de documento, reciclaje
- Tabla de resiliencia ante caídas: impacto y recuperación por componente
- Apagado graceful: secuencia de 30s, re-encolado automático de mensajes

## [0.25.7] - 2026-04-11

### Cambiado

- **Docker production image optimizado** (T-084): Dockerfile reescrito con multi-stage build
- Stage 1: Maven 3.9 + Temurin 25 para compilación con cache de dependencias
- Stage 2: JRE 25 Alpine (~331 MB total) con usuario no-root `key49`
- JVM flags de producción: MaxRAMPercentage=75%, G1GC, StringDeduplication, ExitOnOutOfMemoryError
- HEALTHCHECK integrado: `curl -f http://localhost:8080/q/health/ready` cada 30s
- Zona horaria America/Guayaquil preconfigurada en la imagen
- `.dockerignore` para excluir tests, docs, IDE y archivos innecesarios del build context
- Evaluación de GraalVM native image: no recomendado actualmente (SOAP/XAdES-BES)
- Documentación completa en `DEPLOYMENT.md`: build, run, JVM flags, dimensionamiento

## [0.25.6] - 2026-04-10

### Agregado

- **Notificaciones de estado del sistema por tenant** (T-083): `GET /v1/system/status`
- Endpoint unificado que agrega health checks de SRI (Recepción/Autorización), MinIO, PostgreSQL y RabbitMQ
- Respuesta con `overall` (operational/outage) y detalle por componente
- `SystemStatusMonitor`: job programado cada 2 min que detecta transiciones de estado del SRI
- Webhook `system.incident` cuando un servicio SRI pasa de UP a DOWN (broadcast a todos los tenants)
- Webhook `system.resolved` cuando un servicio SRI se recupera (DOWN a UP)
- Webhook `certificate.expired` diario a tenants con certificado vencido (complementa `certificate.expiring`)
- Método `broadcastMaintenance()` para notificar ventanas de mantenimiento (`system.maintenance`)
- HMAC-SHA256 en todos los webhooks del sistema
- 9 tests unitarios (SystemStatusResourceTest): toComponentStatus, resolveOverall, ComponentStatus record
- 17 tests unitarios (SystemStatusMonitorTest): checkComponent, escapeJson, extractError, computeHmac, buildCertExpiredPayload, resetState
- 8 tests E2E (SystemStatusEndToEndTest): status completo, componentes individuales, autenticación, content-type

## [0.25.5] - 2026-04-10

### Agregado

- **API de consulta masiva y exportación CSV** (T-082): `GET /v1/documents/export`
- Streaming response con `StreamingOutput` para descargas grandes sin cargar todo en memoria
- Consultas en lotes de 500 documentos con HQL paginado
- Límite de 10,000 registros por exportación con validación previa (count-first)
- Filtros: `from`/`to` (obligatorios), `status`, `document_type`, `recipient_id`
- Campos CSV: access_key, document_type, establishment, issue_point, sequence_number, recipient_id, recipient_name, total_amount, status, issue_date, authorization_date
- Headers: `Content-Disposition` con nombre de archivo dinámico, `X-Export-Count`
- Escapado CSV robusto: comillas dobles, comas, saltos de línea
- 11 tests unitarios (DocumentExportTest): escapeCsv, toCsvRow, constante MAX
- 10 tests E2E (DocumentExportEndToEndTest): exportar, filtrar, caracteres especiales, validación

## [0.25.4] - 2026-04-10

### Agregado

- **Dashboard de métricas del tenant en portal** (T-081): nueva página `/portal/metrics`
- Cards de resumen: Autorizados, En proceso, Fallidos, Total
- Gráfico de barras CSS: documentos emitidos por día (últimos 30 días)
- Último documento emitido con enlace a detalle y badge de estado
- Estado del certificado de firma: vigente/por vencer/vencido/sin certificado
- Navegación actualizada en layout con enlaces a Documentos y Métricas
- 6 tests E2E (PortalEndToEndTest): métricas, contadores, certificado, gráfico, nav, autenticación
- 10 tests unitarios (PortalMetricsTest): DailyCount record, lógica de estado de certificado

## [0.25.3] - 2026-04-10

### Agregado

- **Retry manual desde portal web** (T-080): botón "Reintentar" en documentos FAILED con fecha de hoy
- `POST /portal/documents/{id}/retry`: endpoint que valida estado FAILED + fecha emisión = hoy, resetea retry_count a 0, transiciona a CREATED y republica en cola de firma
- Mensajes de feedback en vista de detalle: éxito, estado inválido, fecha inválida
- Registro de auditoría (`portal.retry`) con actor, IP y documento
- 13 tests unitarios (PortalRetryTest): transiciones de estado, validación de fecha, elegibilidad
- 6 tests E2E (PortalEndToEndTest): botón visible/oculto según estado y fecha, rechazo por estado/fecha, autenticación requerida

## [0.25.2] - 2026-04-10

### Agregado

- **Structured logging con contexto de tenant** (T-079): MDC con `tenant` y `documentId` en todos los logs
- `MdcContext`: utilidad centralizada para set/clear de campos MDC (`tenant`, `documentId`)
- `MdcFilter`: filtro HTTP (priority 25) que establece MDC desde TenantContext (API) o PortalSession (portal), limpia en respuesta
- MDC en 5 consumers: SignConsumer, SendConsumer, AuthorizeConsumer, NotifyConsumer, DlqConsumer — set al inicio, clear en finally
- MDC en OutboxPoller: set por iteración de tenant, clear tras cada tenant
- Formato de log actualizado: `tenant=%X{tenant} doc=%X{documentId}` añadido al console format
- 12 tests unitarios: 7 en MdcContextTest + 5 en MdcFilterTest
- `PortalAuthFilter.PORTAL_SESSION_ATTR` hecho público para acceso desde MdcFilter

## [0.25.1] - 2026-04-10

### Agregado

- **Alertas SLA y métricas de negocio** (T-078): regla de alerta para detectar documentos sin autorizar fuera de SLA
- `SlaAuthorizationAlertRule`: itera todos los tenants activos y consulta documentos en estados intermedios (CREATED, SIGNED, SENT, RECEIVED) más antiguos que el umbral configurado
- Métrica `key49.sla.breach{tenant, type=authorization_latency}` incrementada por cada tenant con incumplimiento
- Schedule dedicado cada 5 minutos (`alert-evaluator-sla`) en `AlertEvaluator`
- Configuración: `key49.alerts.sla-authorization-minutes` (default 5)
- Notificación vía email y webhook cuando se detectan documentos atascados
- 8 tests unitarios en `SlaAuthorizationAlertRuleTest` (stubs para TenantRepository y TenantConnectionManager)

## [0.25.0] - 2026-04-10

### Agregado

- **Métricas dimensionadas por tenant** (T-077): tag `tenant` en todas las métricas de negocio para desglose por cliente
- `DocumentMetrics` rediseñado: conserva contadores globales backward-compatible y añade métodos tenant-dimensionados
- Contadores con tag tenant: `key49.documents.created{tenant, type}`, `key49.documents.authorized{tenant}`, `key49.documents.failed{tenant, reason}`
- Timers SRI con tag tenant: `key49.sri.latency{tenant, operation=reception|authorization}`
- Contadores de notificación: `key49.email.sent{tenant}`, `key49.email.failed{tenant}`, `key49.webhook.dispatched{tenant}`
- Instrumentación en consumers: `SendConsumer` (timer recepción + rejected), `AuthorizeConsumer` (timer autorización + authorized + rejected), `DlqConsumer` (failed), `NotifyConsumer` (email sent/failed + webhook dispatched)
- Instrumentación en 7 servicios de creación de documentos: `InvoiceService`, `CreditNoteService`, `DebitNoteService`, `WithholdingService`, `PurchaseClearanceService`, `WaybillService`, `RawDocumentService`
- Métricas solo se registran para creaciones reales (no retornos idempotentes)
- Deprecated: `sriReceptionTimer()` y `sriAuthorizationTimer()` sin tenant (mantienen backward-compat)
- Tests: `DocumentMetricsTest` (23 tests — contadores globales, tenant-dimensionados, timers SRI, notificación, aislamiento entre tenants)

## [0.24.3] - 2026-04-10

### Agregado

- **Rotación de certificados .p12 sin downtime** (T-076): permite subir un certificado pendiente sin reemplazar el activo, y activarlo cuando se desee
- Migración `V005__add_pending_certificate.sql`: 5 columnas `pending_certificate_*` en tabla `tenants` (p12, password_enc, subject, expiration, serial)
- Campos `pending_certificate_*` en entidad `Tenant` para almacenar certificado pendiente de activación
- `TenantAdminService.rotateCertificate()`: almacena certificado en campos pending sin modificar el activo ni invalidar caché
- `TenantAdminService.activateCertificate()`: mueve pending→activo atómicamente, limpia pending, invalida caché de tenant y certificado
- Endpoints admin: `POST /v1/admin/tenants/:id/certificate/rotate`, `POST /v1/admin/tenants/:id/certificate/activate`
- Endpoints self-service: `POST /v1/tenant/certificate/rotate`, `POST /v1/tenant/certificate/activate`
- `CertificateStatusResponse.PendingCertificate`: nested record con subject, serial, expiresAt, valid, daysUntilExpiration
- Endpoint `GET /certificate/status` actualizado para incluir info del certificado pendiente cuando existe
- `TenantResponse.CertificateSummary.pendingRotation`: indica si hay rotación pendiente
- Acciones de auditoría: `certificate.rotated`, `certificate.activated`
- Error `NO_PENDING_CERTIFICATE` (422) al intentar activar sin certificado pendiente
- Ventana de gracia inherente: documentos en vuelo continúan firmándose con certificado activo hasta activación
- Tests: `CertificateRotationTest` (4 tests lógica de campos pending), `TenantDtoTest` ampliado (8 tests nuevos para pendingRotation y PendingCertificate)

## [0.24.2] - 2026-04-10

### Agregado

- **Audit log de operaciones sensitivas** (T-075): registro centralizado en `public.audit_log` para todas las operaciones críticas
- Tabla `public.audit_log` con campos `tenant_id`, `actor`, `action`, `resource`, `resource_id`, `ip_address`, `details` (JSONB), `created_at` — migración `V004__create_audit_log.sql`
- Entidad `AuditLog` con `@Table(schema = "public")` — funciona independientemente del `search_path` activo del tenant
- `AuditService.record()`: servicio centralizado `@Transactional` que registra entradas de auditoría
- `AuditService.resolveIp()`: extrae IP del cliente desde `X-Forwarded-For` o `remoteAddress`
- Acciones auditadas: `portal.login`, `portal.logout`, `api_key.created`, `api_key.revoked`, `tenant.created`, `tenant.updated`, `certificate.uploaded`, `document.voided`
- Instrumentación en 12 recursos: `PortalResource`, `ApiKeyResource`, `TenantAdminResource`, `TenantProfileResource`, `InvoiceResource`, `CreditNoteResource`, `DebitNoteResource`, `WithholdingResource`, `PurchaseClearanceResource`, `WaybillResource`
- Endpoint admin `GET /v1/admin/audit-log` con filtros: `tenant_id`, `action`, `date_from`, `date_to`, paginación
- `AuditLogResponse` DTO y `AuditLogAdminResource` para consulta administrativa
- Tests: `AuditServiceTest` (7 tests resolveIp), `AuditLogResponseTest` (4 tests DTO/serialización), `AuditLogAdminResourceTest` (9 tests integración con filtros y paginación)

## [0.24.1] - 2026-04-10

### Agregado

- **Rate limiting granular por endpoint** (T-074): límites independientes para escritura y lectura por tenant
- `EndpointCategory` enum: clasifica métodos HTTP en `WRITE` (POST/PUT/PATCH/DELETE) y `READ` (GET/HEAD/OPTIONS) con suffix para clave Redis
- Campos `rate_limit_write_rpm` (default 30) y `rate_limit_read_rpm` (default 200) en entidad `Tenant`
- Migración `V003__add_granular_rate_limits.sql`: agrega columnas con defaults en tabla `tenants`
- Métrica Micrometer `key49.rate_limit.rejected` con tags `tenant` y `category` para monitoreo de rechazos
- Tests `EndpointCategoryTest` (parametrizados) y `GranularRateLimitTest` (integración) para validar aislamiento de límites

### Cambiado

- `RateLimiter`: acepta `EndpointCategory`, clave Redis ahora `ratelimit:{prefix}:{write|read}`
- `RateLimitFilter`: detecta categoría por método HTTP, selecciona límite write/read del `TenantContext`
- `ApiKeyCacheService`: `CachedApiKeyData` incluye campos granulares, serialización Redis actualizada con backward compatibility
- `ApiKeyAuthFilter`: propaga límites write/read al `TenantContext`
- `TenantResponse` y `UpdateTenantRequest`: incluyen campos `rateLimitWriteRpm` y `rateLimitReadRpm`
- `TenantAdminService`: soporte para actualizar límites granulares por tenant

## [0.24.0] - 2026-04-10

### Agregado

- **Auditoría de seguridad OWASP Top 10** (T-073): auditoría completa del codebase con 23 hallazgos y remediaciones
- `WebhookUrlValidator`: protección SSRF — valida URLs de webhook contra redes internas (loopback, link-local, site-local, metadata cloud 169.254.169.254), resolución DNS obligatoria y solo esquemas HTTP/HTTPS
- `AdminAuthFilter`: autorización dedicada para endpoints `/v1/admin/*` con header `X-Admin-Token` y comparación time-safe (`MessageDigest.isEqual`)
- `CatchAllExceptionMapper`: catch-all para excepciones no manejadas — retorna respuesta genérica sin exponer stack traces ni datos internos
- Cookie `Secure` flag configurable por perfil (`key49.portal.secure-cookie`), activado por defecto en producción
- SMTP TLS requerido en producción (`%prod.quarkus.mailer.start-tls=REQUIRED`)
- Swagger UI deshabilitado en producción (`%prod.quarkus.swagger-ui.always-include=false`)
- Documentación `docs/SECURITY.md` con inventario completo de controles y hallazgos

### Cambiado

- `ApiKeyAuthFilter`: endpoints `/v1/admin/*` excluidos de autenticación por API key (protegidos por `AdminAuthFilter`)
- `WebhookDispatcher`: validación SSRF obligatoria + deshabilitación de redirects (`HttpClient.Redirect.NEVER`)
- `CertificateExpirationNotifier`: validación SSRF + deshabilitación de redirects en webhooks de expiración
- `StorageExceptionMapper`: mensaje genérico sin leak de detalles internos de MinIO/S3
- `PortalSessionService`: session ID truncado a 8 caracteres en logs de logout

### Corregido

- `TenantSchemaResolverTest`: strings corruptas en `@ValueSource` reconstruidas
- `QueryOptimizationTest`: variables truncadas en assertion de índice parcial

## [0.23.3] - 2026-04-10

### Agregado

- **Monitoreo de queries y optimización de índices** (T-072): herramientas de análisis de queries y nuevos índices optimizados
- Migración `V006__add_query_optimization_indexes.sql`: índice parcial `idx_documents_pending` para documentos en tránsito y compuesto `idx_documents_status_type_date` para queries de listado
- Script `db/maintenance/top_queries.sh`: extrae top N queries por tiempo total, frecuencia y promedio desde `pg_stat_statements`
- Script `db/maintenance/explain_pipeline_queries.sh`: ejecuta EXPLAIN ANALYZE en 11 patrones de query del pipeline
- Sección "Monitoreo de queries (pg_stat_statements)" en `DB-ADMIN.md` con instrucciones para habilitar en PostgreSQL local y Docker
- Documentación de cobertura de índices por patrón de acceso y consultas manuales útiles
- 8 tests de integración en `QueryOptimizationTest` que verifican: índice parcial de pendientes, índice compuesto para listados, partition pruning, y cobertura de todos los índices

## [0.23.2] - 2026-04-10

### Agregado

- **Mantenimiento automatizado de PostgreSQL** (T-071): suite completa de scripts de mantenimiento en `db/maintenance/`
- Script `vacuum_analyze.sh`: VACUUM ANALYZE en todos los esquemas tenant + public, con soporte para VACUUM FULL y esquema individual
- Script `tune_autovacuum.sh`: configura `autovacuum_vacuum_scale_factor=0.05` en tabla documents (y particiones) para vacuum más agresivo
- Script `monitor_bloat.sh`: reporta dead tuples, tamaños de tabla/índice, actividad autovacuum, y tablas que necesitan vacuum
- Script `reindex_concurrently.sh`: reconstruye índices sin downtime usando REINDEX CONCURRENTLY
- Crontab recomendado para producción documentado en `DB-ADMIN.md`
- Sección "Mantenimiento automatizado" en `DB-ADMIN.md` con guía operativa de cada script
- 8 tests de integración en `PostgresMaintenanceTest` que verifican: VACUUM ANALYZE, autovacuum tuning, dead tuples tracking, REINDEX CONCURRENTLY, table sizes, y validez de índices

## [0.23.1] - 2026-04-10

### Agregado

- **Particionamiento de tabla `documents`** (T-070): script de migración `V005__partition_documents.sql` que convierte la tabla en particionada por rango mensual sobre `issue_date`
- Script de mantenimiento `db/maintenance/create_monthly_partitions.sh` para crear particiones futuras vía cron
- Partition pruning en queries con filtro de fecha: PostgreSQL escanea solo la partición del mes consultado
- Índice nuevo `idx_documents_created_at` para queries de monitoreo por timestamp
- 8 tests de integración que verifican: enrutamiento a particiones, partition pruning con EXPLAIN, lookups por PK sin `issue_date` en WHERE, partición default, y operaciones CRUD
- Sección "Particionamiento de documents" en `DB-ADMIN.md` con guía operativa completa
- Documentación de particionamiento en `DATABASE.md` con tabla de impacto en constraints

### Cambiado

- PK de `documents` pasa de `(document_id)` a `(document_id, issue_date)` — requerido por PostgreSQL para la clave de partición
- UNIQUE constraints incluyen `issue_date` — unicidad práctica se mantiene por diseño de access_key/idempotency_key
- FK de `webhook_deliveries` → `documents` eliminada — integridad referencial se mantiene en capa de aplicación

## [0.23.0] - 2026-04-10

### Agregado

- **PgBouncer como connection pooler** (T-069): configuración de PgBouncer en modo `transaction` para gestión eficiente de conexiones PostgreSQL con múltiples tenants
- Archivos de configuración `docker/pgbouncer/pgbouncer.ini` y `docker/pgbouncer/userlist.txt`
- Servicio `pgbouncer` en `docker-compose.yml` (imagen `edoburu/pgbouncer:1.23.1-p2`)
- Servicio `postgres` des-comentado en `docker-compose.yml`
- Sección "PgBouncer como Connection Pooler" en `DEPLOYMENT.md`

### Cambiado

- `TenantSchemaResolver.buildSearchPathSql()` ahora genera `SET LOCAL search_path` en lugar de `SET search_path` — compatible con PgBouncer modo `transaction` (se resetea automáticamente al finalizar la transacción)
- Removido `new-connection-sql=SET application_name` de `application.properties` (incompatible con PgBouncer modo `transaction`)
- Corregida sección "Gestión de Conexiones PostgreSQL por Tenant" en `ARCHITECTURE.md` — reflejaba Vert.x Reactive PgPool pero la implementación real es JDBC/Agroal/JPA
- Tests de aislamiento de tenant actualizados para usar transacciones explícitas con `SET LOCAL`
- Test nuevo: verifica que `SET LOCAL search_path` se resetea tras commit (compatibilidad PgBouncer)

## [0.22.3] - 2026-04-10

### Agregado

- **Backpressure y monitoreo de profundidad de cola** (T-068): `QueueDepthHealthCheck` (`@Readiness`) marca instancia como DOWN si alguna cola RabbitMQ supera el umbral crítico
- `QueueDepthMetrics`: métricas Micrometer `key49.queue.depth{queue=sign|send|authorize|notify|dlq}` actualizadas cada 30 segundos vía API de management de RabbitMQ
- Variables de entorno `KEY49_QUEUE_DEPTH_CRITICAL` (defecto 5000) y `KEY49_QUEUE_DEPTH_WARNING` (defecto 1000)
- `DlqAlertRule.extractMessageCount()` ahora es `public` para reutilizarse desde otros paquetes
- 16 tests unitarios para health check y métricas de profundidad de cola

## [0.22.2] - 2026-04-10

### Agregado

- **Graceful shutdown con drenaje de consumers** (T-067): `GracefulShutdownObserver` observa `ShutdownEvent` y reporta mensajes en vuelo por consumer antes del apagado
- `InFlightTracker`: rastrea mensajes in-flight por consumer (`SignConsumer`, `SendConsumer`, `AuthorizeConsumer`, `NotifyConsumer`, `DlqConsumer`)
- Los 5 consumers ahora registran inicio/fin de procesamiento en `InFlightTracker` vía try-finally
- Sección "Despliegue sin pérdida de mensajes" en `DEPLOYMENT.md` con procedimiento paso a paso

### Verificado

- `quarkus.shutdown.timeout=30s` permite que consumers en vuelo terminen antes del shutdown
- RabbitMQ re-encola automáticamente mensajes no-acked al cerrar la conexión (`basic.nack` con requeue)

## [0.22.1] - 2026-04-10

### Agregado

- **Timeouts y Circuit Breaker para MinIO** (T-066): `ObjectStorageService` ahora configura timeouts en `MinioClient` vía `setTimeout(connect, write, read)`. Variables: `KEY49_STORAGE_CONNECT_TIMEOUT_S` (5s), `KEY49_STORAGE_WRITE_TIMEOUT_S` (30s), `KEY49_STORAGE_READ_TIMEOUT_S` (15s)
- `@CircuitBreaker` en `ObjectStorageService.store()` y `ObjectStorageService.retrieve()` con parámetros `requestVolumeThreshold=10, failureRatio=0.5, delay=30s, successThreshold=3`. Si MinIO cae, los consumers fallan rápido y van a retry sin bloquear threads
- `StorageExceptionMapper`: mapea `StorageException` y `CircuitBreakerOpenException` a HTTP 503 Service Unavailable con formato de error estándar
- `ObjectStorageServiceCircuitBreakerTest`: 2 tests de integración — apertura del circuito para `store()` y `retrieve()`
- `StorageExceptionMapperTest`: 5 tests unitarios para mapeo de excepciones
- 2 tests de configuración de timeouts en `ObjectStorageServiceTest`

## [0.22.0] - 2026-04-10

### Agregado

- **Circuit Breaker para SRI SOAP** (T-065): `@CircuitBreaker` y `@Timeout` en `SriReceptionClient` y `SriAuthorizationClient` con parámetros `requestVolumeThreshold=10, failureRatio=0.5, delay=30s, successThreshold=3`. Timeouts: recepción 3s, autorización 5s
- `SriEndpoints` refactorizado de clase estática a bean CDI `@ApplicationScoped` con URLs configurables vía `KEY49_SRI_URL_TEST_RECEPTION`, `KEY49_SRI_URL_TEST_AUTHORIZATION`, `KEY49_SRI_URL_PRODUCTION_RECEPTION`, `KEY49_SRI_URL_PRODUCTION_AUTHORIZATION`
- `SendConsumer` y `AuthorizeConsumer`: captura explícita de `CircuitBreakerOpenException` y `TimeoutException` — los documentos van a RETRY (no FAILED) cuando el circuit breaker está abierto o hay timeout de Fault Tolerance
- `SriReceptionHealthCheck` y `SriAuthorizationHealthCheck` migrados a inyección CDI de `SriEndpoints`
- `MockSriServerResource`: recurso de test con mock HTTP server para simular respuestas del SRI
- `SriReceptionCircuitBreakerTest`: 2 tests de integración — apertura del circuito tras 10 fallos, recuperación tras delay
- Métricas Fault Tolerance exportadas automáticamente a Prometheus: `ft.circuitbreaker.calls.total`, `ft.circuitbreaker.state.total`, `ft.circuitbreaker.opened.total`

### Corregido

- Bug crítico: `CircuitBreakerOpenException` y `TimeoutException` (MicroProfile FT) no eran capturadas por los consumers, causando transición incorrecta a FAILED en lugar de RETRY

## [0.21.2] - 2026-04-10

### Agregado

- **Caché de certificados .p12 en memoria** (T-064): `CertificateCacheService` con `ConcurrentHashMap` que cachea `PrivateKey + X509Certificate + chain` ya parseados por `tenant_id`. TTL configurable vía `KEY49_CERT_CACHE_TTL_MINUTES` (default 30 min), máximo de entradas vía `KEY49_CERT_CACHE_MAX_ENTRIES` (default 100)
- `XAdESBESSigner.sign(xml, CertificateData)`: overload que acepta datos de certificado ya parseados (cache-friendly)
- `XAdESBESSigner.CertificateData` y `loadCertificateData()` ahora son públicos para uso externo
- `SignConsumer` refactorizado: delega descifrado AES + parsing PKCS12 a `CertificateCacheService.getOrLoad()`, eliminando ~50ms por firma repetida
- Invalidación automática en `TenantAdminService.uploadCertificate()`: limpia caché de certificados + caché Redis de tenant
- Limpieza de datos sensibles: bytes descifrados del .p12 y contraseña se limpian de memoria tras el parsing
- `CertificateCacheServiceTest`: 8 tests de integración — cache miss/hit, múltiples tenants, invalidación, re-carga, firma consecutiva con cache
- Documentación en DEPLOYMENT.md: sección "Caché de Certificados .p12 en Memoria"

## [0.21.1] - 2026-04-10

### Agregado

- **Caché de metadatos de tenant en Redis** (T-063): `TenantCacheService` con cache Redis (hash `key49:tenant:{uuid}` + índice `key49:tenant:schema:{name}`) y TTL configurable vía `KEY49_TENANT_CACHE_TTL_SECONDS` (default 600s = 10 min). Excluye certificado binario del cache
- Consumers `SendConsumer`, `AuthorizeConsumer`, `NotifyConsumer` y `ConsumerErrorHandler` migrados de `TenantRepository.findBySchemaName()` a `TenantCacheService.findBySchemaName()`
- `MetricsService` migrado de `TenantRepository.findById()` a `TenantCacheService.findById()`
- Invalidación automática en `TenantAdminService.update()` y `uploadCertificate()`
- Fallback graceful a BD si Redis no está disponible
- `TenantCacheServiceTest`: 6 tests de integración — serialización, deserialización, invalidación, TTL, campos nullable, re-populate
- Documentación en DEPLOYMENT.md: sección "Caché de Metadatos de Tenant en Redis"

## [0.21.0] - 2026-04-10

### Agregado

- **Caché de API keys en Redis** (T-062): `ApiKeyCacheService` con caché Redis (hash `key49:apikey:{hash}`) y TTL configurable vía `KEY49_API_KEY_CACHE_TTL_SECONDS` (default 300s). Cache miss consulta BD y popula Redis. Fallback graceful a BD si Redis no está disponible
- `ApiKeyAuthFilter` refactorizado para usar `ApiKeyCacheService.lookup()` en lugar de SQL directo por request
- Invalidación automática en `ApiKeyManagementService.revoke()`: elimina la entrada de Redis al revocar una key
- `ApiKeyCacheServiceTest`: 6 tests de integración — cache miss + populate, cache hit, invalidación, key inexistente, TTL, re-populate post-invalidación
- Documentación en DEPLOYMENT.md: sección "Caché de API Keys en Redis" con security considerations y variable `KEY49_API_KEY_CACHE_TTL_SECONDS`

## [0.20.3] - 2026-04-10

### Agregado

- **Outbox Poller optimizado para alto throughput** (T-061): batch-size configurable vía `KEY49_OUTBOX_BATCH_SIZE` (default 50), `SELECT ... FOR UPDATE SKIP LOCKED` para concurrencia segura multi-instancia, métricas Micrometer (`key49.outbox.events.polled` counter, `key49.outbox.poll.duration` timer), polling adaptativo con flag `lastCycleHadEvents`
- `OutboxRepository.findUnpublishedForUpdate()`: nuevo método con native query y `FOR UPDATE SKIP LOCKED`
- `OutboxPollerConfigTest`: 5 tests verificando batch-size, poll-interval, métricas registradas e inyección del poller
- Documentación en DEPLOYMENT.md: sección Outbox Poller con métricas y recomendaciones de tuning

## [0.20.2] - 2026-04-10

### Agregado

- **Prefetch diferenciado para consumers RabbitMQ** (T-060): configuración `rabbitmq-prefetch` por canal — sign=10, send=5, authorize=5, notify=10, dlq=5. Valores parametrizados con variables de entorno (`KEY49_RABBITMQ_PREFETCH_SIGN`, `_SEND`, `_AUTHORIZE`, `_NOTIFY`, `_DLQ`). Documentación en DEPLOYMENT.md con tabla de justificación y recomendaciones de tuning
- `RabbitMqPrefetchConfigTest`: 7 tests verificando valores por defecto, relación entre prefetch de consumers SRI vs CPU-bound, y positividad de todos los valores

## [0.20.1] - 2026-04-10

### Agregado

- **Configuración de thread pool** (T-059): `quarkus.thread-pool.max-threads=50` parametrizado con `KEY49_THREAD_POOL_MAX`. Event loops de Vert.x en auto-configuración (2 × cores). Documentación en DEPLOYMENT.md con tabla de dimensionamiento y métricas a monitorear
- `ThreadPoolConfigTest`: 4 tests de integración — virtual threads habilitados, pool configurado, 20 requests HTTP concurrentes sin starvation, 20 accesos BD concurrentes sin bloqueo

### Corregido

- **BouncyCastle duplicado en pom.xml**: eliminada property `bouncycastle.version=1.80` y versiones explícitas de `bcprov-jdk18on`/`bcpkix-jdk18on`. Ahora gestionadas por el BOM de Quarkus 3.34 (1.83), resolviendo inconsistencia con `bcutil-jdk18on` transitivo

## [0.20.0] - 2026-04-10

### Agregado

- **Pool de conexiones PostgreSQL** (T-058): configuración completa de Agroal con `min-size=5`, `max-size=50`, `acquisition-timeout=5s`, `idle-removal-interval=2m`, `max-lifetime=30m`, `validation-query-sql=SELECT 1` y `new-connection-sql=SET application_name = 'key49'`. Todas las propiedades parametrizadas con variables de entorno (`KEY49_DB_POOL_MIN`, `KEY49_DB_POOL_MAX`, etc.)
- `DatasourcePoolHealthCheck`: health check de readiness que verifica conectividad al pool y reporta métricas Agroal (max_size, min_size, active_count, available_count, awaiting_count)
- `DatasourcePoolHealthCheckTest`: 5 tests de integración verificando health check UP, métricas del pool, configuración de tamaño, awaiting en idle y acquisition-timeout

## [0.19.1] - 2026-04-09

### Corregido

- **Portal: descarga de XML/RIDE** — los botones "XML Autorizado" y "RIDE (PDF)" en la vista de detalle apuntaban a endpoints de la API REST (`/v1/invoices/:id/xml`) que requieren `Authorization` header. Ahora apuntan a endpoints propios del portal (`/portal/documents/:id/xml`, `/portal/documents/:id/ride`) que usan autenticación por sesión/cookie
- **NotifyConsumer: email fuera de transacción JTA** — el envío de email se movió fuera de la transacción JTA para evitar rollback del estado NOTIFIED cuando el email tarda más de 60s. Se reemplazó `Mailer` bloqueante por `ReactiveMailer` con timeout configurable (`key49.email.send-timeout-seconds`, default 120s)
- **NotifyConsumer: I/O de RIDE, MinIO y webhook fuera de transacción** — generación de RIDE, almacenamiento en MinIO y despacho de webhook se extrajeron de la transacción JTA. La transacción ahora solo contiene lectura de BD, actualización de rutas y transición de estado, evitando rollbacks por `StorageException` o timeouts de red

### Agregado

- Endpoints `GET /portal/documents/:id/xml` y `GET /portal/documents/:id/ride` en `PortalResource` con autenticación por sesión
- 3 tests en `PortalEndToEndTest`: 404 cuando XML/RIDE no disponible, redirect a login sin sesión
- Propiedad `key49.email.send-timeout-seconds` para controlar el timeout del envío de email

## [0.19.0] - 2026-04-09

### Agregado

- **RideDataMapper** (T-037b): mapper que convierte `Document + Tenant + requestPayload` al record RIDE apropiado según el tipo de documento y genera el PDF invocando el generador correspondiente (factura, nota de crédito, nota de débito, retención, guía de remisión, liquidación de compra)
- **Integración RIDE en NotifyConsumer** (T-037b): paso 1 del flujo de notificación genera el RIDE (PDF) de forma no-bloqueante — fallo en la generación no impide la transición a NOTIFIED
- **Integración MinIO en NotifyConsumer** (T-037c): paso 2 almacena el XML autorizado (`DocumentArtifact.AUTHORIZED_XML`) y el RIDE (`DocumentArtifact.RIDE`) en MinIO, actualizando `doc.authorizedXmlPath` y `doc.ridePath`. Fallo de storage es no-bloqueante
- **Integración email en NotifyConsumer** (T-037d): paso 3 construye `EmailData` y envía email con RIDE PDF y XML autorizado adjuntos. Actualiza `doc.emailSentAt`, `doc.emailStatus` ("SENT"/"FAILED") y `doc.emailError`. Fallo de email es no-bloqueante
- `RideDataMapperTest`: 10 tests unitarios cubriendo los 6 tipos de documento, payloads vacíos/null, JSON inválido y tipo desconocido
- `NotifyConsumerTest`: 12 tests unitarios con mocks verificando flujo completo, fallos parciales no-bloqueantes (RIDE, storage, email), actualización de campos y casos borde

## [0.18.0] - 2026-04-09

### Agregado

- **Smart duplicate handling** (todos los servicios): documentos en estado REJECTED/FAILED se reciclan automáticamente al reenviar con los mismos datos de unicidad (tipo + establecimiento + punto + secuencial), retornando 202. Documentos en estado activo/completado retornan 409 con información del documento existente (id, status, accessKey, authorizationDate)
- `DuplicateDocumentException` + `DuplicateDocumentExceptionMapper`: excepción de negocio y mapper JAX-RS que produce 409 con `error.existingDocument`
- `DocumentStatus.isRetryableTerminal()`: distingue estados terminales reciclables (REJECTED, FAILED) de terminales absolutos (VOIDED)
- Transiciones `REJECTED → CREATED` y `FAILED → CREATED` en la máquina de estados
- Portal: columna "Documento" con nombre legible del tipo en dashboard.html
- Portal: sección de mensajes SRI detallados en detail.html
- Script `test-curls.sh` para pruebas manuales de los 6 tipos de documento electrónico
- Configuración `%test.key49.outbox.poll-interval=9999s`, `%test.key49.retry.poll-interval=9999s` y `%test.key49.master-key` para estabilizar tests

### Corregido

- **CreditNoteDataMapper** (T-053): reescrito con records `RawPayload`/`RawItem`/`RawTax` que coinciden con `CreateCreditNoteRequest`. Cálculo de `subtotalBeforeTax`, `taxableBase`, `amount` y `totalTaxes` agregados
- **PurchaseClearanceDataMapper** (T-054): reescritura completa con records intermedios. Corregido `taxCode` → `code`, campos derivados calculados
- **WaybillDataMapper** (T-055): corregido campo `rise` (null) en `PayloadCarrier`
- **DebitNoteDataMapper** (T-056): validado correcto, sin cambios requeridos
- **WithholdingDataMapper/WithholdingXmlBuilder** (T-057): validado correcto, corrección menor en builder
- **CreditNoteDataMapperTest**: JSON de test alineado con records actuales (eliminados `taxable_base`, `amount`)
- **PurchaseClearanceDataMapperTest**: JSON de test alineado (eliminados `subtotalBeforeTax`, `taxCode`, `totalTaxes`)
- **SignConsumerIntegrationTest**: uso de master key fija configurada en `%test` en vez de `System.setProperty` (no funciona tras arranque de Quarkus)
- **E2E tests**: estabilizados desactivando outbox/retry pollers en perfil test; tests de duplicados actualizados para aceptar 409 o 202
- `test-curls.sh`: tarifa retención código 312 corregida de 1.75% a 2.0% según catálogo SRI

## [0.17.0] - 2026-04-08

### Corregido

- Firma XAdES-BES para SRI (T-037e): `setDefaultNamespacePrefix("ds")` para canonicalización correcta, IDs numéricos aleatorios, solo certificado firmante en X509Data, Id en SignedInfo/Reference, `Element.setIdAttributeNS()` para resolución de URIs, descripción "contenido comprobante". Factura autorizada exitosamente por SRI en ambiente de pruebas
- InvoiceDataMapper (T-037f): reescrito con records `RawPayload`/`RawItem`/`RawTax`/`RawPayment` que coinciden con la estructura real del JSON de `CreateInvoiceRequest`. Cálculo de campos derivados (`subtotalBeforeTax`, `taxableBase`, `amount`, `totalTaxes`). Resuelve error [35] ARCHIVO NO CUMPLE ESTRUCTURA XML

## [0.16.13] - 2026-04-08

### Cambiado

- Extraída clase `XmlTestHelper` reutilizable para manipulación de XML en tests de validación XSD (T-052): centraliza `parseXml`, `serialize`, `removeElement`, `replaceElementValue`, `validateAgainstXsd`, `assertXsdFails` y `buildValidXml` (6 tipos de comprobante). Refactorizadas las 8 clases de test consumidoras eliminando ~1400 líneas de código duplicado

## [0.16.12] - 2026-04-08

### Agregado

- Tests negativos de `XsdValidator` para todos los tipos de documento (T-051): nested class `InvalidXmlAllTypes` con 24 tests parametrizados (6 tipos × 4 escenarios: XML malformado, XML vacío, elemento raíz incorrecto, nodo principal ausente)

## [0.16.11] - 2026-04-08

### Agregado

- Tests de validación de patterns XSD para restricciones regex del SRI (T-050): clase `XsdPatternValidationTest` con 132 tests parametrizados por tipo de comprobante (6 tipos × 8 campos de `infoTributaria`: RUC, establecimiento, punto de emisión, secuencial, clave de acceso, código de documento, ambiente, tipo de emisión)

## [0.16.10] - 2026-04-08

### Agregado

- Tests negativos de campos obligatorios faltantes en liquidación de compra XSD v1.1.0 (T-049): clase `PurchaseClearanceXsdMandatoryFieldsTest` con 26 tests parametrizados para `infoTributaria`, `infoLiquidacionCompra` y `detalles`

## [0.16.9] - 2026-04-08

### Agregado

- Tests negativos de campos obligatorios faltantes en guía de remisión XSD v1.1.0 (T-048): clase `WaybillXsdMandatoryFieldsTest` con 26 tests parametrizados para `infoTributaria`, `infoGuiaRemision`, `destinatario` y `detalle`

## [0.16.8] - 2026-04-08

### Agregado

- Tests negativos de campos obligatorios faltantes en retención XSD v2.0.0 (T-047): clase `WithholdingXsdMandatoryFieldsTest` con 34 tests parametrizados para `infoTributaria`, `infoCompRetencion`, `docsSustento` y `retencion`

## [0.16.7] - 2026-04-08

### Agregado

- Tests negativos de campos obligatorios faltantes en nota de débito XSD v1.0.0 (T-046): clase `DebitNoteXsdMandatoryFieldsTest` con 24 tests parametrizados para `infoTributaria`, `infoNotaDebito` y `motivos`

## [0.16.6] - 2026-04-08

### Agregado

- Tests negativos de campos obligatorios faltantes en nota de crédito XSD v1.1.0 (T-045): clase `CreditNoteXsdMandatoryFieldsTest` con 28 tests parametrizados para `infoTributaria`, `infoNotaCredito` y `detalles`

## [0.16.5] - 2026-04-08

### Agregado

- Tests negativos de campos obligatorios faltantes en factura XSD v2.1.0 (T-044): clase `InvoiceXsdMandatoryFieldsTest` con 26 tests parametrizados que verifican que el XSD rechaza el XML cuando falta un campo obligatorio en `infoTributaria`, `infoFactura` o `detalles`

### Corregido

- Método duplicado `paymentsIncluded()` en `WithholdingXmlBuilderTest.Pagos` renombrado a `paymentsIncludedInMinimal()`

## [0.16.4] - 2026-04-08

### Agregado

- Tests de validación XSD para `WaybillXmlBuilder` (T-043): guía de remisión simple, múltiples destinatarios y mínima contra `GuiaRemision_V1.1.0.xsd`

## [0.16.3] - 2026-04-08

### Agregado

- Tests de validación XSD para `WithholdingXmlBuilder` (T-042): retención simple, múltiples docs sustento y mínima contra `ComprobanteRetencion_V2.0.0.xsd`

### Corregido

- `WithholdingDataFixtures`: formato de `numDocSustento` corregido a 15 dígitos sin guiones (patrón XSD `[0-9]{15}`)
- `WithholdingDataFixtures`: `minimalSupportingDocument()` ahora incluye pago obligatorio (requerido por XSD)

## [0.16.2] - 2026-04-08

### Agregado

- Tests de validación XSD para `DebitNoteXmlBuilder` (T-041): nota de débito simple, múltiples motivos y mínima contra `NotaDebito_V1.0.0.xsd`

## [0.16.1] - 2026-04-08

### Agregado

- Tests de validación XSD para `CreditNoteXmlBuilder` (T-040): nota de crédito simple, multi-ítem y mínima contra `NotaCredito_V1.1.0.xsd`

## [0.16.0] - 2026-04-08

### Cambiado

- **Refactorización mayor**: consolidación de 10 módulos Maven (key49-api, key49-core, key49-xml, key49-signer, key49-sri, key49-queue, key49-ride, key49-notify, key49-storage, key49-admin) en un solo módulo raíz
  - Todo el código fuente migrado a `src/main/java/` y `src/test/java/` bajo el paquete `auracore.key49.*`
  - Eliminados los 10 subdirectorios de módulos y sus POMs individuales
  - POM raíz convertido de parent multi-módulo a proyecto único con todas las dependencias
- **Migración de Hibernate Reactive a Hibernate ORM clásico (imperativo)**
  - Reemplazado `quarkus-hibernate-reactive-panache` + `quarkus-reactive-pg-client` por `quarkus-hibernate-orm-panache` + `quarkus-jdbc-postgresql`
  - Eliminadas todas las cadenas `Uni<T>` / `Uni.createFrom()` / `.chain()` / `.onItem()` — ahora código imperativo directo
  - `TenantConnectionManager`: `withTenantSession()` y `withTenantTransaction()` ahora usan `EntityManager` + `@Transactional` con `SET search_path` vía native query
  - Consumers RabbitMQ mantienen `@Blocking` (virtual threads)
  - Repositorios Panache ahora extienden `PanacheRepositoryBase` imperativo
- Campos JSONB en entidades: migrados de `@Type(JsonBinaryType.class)` a `@JdbcTypeCode(SqlTypes.JSON)`

### Agregado

- `quarkus-junit5-mockito` como dependencia de test para soporte de `@InjectMock`
- 7 nuevos tests de integración para el pipeline async (35 test methods):
  - `SignConsumerIntegrationTest` — firma XAdES-BES, clave acceso, outbox
  - `SendConsumerIntegrationTest` — SOAP recepción: éxito, negocio, infra, reintentos
  - `AuthorizeConsumerIntegrationTest` — SOAP autorización: éxito, negocio, infra, reintentos
  - `NotifyConsumerIntegrationTest` — webhook dispatch, transición NOTIFIED
  - `DlqConsumerIntegrationTest` — DLQ: RETRY→FAILED, estados terminales
  - `ConsumerErrorHandlerIntegrationTest` — persistencia de errores, transición FAILED
  - `OutboxPollerIntegrationTest` — polling, publicación, marking published
- `TestSchemaHelper` — helper compartido con DDL para tests de integración de consumers
- Tareas T-040 a T-052 en TASKS.md — Fase 5: cobertura de tests XML/XSD

### Corregido

- Todas las entidades, repositorios, servicios, recursos, filtros y consumers convertidos de reactive a imperativo
- 1376 tests pasan (0 fallos, 0 errores) tras la migración completa

## [0.15.1] - 2026-04-08

### Corregido

- Jandex plugin faltante en key49-queue y key49-sri — CDI no descubría beans de estos módulos
- `@WithSession` faltante en `OutboxPoller`, `OutboxCleanup`, `RetryPoller` — Panache requiere sesión fuera de JAX-RS
- `quarkus.index-dependency` para key49-queue y key49-notify — SmallRye Messaging no detectaba `@Incoming`/`@Outgoing`
- `Document.lastErrorMessage` — `columnDefinition = "text"` para coincidir con schema SQL (era varchar 255)
- `DocumentRepository.findRetryReady()` — reemplazar `now()` HQL por parámetro `Instant.now()` (incompatibilidad de tipos)
- Consumers RabbitMQ: aceptar `JsonObject` en lugar de `DocumentEvent` — SmallRye RabbitMQ no auto-deserializa POJOs
- `DocumentEvent.fromJson()` — usar snake_case (`document_id`, `tenant_schema_name`) por config global `SNAKE_CASE` de Jackson
- `@WithSession` en los 5 consumers de RabbitMQ (Sign, Send, Authorize, Notify, DLQ)
- `InvoiceXmlBuilder.appendDecimalElement()` — null-safe para `BigDecimal` opcionales (discount)

### Agregado

- `ConsumerErrorHandler` — servicio que persiste errores inesperados de consumers en BD (`last_error_message`, transición a FAILED)
- Los 5 consumers ahora registran errores en BD en lugar de solo loguearlos

## [0.15.0] - 2026-04-07

### Agregado

- Alertas operativas con 5 reglas y notificación email/webhook (T-037)
  - `AlertResult`, `AlertState`, `AlertRule` — modelo de alertas inmutable
  - `AlertStateRepository` — persistencia de estado de alertas en Redis (HSET/HGETALL, TTL 7 días)
  - `AlertNotifier` — notificaciones por email (ReactiveMailer) y webhook (HMAC-SHA256)
  - `SriHealthAlertRule` — alerta cuando SRI no responde > 5 minutos (reutiliza health checks)
  - `DlqAlertRule` — alerta cuando DLQ tiene mensajes (RabbitMQ Management API)
  - `CertificateExpiryAlertRule` — alerta cuando certificados vencen en < 30 días
  - `ErrorRateAlertRule` — alerta cuando tasa de error > 5% (Micrometer counters)
  - `QueueDepthAlertRule` — alerta cuando colas de procesamiento > 1000 mensajes
  - `AlertEvaluator` — orquestador con evaluación cada 60s (infra) y 6h (certificados)
  - Transiciones de estado OK→FIRING→RESOLVED con reminders cada 4 horas
  - 23 tests unitarios para modelo, reglas y evaluador
  - 14 propiedades de configuración con valores por defecto sensatos

## [0.14.0] - 2026-04-07

### Agregado

- Guía para desarrolladores (T-036)
  - `docs/DEVELOPER-GUIDE.md` — documentación completa para integración de clientes
  - Quickstart en 4 pasos con verificación de conexión y primera factura
  - Referencia de campos para los 6 tipos de documento: Factura, Nota de Crédito, Nota de Débito, Guía de Remisión, Comprobante de Retención, Liquidación de Compra
  - Ejemplos curl para cada tipo de documento
  - Ejemplos de integración en Python, Node.js y Java
  - Catálogo de errores con códigos, descripciones y acciones
  - Secciones de idempotencia, rate limiting, webhooks, anulación, descarga XML/RIDE

## [0.13.0] - 2026-04-07

### Agregado

- Tests end-to-end para todos los tipos de documento (T-035)
  - `CreditNoteEndToEndTest` — 25 tests E2E para notas de crédito
  - `DebitNoteEndToEndTest` — 25 tests E2E para notas de débito
  - `WaybillEndToEndTest` — 24 tests E2E para guías de remisión
  - `WithholdingEndToEndTest` — 24 tests E2E para comprobantes de retención
  - `PurchaseClearanceEndToEndTest` — 25 tests E2E para liquidaciones de compra
  - Cada test cubre: creación, idempotencia, consulta por ID, listado con filtros, duplicados, validaciones, XML/RIDE no disponible, anulación, paginación, resend-email y outbox

### Corregido

- `WaybillService` y `WithholdingService` no asignaban `createdAt`/`updatedAt` al persistir documentos
- `WaybillService` y `WithholdingService` creaban `OutboxEvent` antes de `session.persist(doc)`, causando `aggregate_id` nulo
- Rate limit en tests: aumentado `rate_limit_rpm` a 10000 en todos los tests E2E para evitar 429 por bucket compartido

## [0.12.0] - 2026-04-07

### Agregado

- RIDE templates para todos los tipos de documento (T-034)
  - `PurchaseClearanceRideData`, `PurchaseClearanceRideGenerator` — generación RIDE (PDF) para liquidación de compra con datos de proveedor, ítems, impuestos, pagos, totales, QR y marca de agua
  - 8 tests unitarios para PurchaseClearanceRideGenerator
  - Los 6 tipos de documento ahora tienen RIDE completo: Factura, Nota de Crédito, Nota de Débito, Guía de Remisión, Comprobante de Retención, Liquidación de Compra

## [0.11.0] - 2026-04-07

### Agregado

- Liquidación de Compra — tipo 03, XSD v1.1.0 (T-033)
  - `PurchaseClearanceData`, `PurchaseClearanceXmlBuilder` — generación XML con datos de proveedor, ítems, impuestos, pagos
  - `CreatePurchaseClearanceRequest`, `PurchaseClearanceResponse` — DTOs de API REST
  - `PurchaseClearanceService` — validación de proveedor (tipos ID 04-08), ítems con impuestos, pagos, emisión mismo día
  - `PurchaseClearanceResource` — endpoints REST: POST/GET `/v1/purchase-clearances`, XML, RIDE, void, resend-email
  - `PurchaseClearanceDataMapper` — mapeo Document→PurchaseClearanceData para firma
  - `SignConsumer` actualizado con caso PURCHASE_CLEARANCE
  - 62 tests unitarios (XmlBuilder, Service, DataMapper)

## [0.10.0] - 2026-04-06

### Agregado

- Guía de Remisión — tipo 06, XSD v1.1.0 (T-032)
  - `WaybillData`, `WaybillXmlBuilder` — generación XML con destinatarios, ítems, datos de transportista
  - `CreateWaybillRequest`, `WaybillResponse` — DTOs de API REST
  - `WaybillService` — validación de transportista (tipos ID 04-08), fechas de transporte, placa, destinatarios con ítems
  - `WaybillResource` — endpoints REST: POST/GET `/v1/waybills`, XML, RIDE, void, resend-email
  - `WaybillDataMapper` — mapeo Document→WaybillData para firma
  - `WaybillRideData`, `WaybillRideGenerator` — generación RIDE PDF con secciones por destinatario
  - `SignConsumer` actualizado con caso WAYBILL
  - 52 tests unitarios (XmlBuilder, DataMapper, RideGenerator)

## [0.9.0] - 2026-04-06

### Agregado

- Comprobante de Retención ATS — tipo 07, XSD v2.0.0 (T-031)
  - `WithholdingData`, `WithholdingXmlBuilder` — generación XML con soporte completo de `docsSustento` (impuestos, retenciones, pagos)
  - `CreateWithholdingRequest`, `WithholdingResponse` — DTOs de API REST
  - `WithholdingService` — validación de sujeto retenido, periodo fiscal (MM/yyyy), documentos de sustento, códigos de retención (1=Renta, 2=IVA, 6=ISD)
  - `WithholdingResource` — endpoints REST: POST/GET `/v1/withholdings`, XML, RIDE, void, resend-email
  - `WithholdingDataMapper` — mapeo Document→WithholdingData para firma
  - `WithholdingRideData`, `WithholdingRideGenerator` — generación RIDE PDF con tabla de retenciones
  - `SignConsumer` actualizado con caso WITHHOLDING
  - 46 tests unitarios (XmlBuilder, DataMapper, RideGenerator)

## [0.8.0] - 2026-04-06

### Agregado

- Nota de Débito — tipo 05, XSD v1.0.0 (T-030)
  - `DebitNoteData`: record con estructura de datos para generación XML de nota de débito
  - `DebitNoteXmlBuilder`: genera `<notaDebito>` conforme a XSD SRI v1.0.0
  - `CreateDebitNoteRequest` / `DebitNoteResponse`: DTOs de API REST
  - `DebitNoteService`: lógica de negocio (crear, anular, listar, reenviar email)
  - `DebitNoteResource`: endpoints REST en `/v1/debit-notes` (CRUD + xml + ride + void + resend)
  - `DebitNoteDataMapper`: mapeo Document + Tenant → DebitNoteData para firma en cola
  - `SignConsumer`: soporte de nota de débito en despachador XML por tipo de documento
  - `DebitNoteRideData` / `DebitNoteRideGenerator`: generación RIDE (PDF) de notas de débito
  - Sección `<motivos>` con razón y valor (sin tabla de detalles por ítem)
  - Impuestos a nivel de documento con campo `tarifa` requerido
  - Pagos opcionales en `<infoNotaDebito>`
  - Tests: DebitNoteXmlBuilderTest, DebitNoteServiceTest, DebitNoteRideGeneratorTest, DebitNoteDataMapperTest
- Nota de Crédito — tipo 04, XSD v1.1.0 (T-029)
  - `CreditNoteData`: record con estructura de datos para generación XML de nota de crédito
  - `CreditNoteXmlBuilder`: genera `<notaCredito>` conforme a XSD SRI v1.1.0
  - `CreateCreditNoteRequest` / `CreditNoteResponse`: DTOs de API REST
  - `CreditNoteService`: lógica de negocio (crear, anular, listar, reenviar email)
  - `CreditNoteResource`: endpoints REST en `/v1/credit-notes` (CRUD + xml + ride + void + resend)
  - `CreditNoteDataMapper`: mapeo Document + Tenant → CreditNoteData para firma en cola
  - `SignConsumer`: despachador XML por tipo de documento (factura / nota de crédito)
  - `CreditNoteRideData` / `CreditNoteRideGenerator`: generación RIDE (PDF) de notas de crédito
  - Campos modificados: modifiedDocumentCode, modifiedDocumentNumber, modifiedDocumentDate, reason
  - Tests: CreditNoteXmlBuilderTest, CreditNoteServiceTest, CreditNoteRideGeneratorTest, CreditNoteDataMapperTest
- Configuración de producción (T-028)
  - `SecurityHeadersFilter`: headers de seguridad OWASP en todas las respuestas JAX-RS
    - X-Frame-Options: DENY, X-Content-Type-Options: nosniff, Referrer-Policy, Permissions-Policy, CSP
  - CORS por perfil: dev/test permisivo (`/.*/`), producción restringido (orígenes, métodos, headers)
  - HSTS para producción: `Strict-Transport-Security: max-age=31536000; includeSubDomains`
  - Graceful shutdown: `quarkus.shutdown.timeout=30s`
  - Dockerfile multi-stage (JVM): build con Maven + runtime con Eclipse Temurin 25 JRE Alpine
  - Usuario no-root (`key49`) en contenedor
  - Eliminación de `quarkus.http.cors=true` deprecado (Quarkus 3.x auto-detecta por `cors.origins`)
  - 6 tests nuevos (896 total proyecto, 0 failures)

## [0.7.0] - 2026-04-06

### Agregado

- Portal web de consulta para tenants (T-028a)
  - Server-side rendering con Qute + Pico CSS v2 + HTMX v2.0.4
  - Autenticación por API key con sesiones Redis (cookie HttpOnly, TTL 30min)
  - PortalAuthFilter (priority 15) valida sesión en todas las rutas /portal/\*
  - Pantalla login: formulario con API key, mensajes de error
  - Pantalla dashboard: tabla de documentos con filtros (estado, fechas, búsqueda) + paginación
  - Pantalla detalle: datos del documento, receptor, totales, timeline de procesamiento
  - Polling automático de estado con HTMX (hx-trigger="every 5s") para documentos en proceso
  - Endpoint parcial GET /portal/documents/{id}/status para actualizaciones HTMX
  - Portal solo lectura — no permite crear ni modificar documentos
  - 10 tests E2E
- Gestión de tenants para administración (T-021)
  - `CertificateMetadataExtractor`: extracción de metadata (subject, serial, expiración, issuer) de certificados .p12
  - `TenantAdminService`: CRUD de tenants en esquema público con validación de RUC y unicidad de schema_name
  - REST API `/v1/admin/tenants`: crear, listar (paginación + filtro por status), consultar, actualizar
  - Upload de certificado .p12 (`POST /v1/admin/tenants/:id/certificate`): validación, extracción de metadata, cifrado AES-256-GCM
  - Consulta de estado de certificado (`GET /v1/admin/tenants/:id/certificate/status`): subject, serial, expiración, días restantes
  - DTOs: `CreateTenantRequest`, `UpdateTenantRequest`, `TenantResponse` (con `CertificateSummary`), `CertificateStatusResponse`
  - `TenantExceptionMapper` para errores de negocio de tenants
  - 50 tests nuevos (768 total proyecto, 0 failures)
- Endpoints de perfil de tenant autenticado (T-022)
  - `TenantProfileResource`: endpoints en `/v1/tenant` para self-service del tenant
  - `GET /v1/tenant/profile`: obtener datos del tenant autenticado vía API key
  - `PUT /v1/tenant/profile`: actualizar datos propios (razón social, dirección, webhook, email)
  - `POST /v1/tenant/certificate`: subir certificado .p12 con validación y cifrado
  - `GET /v1/tenant/certificate/status`: verificar vigencia del certificado
  - `UpdateProfileRequest`: DTO restringido sin campos administrativos (status, rateLimitRpm)
  - Integración con `TenantContext` para resolver tenant desde API key
  - 16 tests nuevos (784 total proyecto, 0 failures)
- Gestión de API keys para tenants (T-023)
  - `ApiKeyManagementService`: CRUD de API keys (creación, listado, consulta, revocación)
  - Validación de datos: nombre requerido (max 100 chars), environment (test/production)
  - `POST /v1/tenant/api-keys`: crear nueva API key (devuelve rawKey solo una vez)
  - `GET /v1/tenant/api-keys`: listar API keys del tenant autenticado
  - `GET /v1/tenant/api-keys/:id`: consultar API key por ID con verificación de ownership
  - `DELETE /v1/tenant/api-keys/:id`: revocar API key (409 si ya revocada)
  - DTOs: `CreateApiKeyRequest`, `ApiKeyResponse` (fromEntity/fromCreated con rawKey condicional)
  - `ApiKeyExceptionMapper`: mapeo de errores a respuestas JSON con code/message
  - `@JsonInclude(NON_NULL)` para omitir rawKey en respuestas de listado/consulta
  - 34 tests nuevos (818 total proyecto, 0 failures)
- Dashboard de métricas para tenant (T-025)
  - `MetricsService`: consulta de documentos agrupados por estado con HQL en esquema tenant
  - `GET /v1/metrics/summary`: resumen de hoy, mes actual, certificado y última factura
  - `MetricsSummaryResponse`: DTO con `PeriodSnapshot` (total, authorized, rejected, pending, failed)
  - Clasificación de estados: AUTHORIZED+NOTIFIED+VOIDED → authorized; REJECTED → rejected; FAILED → failed; resto → pending
  - Días restantes de certificado calculados desde `certificate_expiration` del tenant
  - `lastInvoiceAt`: fecha de última autorización (`MAX(authorization_date)`)
  - Queries secuenciales para compatibilidad con Hibernate Reactive (una sesión, sin paralelismo)
  - 20 tests nuevos (838 total proyecto, 0 failures)
- Rate limiting con Redis (T-026)
  - `RateLimiter`: sliding window con Redis sorted sets y Lua script atómico (ZREMRANGEBYSCORE + ZADD + ZCARD + PEXPIRE)
  - `RateLimitFilter`: `@ServerRequestFilter(priority=20)` que aplica rate limit después de autenticación
  - `@ServerResponseFilter` para inyectar headers `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Reset`
  - Respuesta 429 con `Retry-After` y error code `RATE_LIMIT_EXCEEDED` cuando se excede el límite
  - Configuración por tenant vía campo `rate_limit_rpm` en tabla `tenants` (default 100 RPM)
  - Clave Redis: `ratelimit:{api_key_prefix}`, ventana deslizante de 60 segundos
  - Modo permisivo si Redis no disponible (permite request, log warning)
  - `TenantContext` extendido con `rateLimitRpm` y `apiKeyPrefix`
  - `ApiKeyAuthFilter` actualizado: priority=10, consulta `rate_limit_rpm`, pobla TenantContext
  - 16 tests nuevos (168 total proyecto, 0 failures)
- Endpoint XML Raw para documentos pre-armados (T-028b)
  - `POST /v1/documents/raw`: recibe XML completo con `Content-Type: application/xml`
  - Header `X-Document-Type` obligatorio para indicar tipo de comprobante (01-07)
  - Validación XSD dinámica según tipo de documento
  - Validación `<codDoc>` en XML coincide con header `X-Document-Type`
  - Extracción de metadatos: receptor (varía por tipo), totales, serie, email de infoAdicional
  - Clave de acceso siempre generada por Key49, reemplaza cualquier `<claveAcceso>` del XML
  - RUC extraído del XML (`<ruc>` en `<infoTributaria>`)
  - Prevención XXE: deshabilitación de DOCTYPE y entidades externas
  - Documento persiste con `request_origin = 'XML_RAW'` y `original_xml` almacena XML final
  - `GET /v1/documents/raw/:id`: consultar estado de documento
  - `RawDocumentResponse`: DTO con campo `origin` para diferenciar de documentos JSON
  - Idempotencia con `X-Idempotency-Key`, unicidad por serie, duplicados (409)
  - Continúa pipeline normal: firmar → enviar → autorizar → notificar
  - Errores: MISSING_DOCUMENT_TYPE, INVALID_XML_STRUCTURE, DOCUMENT_TYPE_MISMATCH, XSD_VALIDATION_FAILED
  - 10 tests E2E nuevos (186 total proyecto, 0 failures)
- Health checks y observabilidad (T-027)
  - `MinioHealthCheck` (@Readiness): verifica accesibilidad del bucket en MinIO
  - `SriReceptionHealthCheck` (@Liveness): HTTP HEAD al WSDL de Recepción del SRI
  - `SriAuthorizationHealthCheck` (@Liveness): HTTP HEAD al WSDL de Autorización del SRI
  - `CertificateExpirationHealthCheck` (@Readiness): detecta certificados que vencen en < 30 días
  - `CertificateExpirationNotifier`: job diario (08:00 ECT) que envía email y webhook `certificate.expiring`
  - `TracingFilter`: genera `X-Request-Id` (req\_{uuid}) y `X-Trace-Id` (OpenTelemetry) en todas las respuestas
  - OpenTelemetry configurado: tracing automático HTTP, JDBC, RabbitMQ
  - Logs con traceId/spanId en formato de consola (desarrollo)
  - Producción: exportar a Grafana Tempo vía OTLP (`KEY49_OTEL_TRACES_EXPORTER=otlp`)
  - Jandex indexing para key49-admin (descubrimiento de beans CDI)
  - 15 tests nuevos (176 total proyecto, 0 failures)

## [0.6.0] - 2026-04-05

### Agregado

- Generador de RIDE (PDF) para factura electrónica (T-015)
  - `InvoiceRideGenerator`: generación programática con OpenPDF 2.0.3
  - Secciones: encabezado emisor, datos receptor, tabla de ítems, impuestos, totales, pagos, info adicional
  - `QrCodeGenerator`: código QR con clave de acceso (ZXing 3.5.3)
  - Logo del emisor opcional (PNG/JPEG)
  - Marca de agua "SIN AUTORIZACIÓN" para documentos no autorizados
  - `RideData`: record con datos de presentación para el RIDE
  - `RideGenerationException`: excepción específica del módulo
  - 31 tests nuevos (562 total proyecto, 0 failures)
- Almacenamiento de artefactos en MinIO/S3 (T-016)
  - `ObjectStorageService`: almacenamiento y descarga con MinIO Java SDK 8.5.17
  - `StoragePath`: construcción de rutas `{tenant}/{year}/{month}/{docType}/{accessKey}/{filename}`
  - `DocumentArtifact`: enum con 4 tipos (unsigned.xml, signed.xml, authorized.xml, ride.pdf)
  - `StorageException`: excepción específica del módulo
  - Configuración: endpoint, access-key, secret-key, bucket, region con env vars
  - 31 tests nuevos (593 total proyecto, 0 failures)
- Servicio de email para entrega de comprobantes (T-017)
  - `EmailService`: envío reactivo con Quarkus Mailer + Qute template
  - `EmailData`: record con datos de emisor, receptor, adjuntos y parseEmails()
  - Template HTML responsive para email de entrega (document-delivery.html)
  - Soporte múltiples destinatarios separados por `;` (primer email TO, resto CC)
  - Adjuntos opcionales: RIDE (PDF) y XML autorizado
  - Configuración SMTP con env vars, flag `key49.email.enabled` para desactivar
  - 23 tests nuevos (616 total proyecto, 0 failures)
- Endpoints REST de Factura (T-018)
  - POST /v1/invoices — crear factura con validación completa y cola de procesamiento
  - GET /v1/invoices/:id — consultar factura con detalle completo
  - GET /v1/invoices — listar con filtros (status, fechas, recipient_id, access_key, document_type), paginación y ordenamiento
  - GET /v1/invoices/:id/xml — descargar XML desde MinIO
  - GET /v1/invoices/:id/ride — descargar RIDE (PDF) desde MinIO
  - POST /v1/invoices/:id/resend-email — reenviar email vía outbox
  - POST /v1/invoices/:id/void — anulación local (valida estado, plazo día 7, consumidor final)
  - DTOs: CreateInvoiceRequest, InvoiceResponse (summary/detail), ApiResponse, PagedResponse, VoidRequest
  - BusinessException con detalle de campos y BusinessExceptionMapper
  - InvoiceService: validación de frontera, cálculo de totales, idempotencia, unicidad
  - Jackson configurado: SNAKE_CASE, sin timestamps para fechas, CORS habilitado
  - Jandex indexing para key49-storage (descubrimiento de beans CDI)
  - 44 tests nuevos (660 total proyecto, 0 failures)
- Webhooks con firma HMAC-SHA256 (T-019)
  - `WebhookDispatcher`: envío HTTP POST con firma HMAC-SHA256 en header `X-Key49-Signature`
  - `WebhookPayload`: record con 12 campos del evento (documentId, accessKey, status, etc.)
  - `WebhookDelivery`: entidad JPA para registro de entregas en `webhook_deliveries`
  - `WebhookDeliveryRepository`: consultas de reintentos pendientes y por documento
  - Reintentos con backoff: 10s, 60s, 300s (3 intentos máximo)
  - Headers: `X-Key49-Signature` (sha256=hex), `X-Key49-Event`, `X-Key49-Delivery`
  - `NotifyConsumer` integrado: despacha webhook al tenant tras autorización
  - Dependencia `quarkus-jackson` en key49-notify para serialización JSON
  - Jandex indexing para key49-notify (descubrimiento de beans CDI)
  - Configuración: connect-timeout-ms, read-timeout-ms, enabled (flag on/off)
  - 33 tests nuevos (693 total proyecto, 0 failures)
- Test end-to-end de factura electrónica (T-020)
  - `InvoiceEndToEndTest`: 25 tests ordenados ejercitando el flujo completo vía REST API
  - Creación de factura (202), idempotencia, consulta por ID, listado con filtros
  - Filtros: status, rango de fechas, recipient_id
  - Documento duplicado (409), validaciones de request (400): establishment, recipient, items, fecha, pago
  - XML y RIDE no disponibles para documento recién creado (404)
  - Anulación: rechazo en CREATED (409), éxito en AUTHORIZED (200), sin razón (400)
  - Autenticación requerida (401), paginación, rechazo resend-email en CREATED (409)
  - Verificación de eventos outbox (`doc.sign`) y cálculo correcto de totales
  - Fix: `InvoiceResource.downloadXml/downloadRide` convertidos a `Uni<Response>` (corrige error Vert.x EventLoop)
  - Fix: `InvoiceResource.create` cambiado de `io.vertx.mutiny.core.http.HttpServerRequest` a `io.vertx.core.http.HttpServerRequest`
  - 25 tests nuevos (718 total proyecto, 0 failures)

## [0.5.0] - 2026-04-05

### Agregado

- Cliente SOAP de Recepción del SRI (T-011)
  - `SriReceptionClient`: envío de XML firmado (Base64) a `validarComprobante`
  - Circuit breaker (5 fallos, 30s delay) y timeout (8s) con MicroProfile FT
  - `SriReceptionResponseParser`: parser SOAP (RECIBIDA/DEVUELTA)
  - Modelos: `ReceptionStatus`, `SriMessage`, `SriReceptionResponse`
  - `SriEndpoints`: URLs por ambiente (TEST/PRODUCTION)
  - HttpClient nativo con connect timeout 3s, read timeout 5s
  - 40 tests unitarios
- Cliente SOAP de Autorización del SRI (T-012)
  - `SriAuthorizationClient`: consulta por clave de acceso (49 dígitos) a `autorizacionComprobante`
  - Circuit breaker (5 fallos, 30s delay) y timeout (8s) con MicroProfile FT
  - `SriAuthorizationResponseParser`: parser SOAP (AUTORIZADO/NO AUTORIZADO)
  - Extracción de XML autorizado, número y fecha de autorización
  - Modelos: `AuthorizationStatus`, `SriAuthorizationResponse`
  - Validación de longitud de clave de acceso en frontera
  - 40 tests unitarios (total 80 tests SRI)
- Pipeline de procesamiento en colas (T-013)
  - `SignConsumer`: genera XML + clave de acceso + firma XAdES-BES (CREATED → SIGNED)
  - `SendConsumer`: envío SOAP Recepción SRI (SIGNED → SENT → RECEIVED | REJECTED | RETRY)
  - `AuthorizeConsumer`: consulta SOAP Autorización SRI (RECEIVED → AUTHORIZED | REJECTED | RETRY)
  - `NotifyConsumer`: stub transición (AUTHORIZED → NOTIFIED), pendiente T-015/T-016/T-017
  - `DlqConsumer`: handler terminal Dead Letter Queue (→ FAILED)
  - Outbox pattern: `OutboxEvent` entity, `OutboxRepository`, `OutboxPoller` (500ms), `OutboxCleanup` (cron 02:00 ECT), `OutboxEventRouter`
  - `InvoiceDataMapper`: mapeo Document + Tenant + requestPayload JSON → InvoiceData
  - `DocumentEvent.fromOutbox()` factory method
  - `TenantRepository.findAllActive()` para iteración multi-tenant del outbox poller
  - Máquina de estados enforced con `canTransitionTo()` en cada consumer
  - 38 tests nuevos en key49-queue (508 total proyecto, 0 failures)
- Lógica de reintentos con backoff exponencial (T-014)
  - `RetryDelayCalculator`: delays ×3 (5s, 15s, 45s, 135s, 405s)
  - `RetryPoller`: job @Scheduled(5s) que re-encola docs RETRY con `nextRetryAt` vencido
  - Determinación de tipo de reintento por `sriSubmissionDate` (doc.send o doc.authorize)
  - `SendConsumer`/`AuthorizeConsumer`: verificación de agotamiento de reintentos → FAILED
  - Cálculo de `nextRetryAt` con backoff exponencial en cada consumer
  - Transición RETRY → AUTHORIZED agregada al state machine
  - Configuración `key49.retry.poll-interval` en application.properties
  - 22 tests nuevos (531 total proyecto, 0 failures)

## [0.4.0] - 2026-04-05

### Agregado

- Generador de clave de acceso de 49 dígitos (T-006)
  - Algoritmo módulo 11 para dígito verificador
  - Validación de `issue_date` == fecha actual (zona Ecuador)
  - Validación de formatos: establishment (3 díg), issue_point (3 díg), sequence_number (9 díg)
  - 62 tests unitarios
- XML Builder de Factura conforme a XSD v2.1.0 (T-007)
  - Mapeo DTO API → estructura XML SRI (infoTributaria, infoFactura, detalles, pagos)
  - XSDs del SRI incluidos en resources
  - 38 tests unitarios
- Validador XSD dinámico por tipo de documento (T-008)
  - Carga dinámica de XSD por `DocumentType`
  - Captura y mapeo de errores a mensajes legibles
  - Cache concurrente de schemas compilados
  - 27 tests unitarios
- Firma digital XAdES-BES para comprobantes electrónicos (T-009)
  - Firma enveloped XML-DSig con Apache Santuario 4.0.4
  - RSA-SHA1, C14N inclusive, esquema XAdES-BES 1.3.2
  - Carga de certificado .p12 con BouncyCastle 1.80
  - Certificado de pruebas auto-generado
  - 25 tests unitarios
- Cifrado/descifrado AES-256-GCM de certificados (T-010)
  - `CertificateEncryptor`: encrypt/decrypt de bytes y passwords
  - IV aleatorio de 12 bytes por operación, tag de autenticación 128 bits
  - Utilidades: `generateMasterKey`, `decodeMasterKey` (Base64 desde env var)
  - Test integración round-trip: cifrar → descifrar → firmar
  - 28 tests unitarios

## [0.3.0] - 2026-04-05

### Agregado

- Configuración de RabbitMQ con SmallRye Reactive Messaging (T-004)
  - Exchange `key49.documents` (topic) con colas: sign, send, authorize, notify
  - Exchange `key49.dlq` (fanout) con cola de dead letter
  - Record `DocumentEvent` como payload de mensajes
  - `DocumentEventProducer` con 4 canales de salida
  - 5 consumers skeleton: Sign, Send, Authorize, Notify, DLQ
  - 5 tests unitarios
- Autenticación por API Key con filtro reactivo (T-005)
  - `ApiKeyService`: generación de claves (fec*test*/fec*live*), SHA-256, validación
  - `ApiKeyAuthFilter`: @ServerRequestFilter con PgPool directo (JOIN api_keys+tenants)
  - Paths públicos excluidos: /q/, /portal/login, /openapi, /swagger-ui
  - Actualización asíncrona de `last_used_at` (fire-and-forget)
  - 15 tests unitarios + 5 tests de integración
- Validaciones de formato en frontera SRI (T-005a)
  - `SriValidator`: validación RUC (módulo 11), cédula (módulo 10)
  - Validadores de establishment (3 díg), issue_point (3 díg), sequence_number (9 díg)
  - Validación de identificación por tipo SRI (RUC, cédula, pasaporte, consumidor final)
  - Bean Validation annotations: `@ValidRuc`, `@ValidCedula`, `@ValidSriCode`
  - `ValidationExceptionMapper` con formato estándar de errores y detalles por campo
  - 67 tests unitarios (SriValidatorTest + BeanValidationAnnotationTest)

## [0.2.0] - 2026-04-05

### Agregado

- Schema-per-tenant con aislamiento por esquema PostgreSQL (T-002)
  - `TenantSchemaResolver`: resolución dinámica de esquema por UUID
  - `TenantContext`: CDI bean request-scoped para tenant activo
  - `TenantConnectionManager`: gestión de `SET search_path` por request
  - Scripts SQL de migración para esquemas tenant
  - 20 tests unitarios + 9 tests de integración
- Modelo de dominio y catálogos SRI (T-003)
  - 7 enums SRI: DocumentType, DocumentStatus, TaxType, VatRate, PaymentMethod, IdentificationType, SriEnvironment
  - 3 entidades JPA: Tenant, ApiKey, Document (con machine state)
  - 3 repositorios Panache reactivos: TenantRepository, ApiKeyRepository, DocumentRepository
  - State machine con `canTransitionTo()` y `InvalidStateTransitionException`
  - 114 tests unitarios + 9 tests de integración

## [0.1.0] - 2026-04-05

### Agregado

- Inicialización del proyecto Quarkus multi-módulo con Maven (T-001)
- Estructura de 10 módulos: api, core, xml, signer, sri, queue, ride, notify, storage, admin
- Parent POM con Quarkus 3.34.2 BOM y dependency management
- Perfiles Maven: dev, test, prod
- Configuración base en `application.properties`
- Documentación técnica organizada en `docs/`
- README.md informativo del proyecto
- .gitignore configurado
