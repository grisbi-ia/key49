package auracore.key49.core.validation;

/**
 * Validadores de identificación ecuatoriana: RUC (módulo 11) y cédula (módulo 10).
 */
public final class SriValidator {

    private SriValidator() {
    }

    /**
     * Valida un RUC ecuatoriano (13 dígitos).
     *
     * <p>Valida únicamente la <b>estructura</b>: 13 dígitos y terminación
     * {@code 001}. <b>No</b> valida el dígito verificador con módulo 11 ni infiere
     * el tipo de contribuyente a partir del tercer dígito. El SRI comunicó
     * oficialmente (Programa de optimización de generación y validación del número
     * de RUC) que existen RUC válidos y activos que no cumplen módulo 11 y que esa
     * validación ya no debe aplicarse, recomendando validar contra la fuente de
     * datos. Además, el tercer dígito no determina el tipo: una persona
     * naturalizada puede tener un RUC con tercer dígito 6 (el de su cédula). Como
     * Key49 no consulta el padrón del SRI, delega la verificación final al SRI al
     * recibir el comprobante; de lo contrario se generan falsos negativos
     * (p. ej. {@code 1793200847001}, CLICK SOLUCIONES S.A.S., activo en el SRI).</p>
     */
    public static boolean isValidRuc(String ruc) {
        return ruc != null && ruc.matches("^\\d{13}$") && ruc.endsWith("001");
    }

    /**
     * Valida una cédula ecuatoriana (10 dígitos, módulo 10).
     *
     * <p>El tercer dígito se acepta en 0-6: 0-5 para personas naturales
     * ecuatorianas y 6 para personas naturalizadas / refugiadas ceduladas en
     * Ecuador — el Registro Civil les asigna cédulas que cumplen módulo 10 pero
     * cuyo tercer dígito es 6. Los dígitos 7-9 no corresponden a cédulas.</p>
     */
    public static boolean isValidCedula(String cedula) {
        if (cedula == null || !cedula.matches("^\\d{10}$")) {
            return false;
        }
        // Código de provincia: primeros 2 dígitos, entre 01 y 24 (o 30 para ecuatorianos en el exterior)
        int province = Integer.parseInt(cedula.substring(0, 2));
        if (province < 1 || (province > 24 && province != 30)) {
            return false;
        }
        // Tercer dígito: 0-5 persona natural, 6 naturalizado/refugiado.
        int thirdDigit = cedula.charAt(2) - '0';
        if (thirdDigit > 6) {
            return false;
        }

        int sum = 0;
        for (int i = 0; i < 9; i++) {
            int digit = cedula.charAt(i) - '0';
            if (i % 2 == 0) {
                // Posiciones impares (0-indexed pares): multiplicar por 2
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
        }
        int checkDigit = (10 - (sum % 10)) % 10;
        return checkDigit == (cedula.charAt(9) - '0');
    }

    /**
     * Valida un identificador según su tipo SRI.
     *
     * @param idType código SRI del tipo de identificación ("04"=RUC, "05"=cédula,
     *               "06"=pasaporte, "07"=consumidor final, "08"=identificación del exterior)
     * @param id     el valor del identificador
     */
    public static boolean isValidIdentification(String idType, String id) {
        if (idType == null || id == null || id.isBlank()) {
            return false;
        }
        return switch (idType) {
            case "04" -> isValidRuc(id);
            case "05" -> isValidCedula(id);
            case "06" -> id.length() >= 3 && id.length() <= 20;
            case "07" -> "9999999999999".equals(id);
            case "08" -> isValidForeignIdentification(id);
            default -> false;
        };
    }

    /**
     * Valida una identificación del exterior (código SRI {@code 08}).
     *
     * <p>La ficha técnica del SRI (Tabla 6) la define como el número de
     * identificación otorgado por la administración tributaria del país de
     * residencia fiscal del comprador. El SRI <b>no</b> impone un formato ni
     * valida el contenido: el XSD de factura solo exige hasta 20 caracteres
     * ({@code maxLength=20}, {@code pattern=[^\n]*}). Por eso aquí se acepta
     * cualquier documento oficial del exterior —RUC peruano (SUNAT), DNI de
     * Perú (RENIEC), CPF de Brasil, etc.— y solo se descartan los valores que el
     * SRI rechazaría al validar el XML: vacíos, con caracteres de control o de
     * más de 20 caracteres.</p>
     */
    public static boolean isValidForeignIdentification(String id) {
        return id != null
                && !id.isBlank()
                && id.length() <= 20
                && id.chars().noneMatch(Character::isISOControl);
    }

    /**
     * Valida una placa de vehículo para la factura de combustibles (ANEXO 12 de
     * la ficha técnica del SRI y Tabla 29, disposiciones ARCERNNR).
     *
     * <p>La ficha exige las letras y números <b>sin ningún espacio</b>: placas de
     * vehículos ecuatorianos ({@code ABC1234}), placas internacionales
     * ({@code ABCD0123}), cuantía doméstica ({@code CU104634}), maquinaria
     * ({@code MAQN99999}) y el marcador {@code ZZZ9999} para ventas sin vehículo.
     * El XSD de factura limita el campo a 20 caracteres.</p>
     */
    public static boolean isValidLicensePlate(String licensePlate) {
        return licensePlate != null && licensePlate.matches("^[A-Za-z0-9-]{1,20}$");
    }

    /**
     * Valida establishment (3 dígitos numéricos).
     */
    public static boolean isValidEstablishment(String establishment) {
        return establishment != null && establishment.matches("^\\d{3}$");
    }

    /**
     * Valida issue point (3 dígitos numéricos).
     */
    public static boolean isValidIssuePoint(String issuePoint) {
        return issuePoint != null && issuePoint.matches("^\\d{3}$");
    }

    /**
     * Valida sequence number (9 dígitos numéricos).
     */
    public static boolean isValidSequenceNumber(String sequenceNumber) {
        return sequenceNumber != null && sequenceNumber.matches("^\\d{9}$");
    }
}
