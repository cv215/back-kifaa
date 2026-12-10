package com.kifaa.shared.error;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** Erreur métier avec un code stable, traduit côté Angular (errors.CODE). */
public class BusinessException extends RuntimeException {

    private final String code;
    private final HttpStatus status;
    private Map<String, String> details;

    public BusinessException(String code, HttpStatus status, String message) {
        super(message);
        this.code = code;
        this.status = status;
    }

    public static BusinessException badRequest(String code, String message) {
        return new BusinessException(code, HttpStatus.BAD_REQUEST, message);
    }

    public static BusinessException conflict(String code, String message) {
        return new BusinessException(code, HttpStatus.CONFLICT, message);
    }

    public static BusinessException notFound(String code, String message) {
        return new BusinessException(code, HttpStatus.NOT_FOUND, message);
    }

    public static BusinessException forbidden(String code, String message) {
        return new BusinessException(code, HttpStatus.FORBIDDEN, message);
    }

    public static BusinessException unprocessable(String code, String message) {
        return new BusinessException(code, HttpStatus.UNPROCESSABLE_ENTITY, message);
    }

    /** Valeur transmise au client (ex. minutes de blocage) pour un message précis et traduit. */
    public BusinessException withDetail(String key, String value) {
        if (details == null) {
            details = new LinkedHashMap<>();
        }
        details.put(key, value);
        return this;
    }

    public Map<String, String> getDetails() { return details; }
    public String getCode() { return code; }
    public HttpStatus getStatus() { return status; }
}
