package com.sc.common.core;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

public class JwtUtil {
    private final SecretKey key;
    private final long expireHours;

    public JwtUtil(String secret, long expireHours) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expireHours = expireHours;
    }

    public String createToken(Long userId, String username, String realName, String role, Long supplierId) {
        Date now = new Date();
        Date exp = new Date(now.getTime() + expireHours * 3600_000L);
        return Jwts.builder()
                .setSubject(String.valueOf(userId))
                .claim("username", username)
                .claim("realName", realName)
                .claim("role", role)
                .claim("supplierId", supplierId)
                .setIssuedAt(now)
                .setExpiration(exp)
                .signWith(key, SignatureAlgorithm.HS256)
                .compact();
    }

    public Claims parseClaims(String token) {
        return Jwts.parserBuilder().setSigningKey(key).build().parseClaimsJws(token).getBody();
    }

    public LoginUser parseUser(String token) {
        Claims c = parseClaims(token);
        Object sid = c.get("supplierId");
        Long supplierId = sid == null ? null : Long.valueOf(String.valueOf(sid));
        LoginUser u = new LoginUser(
                Long.valueOf(c.getSubject()),
                c.get("username", String.class),
                c.get("realName", String.class),
                c.get("role", String.class),
                supplierId);
        u.setToken(token);
        return u;
    }

    public boolean verify(String token) {
        try {
            parseClaims(token);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
