# Key49 — Guía de Integración para Facturación Electrónica

> Instrucciones para un agente Pi de otro proyecto que necesita enviar facturas de venta a Key49.

---

## 1. Credenciales

Necesitas un **API Key** de Key49. Tiene el prefijo `k49_` seguido de 24 caracteres:

```
Authorization: Bearer k49_xxxxxxxxxxxxxxxxxxxxxxxx
```

El ambiente del SRI (pruebas o producción) lo determina la configuración del tenant, no el API key.

---

## 2. Base URL

```
Sandbox:     https://key49.apx5.com/v1
```

> Cambiar a la URL de producción cuando corresponda.

---

## 3. Enviar una Factura — `POST /v1/invoices`

> ⚠️ **La `access_key` es opcional.** Si el cliente la envía (49 dígitos con módulo 11 válido), Key49 la valida contra los datos del request y la usa tal cual. Si no la envía o es inválida, Key49 la genera automáticamente.

### Request

```bash
curl -s -X POST https://key49.apx5.com/v1/invoices \
  -H "Authorization: Bearer k49_xxxxxxxxxxxxxxxxxxxxxxxx" \
  -H "Content-Type: application/json" \
  -H "X-Idempotency-Key: factura-unica-$(date +%s)" \
  -d '{
    "establishment": "001",
    "issue_point": "001",
    "sequence_number": "000000042",
    "issue_date": "2026-06-09",
    "recipient": {
      "id_type": "04",
      "id": "1790012345001",
      "name": "Empresa Cliente S.A.",
      "address": "Av. Principal 123, Quito",
      "email": "contabilidad@cliente.com",
      "phone": "0991234567"
    },
    "items": [
      {
        "main_code": "PROD-001",
        "auxiliary_code": "7861234567890",
        "description": "Servicio de hosting mensual",
        "unit_of_measure": "UNIDAD",
        "quantity": 1,
        "unit_price": 50.00,
        "discount": 0.00,
        "taxes": [
          {
            "code": "2",
            "rate_code": "4",
            "rate": 15.0
          }
        ]
      }
    ],
    "payments": [
      {
        "payment_method": "20",
        "total": 57.50,
        "term": 0,
        "time_unit": "days"
      }
    ],
    "license_plate": "ABJ7890",
    "additional_info": {
      "Orden de compra": "OC-2026-0042"
    }
  }'
```

> `license_plate` es opcional. Solo es obligatorio para facturas de combustibles;
> en una factura de servicios o bienes distintos se puede omitir y el XML no
> incluye el tag `<placa>`.

### Campos del request

| Campo | Tipo | Requerido | Descripción |
|-------|------|:--------:|-------------|
| `establishment` | string `\d{3}` | ✓ | Código establecimiento (3 dígitos) |
| `issue_point` | string `\d{3}` | ✓ | Punto de emisión (3 dígitos) |
| `sequence_number` | string `\d{9}` | ✓ | Secuencial (9 dígitos, rellena con ceros a la izq) |
| `issue_date` | `YYYY-MM-DD` | ✓ | Fecha de emisión (debe ser HOY en zona Ecuador) |
| `access_key` | string `\d{49}` | | Clave de acceso de 49 dígitos pre-generada por el cliente (ej: POS que imprime ticket). Si se envía y es válida, Key49 la usa tal cual. Si es inválida o no coincide con los datos del request, Key49 la regenera automáticamente. |
| `recipient.id_type` | string | ✓ | `04`=RUC, `05`=Cédula, `06`=Pasaporte, `07`=Consumidor Final, `08`=Identificación del Exterior |
| `recipient.id` | string | ✓ | RUC (13 dígitos), cédula (10 dígitos), pasaporte o documento del exterior (hasta 20 caracteres) |
| `recipient.name` | string | ✓ | Razón social o nombre |
| `recipient.address` | string | | Dirección |
| `recipient.email` | string | | Email para envío del PDF |
| `recipient.phone` | string | | Teléfono |
| `items[].main_code` | string | ✓ | Código del producto/servicio |
| `items[].auxiliary_code` | string | | Código auxiliar (ej: código de barras) |
| `items[].description` | string | ✓ | Descripción |
| `items[].unit_of_measure` | string | | Unidad (`UNIDAD`, `KG`, etc.) |
| `items[].quantity` | decimal | ✓ | Cantidad |
| `items[].unit_price` | decimal | ✓ | Precio unitario sin IVA |
| `items[].discount` | decimal | | Descuento en valor absoluto |
| `items[].taxes[].code` | string | ✓ | `2`=IVA, `3`=ICE, `5`=IRBPNR |
| `items[].taxes[].rate_code` | string | ✓ | `0`=0%, `2`=12%, `4`=15%, `6`=No objeto, `7`=Exento |
| `items[].taxes[].rate` | decimal | ✓ | Porcentaje (ej: `15.0`) |
| `payments[].payment_method` | string | ✓ | `01`=Efectivo, `16`=Débito, `19`=Crédito, `20`=Transferencia, `21`=Cheque |
| `payments[].total` | decimal | ✓ | Monto total de este pago (con IVA) |
| `payments[].term` | integer | | Plazo (0 = contado) |
| `payments[].time_unit` | string | | `days` o `months` |
| `license_plate` | string `^[A-Za-z0-9-]{1,20}$` | | **Placa del vehículo.** Obligatoria en facturas de venta de combustibles (ANEXO 12 de la ficha técnica del SRI). Se emite como `<placa>` en el XML, entre `<moneda>` y `<pagos>`, y se imprime en el RIDE. Opcional para el resto de facturas: si no se envía, el XML sale **exactamente igual** que antes. |
| `additional_info` | object | | Info extra (clave-valor, máx. 15 campos de 300 caracteres). **No** sustituye a `license_plate`. |

### Clave de acceso pre-generada (POS / impresión de ticket)

Si tu sistema necesita **imprimir el ticket con la clave de acceso antes de que Key49
termine el pipeline de firma**, puedes generarla localmente y enviarla en el request.

**Ejemplo — enviando `access_key` en el JSON:**

```bash
curl -s -X POST https://key49.apx5.com/v1/invoices \
  -H "Authorization: Bearer k49_xxxxxxxxxxxxxxxxxxxxxxxx" \
  -H "Content-Type: application/json" \
  -H "X-Idempotency-Key: pos-ticket-$(date +%s)" \
  -d '{
    "establishment": "001",
    "issue_point": "001",
    "sequence_number": "000000042",
    "issue_date": "2026-06-10",
    "access_key": "1006202601110387543900110010040000000224999510811",
    "recipient": { ... },
    "items": [ ... ],
    "payments": [ ... ]
  }'
```

**Comportamiento de validación:**

| Escenario | Qué hace Key49 |
|-----------|---------------|
| `access_key` **no se envía** | Key49 la genera al firmar y emite normalmente |
| `access_key` enviada y **válida** (módulo 11 ✓ y todos los componentes coinciden con el request y el tenant) | Se usa **tal cual** y se devuelve idéntica en la respuesta `202` |
| `access_key` enviada pero **inválida** | **`400 VALIDATION_ERROR`** con `details[].field = "access_key"` y el motivo en `details[].code`. **Key49 nunca la reemplaza por otra** |

> ⚠️ **Contrato de emisión offline.** Si tu sistema imprime la clave en el ticket antes
> de enviar (POS que debe seguir vendiendo sin internet), la clave que envíes es la
> única válida: Key49 la valida y, si no cuadra, **rechaza el comprobante** en lugar de
> emitirlo con otra clave. Un comprobante nunca se emite con una clave distinta a la
> que enviaste.
>
> ⚠️ La clave debe tener **exactamente 49 dígitos** con módulo 11 correcto como dígito
> verificador (`11 → 0`, `10 → 1`). Si tu sistema genera la clave, asegúrate de que
> coincida con los datos del request (`establishment`, `issue_point`,
> `sequence_number`, `issue_date`, ambiente SRI y RUC del tenant) y con el
> **tipo de emisión `1`**. El **código numérico de 8 dígitos es libre**: Key49 no lo
> valida ni lo compara.

**Motivos de rechazo (`details[].code`):**

| Código | Significado |
|---|---|
| `FORMAT` | No son 49 dígitos numéricos |
| `CHECK_DIGIT` | El dígito verificador (módulo 11) no corresponde |
| `DATE` | La fecha embebida no es la del comprobante |
| `DOCUMENT_TYPE` | El tipo de comprobante embebido no corresponde |
| `RUC` | El RUC embebido no es el del emisor |
| `ENVIRONMENT` | El ambiente embebido no coincide con el del tenant |
| `ESTABLISHMENT` / `ISSUE_POINT` / `SEQUENCE` | Serie o secuencial embebidos no coinciden |
| `EMISSION_TYPE` | El tipo de emisión debe ser `1` (normal) |

**Ventana de `issue_date` (sincronización diferida):** la factura puede enviarse con
horas o incluso días de atraso (corte de internet en el punto de venta). Se acepta
cualquier fecha entre hoy y `KEY49_MAX_ISSUE_DATE_AGE_DAYS` días atrás (por defecto
**3**); una fecha futura siempre se rechaza. La fecha embebida en la clave debe ser
la misma del request.

### Catálogos de referencia

**Tipos de identificación (`id_type`):**
| Código | Tipo | Longitud | Cuándo usarlo |
|--------|------|----------|----------------|
| `04` | RUC | 13 | Contribuyente ecuatoriano (persona natural o sociedad) |
| `05` | Cédula | 10 | Persona natural ecuatoriana |
| `06` | Pasaporte | 3-20 | **Persona natural extranjera con pasaporte**, de cualquier país |
| `07` | Consumidor Final | 13 (todo nueves: `9999999999999`) | Venta sin identificación del comprador; la factura no puede anularse |
| `08` | Identificación del Exterior | 1-20 | Comprador no residente fiscal en Ecuador identificado con `RUC/tax ID` de su país, o con su documento nacional cuando **no** usa pasaporte (DNI de Perú, CPF de Brasil, etc.) |

**Regla de decisión para compradores extranjeros:**

| Documento que entrega el cliente | `id_type` | `id` |
|---|---|---|
| Pasaporte | `06` | Número de pasaporte tal cual (`AB123456`) |
| RUC / tax ID del exterior (ej. RUC peruano de SUNAT) | `08` | Número del documento (`20123456789`) |
| Documento nacional extranjero sin pasaporte (DNI de Perú/RENIEC, CPF) | `08` | Número del documento (`12345678`) |
| Empresa extranjera | `08` | Su identificación tributaria |
| No entrega documento | `07` | `9999999999999` |

> `08` **no** implica exportación ni tarifa 0%: es un tipo de identificación. Una
> venta local a un extranjero (por ejemplo combustible) lleva el IVA que corresponda.
> El SRI no valida el contenido del identificador, solo la longitud máxima de 20
> caracteres, por lo que **el número de contrato, la orden de compra o un ID interno
> NO son identificaciones válidas**: van en `additional_info`.
>
> El pasaporte tiene su propio código (`06`) y **no** debe enviarse como `08`.

> ⚠️ **Consistencia**: un mismo cliente debe usar siempre el mismo `id_type` y el
> mismo `id`. Si después necesitas emitir una nota de crédito, el receptor debe
> coincidir con el de la factura original.

**Tarifas IVA (`rate_code`):**
| Código | Tarifa |
|--------|--------|
| `0` | 0% |
| `2` | 12% |
| `3` | 14% |
| `4` | 15% |
| `6` | No objeto de impuesto |
| `7` | Exento de IVA |
| `8` | 5% (diferenciada) |

---

## 4. Response (202 Accepted)

```json
{
  "data": {
    "id": "d290f1ee-6c54-4b01-90e6-d701748f0851",
    "document_type": "01",
    "establishment": "001",
    "issue_point": "001",
    "sequence_number": "000000042",
    "access_key": null,
    "status": "CREATED",
    "issue_date": "2026-06-09",
    "total_amount": 57.50,
    "recipient": {
      "id": "1790012345001",
      "name": "Empresa Cliente S.A."
    },
    "created_at": "2026-06-09T15:30:00Z"
  },
  "meta": {
    "request_id": "req_abc123def456",
    "timestamp": "2026-06-09T15:30:00Z"
  }
}
```

> ⚠️ **Si el cliente envió `access_key` en el request, Key49 la devuelve igual en la respuesta.** Si no la envió, viene `null` hasta que el `SignConsumer` la genere (~2-5 seg).

**Guarda el `id`** para consultar el estado después.

---

## 5. Consultar Estado — `GET /v1/invoices/:id`

```bash
curl -s https://key49.apx5.com/v1/invoices/d290f1ee-6c54-4b01-90e6-d701748f0851 \
  -H "Authorization: Bearer k49_xxxxxxxxxxxxxxxxxxxxxxxx"
```

### Estados del documento

| Estado | Significado |
|--------|-------------|
| `CREATED` | Creado, entrando a la cola de firma |
| `SIGNED` | XML firmado con XAdES-BES |
| `SENT` | Enviado al SRI |
| `RECEIVED` | SRI confirmó recepción (pendiente de autorización) |
| `AUTHORIZED` | ✅ **Autorizado por el SRI** |
| `NOTIFIED` | Email con PDF + XML enviado al receptor (estado final) |
| `REJECTED` | ❌ Rechazado (error de negocio del SRI, o `NO_REG` de Key49) |
| `FAILED` | ❌ Reintentos de infraestructura agotados |
| `RETRY` | ⏳ Reintentando con backoff |
| `VOIDED` | Anulado localmente |

> **Key49 reprocesa automáticamente**: reintenta errores de infraestructura, reconcilia
autorizaciones pendientes en el SRI, recupera documentos atascados y **recupera los
`FAILED` por infraestructura** (circuit breaker, timeout, conexión) tras un cooldown.
En el flujo normal **no necesitas hacer nada**; solo se considera emitido cuando llega
a `AUTHORIZED`/`NOTIFIED`.

### Polling para autorización

El flujo normal tarda **5-30 segundos**. La `access_key` aparece cuando el `status` llega a `SIGNED`.

```
Pseudocódigo:
1. POST /v1/invoices → obtener id
2. Esperar 2 segundos
3. GET /v1/invoices/:id → verificar status
4. Si CREATED/SIGNED/SENT/RECEIVED → volver al paso 2 (máx 10 intentos)
5. Si AUTHORIZED → éxito, descargar PDF+XML
6. Si REJECTED/FAILED → error, revisar sri_messages
```

---

## 6. Descargar XML y PDF (RIDE)

Solo disponible cuando el estado es `AUTHORIZED` o `NOTIFIED`:

```bash
# XML autorizado (firmado XAdES-BES)
curl -s https://key49.apx5.com/v1/invoices/d290f1ee.../xml \
  -H "Authorization: Bearer k49_xxxxxxxxxxxxxxxxxxxxxxxx" \
  -o factura.xml

# RIDE (PDF)
curl -s https://key49.apx5.com/v1/invoices/d290f1ee.../ride \
  -H "Authorization: Bearer k49_xxxxxxxxxxxxxxxxxxxxxxxx" \
  -o factura.pdf
```

---

## 7. Manejo de Errores

### Error de validación (400)

```json
{
  "error": {
    "code": "VALIDATION_ERROR",
    "message": "Request contiene campos inválidos",
    "details": [
      {
        "field": "recipient.id",
        "message": "RUC debe tener 13 dígitos",
        "code": "INVALID_FORMAT"
      },
      {
        "field": "license_plate",
        "message": "Must be 1 to 20 alphanumeric characters without spaces",
        "code": "INVALID_LICENSE_PLATE"
      }
    ]
  }
}
```

### Rate limit (429)

```json
{
  "error": {
    "code": "RATE_LIMIT_EXCEEDED",
    "message": "Demasiadas peticiones. Reintente en 30s."
  }
}
```

Responde al header `Retry-After` con el tiempo de espera en segundos.

### Idempotencia (409)

Si reenvías el mismo `X-Idempotency-Key` con un body diferente:

```json
{
  "error": {
    "code": "IDEMPOTENCY_CONFLICT",
    "message": "Mismo idempotency key con body diferente"
  }
}
```

### Errores del SRI (en el status del documento)

Cuando `status = REJECTED`, revisa `sri_messages` y `last_error_code` en el GET del documento:

```json
{
  "data": {
    "status": "REJECTED",
    "last_error_code": "45",
    "sri_messages": [
      { "identifier": "45", "message": "ERROR SECUENCIAL REGISTRADO", "type": "ERROR" }
    ]
  }
}
```

| Código / señal | Significado | Estado resultante | Acción |
|---|---|---|---|
| `35` | Comprobante ya registrado | `REJECTED` | Usar nueva numeración |
| `45` | Error secuencial registrado | `REJECTED` | Usar nueva numeración |
| `52` | Estructura XML inválida | `REJECTED` | Corregir datos y reemitir |
| `65` | Fecha futura | `REJECTED` | Corregir fecha |
| `96` | No es agente de retención | `REJECTED` | — |
| `NO_REG` | Clave no registrada en el SRI (envío antiguo) | `REJECTED` | Investigar en el portal del SRI |
| `43` | Clave acceso registrada (recepción) | `RECEIVED` → reconcilia | **No reemitir** |
| `70` | Clave de acceso en procesamiento | `RECEIVED` → reconcilia | Esperar |

> ⚠️ El servicio de autorización del SRI solo devuelve autorizaciones **recientes**
> (~del mismo día). Para comprobantes antiguos puede responder `numeroComprobantes=0`
> aunque estén autorizados; verificar en el portal del SRI antes de reemitir.

---

## 8. Requisitos Importantes

### ⚠️ Fecha de emisión
`issue_date` debe ser la fecha **actual** en zona horaria `America/Guayaquil` (UTC-5). Key49 rechaza facturas con fecha diferente a hoy.

### ⚠️ Secuenciales
El `sequence_number` lo gestiona tu sistema. Key49 no asigna secuenciales. El formato es 9 dígitos con ceros a la izquierda: `000000042`.

### ⚠️ Unicidad
La combinación `establishment + issue_point + sequence_number` debe ser única. Si envías un duplicado, el SRI lo rechazará con código 35.

### ⚠️ Consumidor Final
Si `id_type = "07"`, el `id` debe ser `9999999999999` (13 dígitos, todo nueves). Estas facturas no pueden anularse.

### ⚠️ Facturas de combustibles — `license_plate`
La ficha técnica del SRI (**ANEXO 12**) exige el tag `<placa>` en el XML de toda
factura de venta de **combustibles líquidos derivados de hidrocarburos (CLDH) y
biocombustibles**, ubicado entre `<moneda>` y `<pagos>`. Envíalo en el campo
`license_plate` (1 a 20 caracteres alfanuméricos, **sin espacios**):

```json
"license_plate": "ABJ7890"
```

Formatos válidos (Tabla 29, disposiciones ARCERNNR):

| Caso | Formato | Ejemplo |
|------|---------|---------|
| Vehículo ecuatoriano | letras + números, sin espacios | `ABJ7890` |
| Vehículo extranjero | placa internacional del vehículo | `ABCD0123` |
| Cuantía doméstica | `CU` + número de autorización | `CU104634` |
| Motos / diplomáticos / internación temporal | placa asignada por la ANT | `AB023C`, `CD0123`, `IT0123` |
| Maquinaria pesada / agrícola / equipo caminero | `MAQN` + matrícula MTOP | `MAQN99999` |
| **Sin vehículo** (< 5 galones en provincia no fronteriza, < 3 galones en frontera) | todo `Z` + todo `9` | `ZZZ9999` |

> **Migración desde el workaround anterior.** Algunos ERPs enviaban la placa como
> campo adicional (`"additional_info": {"placa": "ABJ7890"}`). Eso **no cumple
> el requisito**: `<campoAdicional nombre="placa">` queda dentro de
> `<infoAdicional>` y nadie lo interpreta como la placa del comprobante. Además
> `<infoAdicional>` admite 15 campos y los excedentes se descartan sin aviso. Migra
> a `license_plate`; si quieres conservar el dato en tu trazabilidad puedes seguir
> enviándolo también en `additional_info`, pero el tag `<placa>` solo se genera con
> `license_plate`.
>
> **Compatibilidad:** `license_plate` es opcional. Los requests que no lo envían
> generan el mismo XML que antes (sin tag `<placa>`), por lo que nada cambia para
> quien no vende combustibles.

### ⚠️ Receptor extranjero (`id_type` `06` u `08`)
El pasaporte de un extranjero va como `06`; un documento de su país que no sea
pasaporte (DNI de Perú, CPF de Brasil, RUC extranjero) va como `08`. En ningún
caso se envía el número de contrato o de la orden de compra como identificación:
ese dato va en `additional_info`.

```json
{
  "recipient": {
    "id_type": "08",
    "id": "12345678",
    "name": "JUAN PEREZ QUISPE",
    "email": "juan.perez@ejemplo.pe"
  },
  "license_plate": "ABCD0123",
  "additional_info": {
    "Contrato": "CT-2026-0187"
  }
}
```

Ambos tipos están permitidos también en notas de crédito, notas de débito y
comprobantes de retención; al emitir la nota de crédito el receptor debe salir con
el **mismo tipo y mismo número** que la factura original.

---

## 9. Ejemplo Completo en JavaScript/Node.js

```javascript
const API_KEY = 'k49_xxxxxxxxxxxxxxxxxxxxxxxx';
const BASE_URL = 'https://key49.apx5.com/v1';

async function emitirFactura(factura) {
  const res = await fetch(`${BASE_URL}/invoices`, {
    method: 'POST',
    headers: {
      'Authorization': `Bearer ${API_KEY}`,
      'Content-Type': 'application/json',
      'X-Idempotency-Key': `inv-${Date.now()}`
    },
    body: JSON.stringify(factura)
  });

  if (!res.ok) {
    const err = await res.json();
    throw new Error(`Key49 error: ${err.error.code} - ${err.error.message}`);
  }

  const { data } = await res.json();
  return data; // { id, access_key, status: "CREATED", ... }
}

async function esperarAutorizacion(documentId, maxIntentos = 10) {
  for (let i = 0; i < maxIntentos; i++) {
    await new Promise(r => setTimeout(r, 2000));

    const res = await fetch(`${BASE_URL}/invoices/${documentId}`, {
      headers: { 'Authorization': `Bearer ${API_KEY}` }
    });
    const { data } = await res.json();

    if (['AUTHORIZED', 'NOTIFIED'].includes(data.status)) {
      return data; // Éxito
    }
    if (['REJECTED', 'FAILED'].includes(data.status)) {
      throw new Error(`Documento ${data.status}: ${JSON.stringify(data.sri_messages)}`);
    }
  }
  throw new Error('Timeout esperando autorización');
}

async function descargarPDF(documentId, filename) {
  const res = await fetch(`${BASE_URL}/invoices/${documentId}/ride`, {
    headers: { 'Authorization': `Bearer ${API_KEY}` }
  });
  const blob = await res.blob();
  // Guardar blob como archivo...
  return blob;
}

// Uso:
const factura = {
  establishment: "001",
  issue_point: "001",
  sequence_number: "000000042",
  issue_date: new Date().toISOString().slice(0, 10), // "2026-06-09"
  recipient: {
    id_type: "04",
    id: "1790012345001",
    name: "Empresa Cliente S.A.",
    email: "contabilidad@cliente.com"
  },
  items: [{
    main_code: "SVC-001",
    description: "Servicio de desarrollo",
    quantity: 1,
    unit_price: 100.00,
    discount: 0.00,
    taxes: [{ code: "2", rate_code: "4", rate: 15.0 }]
  }],
  payments: [{
    payment_method: "20",
    total: 115.00
  }]
};

try {
  const creada = await emitirFactura(factura);
  console.log('Factura creada:', creada.id);

  const autorizada = await esperarAutorizacion(creada.id);
  console.log('Autorizada:', autorizada.access_key);

  await descargarPDF(creada.id, `factura-${autorizada.access_key}.pdf`);
  console.log('PDF descargado');
} catch (err) {
  console.error('Error:', err.message);
}
```

---

## 10. Webhooks

Si configuras un webhook en el portal del tenant, Key49 envía un `POST` con firma
HMAC-SHA256 (header `X-Key49-Signature`) ante estos eventos:

| Evento | Cuándo se dispara |
|---|---|
| `document.authorized` | El SRI autorizó el comprobante |
| `document.rejected` | El SRI rechazó el comprobante (error de negocio) |
| `document.failed` | Se agotaron los reintentos de infraestructura |
| `document.voided` | Anulación local del comprobante |

**Payload (resumen):**

```json
{
  "event": "document.failed",
  "document_id": "d290f1ee-6c54-4b01-90e6-d701748f0851",
  "access_key": "1109202601...",
  "document_type": "01",
  "status": "FAILED",
  "timestamp": "2026-09-11T18:00:00Z"
}
```

> Usa `document.failed` como **señal** de que un documento agotó los reintentos. Si
> la causa ya se resolvió (SRI caído, red, etc.), reprocésalo (siguiente sección).

---

## 11. Reproceso de documentos

Key49 reprocesa **automáticamente** (reintentos, reconciliación, recuperación de
atascados y de `FAILED` por infraestructura tras un cooldown). Solo conviene
forzarlo manualmente cuando:

- Hay documentos en `FAILED` por una **caída prolongada del SRI** (más allá de la
  ventana de 24 h) ya resuelta.
- Después de una **incidencia externa** (SRI, red, certificado renovado).
- Se quiere **forzar** la reconciliación de un rango concreto.

### `POST /v1/documents/reprocess` (API key del tenant)

```bash
curl -X POST https://key49.apx5.com/v1/documents/reprocess \
  -H "Authorization: Bearer k49_XXXX" \
  -H "Content-Type: application/json" \
  -d '{
    "statuses": ["FAILED","RECEIVED","RETRY","SIGNED"],
    "document_types": ["01"],
    "date_from": "2026-09-01",
    "date_to": "2026-09-11",
    "limit": 500
  }'
```

| Campo | Descripción |
|---|---|
| `statuses` | Estados a reprocesar. Por defecto `FAILED`, `RECEIVED`, `RETRY` (también acepta `CREATED`, `SIGNED`, `SENT`). |
| `document_types` | Tipos de documento (`01`, `03`, ...) |
| `date_from` / `date_to` | Rango por fecha de emisión |
| `limit` | Máximo por lote (por defecto 500, máx 2000) |

**Respuesta:**

```json
{ "data": { "matched": 12, "queued": 12, "skipped": 0, "by_status": { "FAILED": 12 } } }
```

**Comportamiento:**

- **Idempotente**: no genera duplicados ante el SRI.
- Documentos **ya enviados** → se **reconcilian** (consultan su autorización), **no se reenvían**.
- Documentos **nunca enviados** → se re-firman y reenvían.
- **`REJECTED` de negocio** (45, 52, 65...) **no se reprocesan** → requieren un comprobante nuevo.
- Solo tu tenant (derivado del API key).

> El mismo reproceso está disponible desde el portal del tenant en
> `/portal/settings/reprocess`.

---

## 12. Checklist para el Agente Pi

Antes de enviar facturas, verifica:

- [ ] Tienes el API Key `k49_...` y lo pasas en el header `Authorization`
- [ ] `issue_date` es la fecha de hoy en zona Ecuador (UTC-5)
- [ ] `sequence_number` es único para el `establishment` + `issue_point`
- [ ] Los `taxes` suman correctamente (subtotal + IVA = `payments.total`)
- [ ] Usas `X-Idempotency-Key` para evitar duplicados
- [ ] Si el comprador es extranjero: `06` si entrega pasaporte, `08` si entrega otro documento de su país (nunca el número de contrato)
- [ ] Si vendes combustibles: envías `license_plate` (no la placa dentro de `additional_info`)
- [ ] Esperas la autorización (polling) antes de considerar la factura como emitida
- [ ] Guardas el `access_key` y el `id` en tu base de datos
