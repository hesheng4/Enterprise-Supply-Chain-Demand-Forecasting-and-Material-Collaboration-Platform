package com.sc.common.web.config;

import com.sc.common.core.JwtUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

@Configuration
public class SecurityBeansConfig {
    @Bean
    public JwtUtil jwtUtil(@Value("${security.jwt.secret}") String secret,
                           @Value("${security.jwt.expire-hours:12}") long expireHours) {
        return new JwtUtil(secret, expireHours);
    }

    @Bean
    public BCryptPasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
