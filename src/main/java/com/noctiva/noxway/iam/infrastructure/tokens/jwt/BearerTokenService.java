package com.noctiva.noxway.iam.infrastructure.tokens.jwt;

import com.noctiva.noxway.iam.domain.services.TokenService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;

/**
 * Infrastructure extension of {@link TokenService} for HTTP Bearer JWT extraction,
 * expiration inspection, and deterministic token hashing for session storage.
 */
public interface BearerTokenService extends TokenService {

  Instant extractExpiration(String token);

  String getBearerTokenFrom(HttpServletRequest request);

  String hashToken(String rawToken);
}
