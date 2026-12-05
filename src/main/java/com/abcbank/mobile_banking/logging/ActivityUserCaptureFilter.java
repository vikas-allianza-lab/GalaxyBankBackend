package com.abcbank.mobile_banking.logging;

import java.io.IOException;
import java.util.stream.Collectors;

import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Runs AFTER Spring Security (order 0 > security's -100) and only copies the
 * logged-in user and role into request attributes so {@link ActivityLogFilter}
 * can print them when the request finishes.
 */
@Component
@Order(0)
public class ActivityUserCaptureFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated()
                && !(auth instanceof AnonymousAuthenticationToken)) {
            request.setAttribute(ActivityLogFilter.USER_ATTR, auth.getName());
            request.setAttribute(ActivityLogFilter.ROLE_ATTR,
                    auth.getAuthorities().stream()
                            .map(GrantedAuthority::getAuthority)
                            .filter(a -> a.startsWith("ROLE_"))
                            .collect(Collectors.joining(",")));
        }
        chain.doFilter(request, response);
    }
}
