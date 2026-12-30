package com.abcbank.portal.config;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/** Single place that decides which URLs belong to the control panel (portal). */
public final class PortalPaths {

    public static final String PREFIX = "/api/v1";

    private static final List<String> ROOTS = List.of(
            "/user-management", "/settings", "/request-handling", "/mobile-requests",
            "/mobile-utilities", "/dashboard", "/banks", "/branches", "/themes", "/logs",
            "/account-verification",
            "/auth/login", "/auth/verify-otp", "/auth/resend-otp", "/auth/refresh",
            "/auth/logout", "/auth/profile", "/auth/change-password", "/auth/verify-session");

    private static final Pattern ERROR_URI = Pattern.compile(
            "^" + PREFIX + "(" + String.join("|", ROOTS) + ")(/.*)?$");

    private static final List<RequestMatcher> MATCHERS = ROOTS.stream()
            .flatMap(r -> Arrays.stream(new String[] { PREFIX + r, PREFIX + r + "/**" }))
            .map(p -> (RequestMatcher) PathPatternRequestMatcher.withDefaults().matcher(p))
            .toList();

    private PortalPaths() {
    }

    public static boolean isPortal(HttpServletRequest request) {
        // On the /error dispatch, decide by the URL that originally failed.
        if (request.getDispatcherType() == DispatcherType.ERROR) {
            Object uri = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
            return uri != null && ERROR_URI.matcher(
                    uri.toString().substring(request.getContextPath().length())).matches();
        }
        return MATCHERS.stream().anyMatch(m -> m.matches(request));
    }

    /** Path without the /api/v1 prefix, for example /auth/login. */
    public static String relative(HttpServletRequest request) {
        String info = request.getPathInfo();
        String path = request.getServletPath() + (info == null ? "" : info);
        return path.startsWith(PREFIX + "/") ? path.substring(PREFIX.length()) : path;
    }
}
