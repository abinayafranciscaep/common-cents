package dev.commoncents.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.MDC;

import java.util.LinkedHashMap;
import java.util.Map;

/** Builds the JSON error shape used everywhere: {"error": {"code", "message", "request_id"}}. */
public final class ErrorBody {

    private ErrorBody() {}

    public static Map<String, Object> of(String code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        error.put("request_id", MDC.get(RequestIdFilter.MDC_KEY));
        return Map.of("error", error);
    }

    public static String json(ObjectMapper mapper, String code, String message) {
        try {
            return mapper.writeValueAsString(of(code, message));
        } catch (Exception e) {
            return "{\"error\":{\"code\":\"" + code + "\"}}";
        }
    }
}
