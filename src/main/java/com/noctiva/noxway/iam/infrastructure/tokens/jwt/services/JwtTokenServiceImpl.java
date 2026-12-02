package com.noctiva.noxway.iam.infrastructure.tokens.jwt.services;

import com.noctiva.noxway.iam.infrastructure.tokens.jwt.BearerTokenService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * HMAC-SHA256 JWT token issuer, validator, and SHA-256 token hasher.
 */
@Service
public class JwtTokenServiceImpl implements BearerTokenService {

  private static final String AUTHORIZATION_HEADER = "Authorization";
  private static final String BEARER_PREFIX = "Bearer ";

  private final SecretKey signingKey;
  private final long expirationDays;

  public JwtTokenServiceImpl(
      @Value("${authorization.jwt.secret:noxway-platform-jwt-hmac-sha256-secret-key-2026-secure-default}")
          String secret,
      @Value("${authorization.jwt.expiration.days:7}") long expirationDays) {
    this.signingKey = buildSigningKey(secret);
    this.expirationDays = Math.max(1L, expirationDays);
  }

  @Override
  public String generateToken(UUID accountId, String role) {
    Instant now = Instant.now();
    Instant expiry = now.plus(expirationDays, ChronoUnit.DAYS);
    return Jwts.builder()
        .id(UUID.randomUUID().toString())
        .subject(accountId.toString())
        .claim("role", role)
        .issuedAt(Date.from(now))
        .expiration(Date.from(expiry))
        .signWith(signingKey)
        .compact();
  }

  @Override
  public Optional<UUID> extractAccountIdIfValid(String token) {
    if (!StringUtils.hasText(token)) {
      return Optional.empty();
    }
    try {
      Claims claims =
          Jwts.parser().verifyWith(signingKey).build().parseSignedClaims(token).getPayload();
      return Optional.of(UUID.fromString(claims.getSubject()));
    } catch (Exception ex) {
      return Optional.empty();
    }
  }

  @Override
  public Instant extractExpiration(String token) {
    Claims claims =
        Jwts.parser().verifyWith(signingKey).build().parseSignedClaims(token).getPayload();
    return claims.getExpiration().toInstant();
  }

  @Override
  public String getBearerTokenFrom(HttpServletRequest request) {
    if (request == null) {
      return null;
    }
    String header = request.getHeader(AUTHORIZATION_HEADER);
    if (StringUtils.hasText(header) && header.startsWith(BEARER_PREFIX)) {
      String token = header.substring(BEARER_PREFIX.length()).trim();
      return StringUtils.hasText(token) ? token : null;
    }
    return null;
  }

  @Override
  public String hashToken(String rawToken) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256")
              .digest((rawToken == null ? "" : rawToken).getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
    }
  }

  private static SecretKey buildSigningKey(String secret) {
    byte[] rawBytes =
        (secret == null ? "" : secret).getBytes(StandardCharsets.UTF_8);
    if (rawBytes.length >= 32) {
      return Keys.hmacShaKeyFor(rawBytes);
    }
    try {
      byte[] derived = MessageDigest.getInstance("SHA-256").digest(rawBytes);
      return Keys.hmacShaKeyFor(derived);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
    }
  }
}
