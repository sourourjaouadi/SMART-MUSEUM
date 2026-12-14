package tn.supcom.museum.core.error;

/** CORE domain/application error mapped to the stable HTTP error contract by API. */
public class ApiException extends RuntimeException {
    private final int status;
    private final String code;
    public ApiException(int status, String code, String message) { super(message); this.status = status; this.code = code; }
    public int getStatus() { return status; }
    public String getCode() { return code; }
    public static ApiException badRequest(String msg) { return new ApiException(400, "INVALID_SCHEMA", msg); }
    public static ApiException unauthorized(String msg) { return new ApiException(401, "UNAUTHORIZED", msg); }
    public static ApiException forbidden(String msg) { return new ApiException(403, "DEVICE_NOT_TRUSTED", msg); }
    public static ApiException accessDenied(String msg) { return new ApiException(403, "FORBIDDEN", msg); }
    public static ApiException unprocessable(String msg) { return new ApiException(422, "OUT_OF_RANGE", msg); }
    public static ApiException invalidThingDescription(String msg) { return new ApiException(400, "INVALID_TD", msg); }
    public static ApiException undeclaredProperty(String msg) { return new ApiException(422, "UNDECLARED_PROPERTY", msg); }
    public static ApiException notFound(String msg) { return new ApiException(404, "NOT_FOUND", msg); }
    public static ApiException conflict(String msg) { return new ApiException(409, "INVALID_STATE", msg); }
    public static ApiException invalidThreshold(String msg) { return new ApiException(400, "INVALID_THRESHOLD", msg); }
    public static ApiException unavailable(String msg) { return new ApiException(503, "SERVICE_UNAVAILABLE", msg); }
    public static ApiException invalidParameters(String msg) { return new ApiException(400, "INVALID_PARAMETERS", msg); }
    /** Re-validation refusee a l'approbation : la proposition est passee BLOCKED, la raison est rendue a l'humain. */
    public static ApiException blocked(String msg) { return new ApiException(409, "BLOCKED", msg); }
    public static ApiException expired(String msg) { return new ApiException(409, "EXPIRED", msg); }
    public static ApiException idempotencyConflict(String msg) { return new ApiException(409, "IDEMPOTENCY_CONFLICT", msg); }
    /** Demande d'action impossible a satisfaire en l'etat (seuil absent, donnees perimees, aucun actionneur). */
    public static ApiException notActionable(String msg) { return new ApiException(409, "NOT_ACTIONABLE", msg); }
}
