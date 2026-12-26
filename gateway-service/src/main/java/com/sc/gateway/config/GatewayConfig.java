package com.sc.gateway.config;

import com.sc.common.core.JwtUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class GatewayConfig {
    @Bean
    public JwtUtil gatewayJwtUtil(@Value("${security.jwt.secret}") String secret) {
        return new JwtUtil(secret, 12);
    }
}
