package dev.commoncents.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.commoncents.common.ErrorBody;
import dev.commoncents.ratelimit.RateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Optional;

/**
 * Runs before every /v1/** request:
 * <ol>
 *   <li>reads "Authorization: Bearer &lt;key&gt;" and looks the key up by its hash (401 if unknown)</li>
 *   <li>checks the key's scope allows this HTTP method (403 if not)</li>
 *   <li>takes one token from the key's rate-limit bucket (429 if empty)</li>
 * </ol>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ApiKeyAuthFilter extends OncePerRequestFilter {

    /** Request attribute holding the {@link ApiKeyPrincipal}; controllers read it with @RequestAttribute. */
    public static final String PRINCIPAL_ATTR = "commoncents.principal";

    private final ApiKeyService apiKeys;
    private final RateLimiter rateLimiter;
    private final ObjectMapper mapper;

    public ApiKeyAuthFilter(ApiKeyService apiKeys, RateLimiter rateLimiter, ObjectMapper mapper) {
        this.apiKeys = apiKeys;
        this.rateLimiter = rateLimiter;
        this.mapper = mapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/v1/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        String key = (header != null && header.startsWith("Bearer ")) ? header.substring(7).trim() : null;

        Optional<ApiKeyPrincipal> principal = apiKeys.authenticate(key);
        if (principal.isEmpty()) {
            write(response, 401, "invalid_api_key", "Provide a valid API key as 'Authorization: Bearer <key>'");
            return;
        }
        ApiKeyPrincipal p = principal.get();
        if (!p.scope().allows(request.getMethod())) {
            write(response, 403, "insufficient_scope", "This API key is read-only");
            return;
        }
        RateLimiter.Decision decision = rateLimiter.tryAcquire(p.id());
        response.setHeader("RateLimit-Remaining", String.valueOf(decision.remaining()));
        if (!decision.allowed()) {
            response.setHeader("Retry-After", String.valueOf(decision.retryAfterSeconds()));
            write(response, 429, "rate_limited", "Too many requests for this API key; slow down");
            return;
        }

        request.setAttribute(PRINCIPAL_ATTR, p);
        MDC.put("api_key_prefix", p.prefix());
        chain.doFilter(request, response);
    }

    private void write(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json");
        response.getWriter().write(ErrorBody.json(mapper, code, message));
    }
}
