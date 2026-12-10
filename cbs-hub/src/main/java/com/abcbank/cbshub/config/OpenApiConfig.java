package com.abcbank.cbshub.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Swagger authorization for the CBS Hub.
 *
 * Login: Hub API key only.
 * Business operations: Hub API key AND MintCore Bearer token.
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI cbsHubOpenAPI() {
        return new OpenAPI().components(new Components()
                .addSecuritySchemes("HubApiKey", new SecurityScheme()
                        .type(SecurityScheme.Type.APIKEY)
                        .in(SecurityScheme.In.HEADER)
                        .name("X-CBS-HUB-KEY")
                        .description("CBS Hub application secret key"))
                .addSecuritySchemes("CBSBearer", new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("MintCore token returned by the Login API. Paste the token only; Swagger adds Bearer.")));
    }

    @Bean
    public OpenApiCustomizer cbsHubOperationSecurity() {
        return openApi -> {
            if (openApi.getPaths() == null) {
                return;
            }
            openApi.getPaths().forEach((path, pathItem) ->
                    pathItem.readOperations().forEach(operation -> {
                        SecurityRequirement requirement = new SecurityRequirement()
                                .addList("HubApiKey");
                        if (!path.toLowerCase().endsWith("/login")) {
                            requirement.addList("CBSBearer");
                        }
                        operation.setSecurity(List.of(requirement));
                    }));
        };
    }
}
