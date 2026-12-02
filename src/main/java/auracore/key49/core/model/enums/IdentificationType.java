package auracore.key49.core.model.enums;

import java.util.Arrays;

/**
 * Tipos de identificación según catálogo SRI (Tabla 6).
 */
public enum IdentificationType {

    RUC("04", 13),
    CEDULA("05", 10),
    PASSPORT("06", -1),
    FINAL_CONSUMER("07", 13),
    /**
     * Identificación del exterior (ficha técnica SRI, Tabla 6, código 08).
     *
     * <p>Se usa cuando el comprador no es residente fiscal en Ecuador: devenga
     * el número de identificación de su país de residencia (RUC extranjero,
     * DNI/RENIEC de Perú, CPF de Brasil, etc.). El SRI no impone formato, solo
     * una longitud máxima de 20 caracteres alfanuméricos.</p>
     */
    FOREIGN("08", -1);

    private final String sriCode;
    private final int length;

    IdentificationType(String sriCode, int length) {
        this.sriCode = sriCode;
        this.length = length;
    }

    public String sriCode() {
        return sriCode;
    }

    /**
     * Longitud esperada del identificador. -1 indica longitud variable
     * (pasaporte e identificación del exterior: 1 a 20 caracteres).
     */
    public int length() {
        return length;
    }

    public static IdentificationType fromSriCode(String code) {
        return Arrays.stream(values())
                .filter(t -> t.sriCode.equals(code))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown SRI identification type code: " + code));
    }
}
