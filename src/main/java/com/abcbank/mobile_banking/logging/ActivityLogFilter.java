package com.abcbank.mobile_banking.logging;

import java.io.IOException;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Writes ONE line per API call to activity.log:
 * who (user/role), from where (ip, user-agent), what (method + path),
 * result (status) and how long it took.
 *
 * Request/response BODIES, query strings and the Authorization header are
 * never logged, so OTPs, MPINs, passwords and tokens cannot end up in a file.
 *
 * Runs BEFORE Spring Security so that 401/403 rejections are logged too.
 * The user name is filled in by {@link ActivityUserCaptureFilter}.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ActivityLogFilter extends OncePerRequestFilter {

    public static final String USER_ATTR = "activity.user";
    public static final String ROLE_ATTR = "activity.role";

    private static final String SOURCE = "MOBILE";
    private static final Logger ACTIVITY = LoggerFactory.getLogger("ACTIVITY");

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return "OPTIONS".equalsIgnoreCase(request.getMethod())
                || uri.contains("/actuator");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {

        long start = System.nanoTime();
        String requestId = UUID.randomUUID().toString().substring(0, 8);
        MDC.put("requestId", requestId);
        response.setHeader("X-Request-Id", requestId);

        Throwable failure = null;
        try {
            chain.doFilter(request, response);
        } catch (IOException | ServletException | RuntimeException ex) {
            failure = ex;
            throw ex;
        } finally {
            int status = response.getStatus();
            if (failure != null && status < 400) {
                status = 500;
            }
            long ms = (System.nanoTime() - start) / 1_000_000;

            String line = "requestId=" + requestId
                    + " src=" + (com.abcbank.portal.config.PortalPaths.isPortal(request) ? "PORTAL" : SOURCE)
                    + " user=" + clean(attr(request, USER_ATTR), 80)
                    + " role=" + clean(attr(request, ROLE_ATTR), 80)
                    + " ip=" + clean(clientIp(request), 60)
                    + " method=" + request.getMethod()
                    + " path=" + clean(request.getRequestURI(), 300)
                    + " status=" + status
                    + " ms=" + ms
                    + " ua=\"" + clean(request.getHeader("User-Agent"), 120) + "\"";

            if (status >= 500) {
                ACTIVITY.error(line);
            } else if (status >= 400) {
                ACTIVITY.warn(line);
            } else {
                ACTIVITY.info(line);
            }
            MDC.remove("requestId");
        }
    }

    private static String attr(HttpServletRequest request, String name) {
        Object value = request.getAttribute(name);
        return value == null ? "-" : value.toString();
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    /** Removes line breaks (log injection) and limits the length. */
    public static String clean(String value, int max) {
        if (value == null || value.isBlank()) {
            return "-";
        }
        String v = value.replaceAll("[\\r\\n\\t]", "_").replace('"', '\'');
        return v.length() > max ? v.substring(0, max) : v;
    }
}
