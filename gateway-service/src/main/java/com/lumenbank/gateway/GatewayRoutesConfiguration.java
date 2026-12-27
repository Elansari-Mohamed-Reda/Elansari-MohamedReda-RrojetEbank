package com.lumenbank.gateway;

import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class GatewayRoutesConfiguration {

    @Bean
    RouteLocator lumenRoutes(RouteLocatorBuilder builder) {
        return builder.routes()
                .route("credit-service", route -> route
                        .path("/api/credit/**")
                        .uri("lb://credit-service"))
                .route("notification-service", route -> route
                        .path("/api/notifications/**")
                        .uri("lb://notification-service"))
                .route("insight-service", route -> route
                        .path("/api/insights/**")
                        .uri("lb://insight-service"))
                .route("telegram-mcp-bot", route -> route
                        .path("/api/bot/**")
                        .uri("lb://telegram-mcp-bot"))
                .build();
    }
}
