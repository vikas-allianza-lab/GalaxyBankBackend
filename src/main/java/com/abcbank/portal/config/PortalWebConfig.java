package com.abcbank.portal.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerTypePredicate;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Replaces the old server.servlet.context-path=/api/v1 for portal controllers only. */
@Configuration
public class PortalWebConfig implements WebMvcConfigurer {
    @Override
    public void configurePathMatch(PathMatchConfigurer configurer) {
        configurer.addPathPrefix(PortalPaths.PREFIX,
                HandlerTypePredicate.forBasePackage("com.abcbank.portal"));
    }
}
