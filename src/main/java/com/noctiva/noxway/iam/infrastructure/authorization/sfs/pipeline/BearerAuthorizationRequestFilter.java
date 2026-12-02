package com.noctiva.noxway.iam.infrastructure.authorization.sfs.pipeline;

import com.noctiva.noxway.iam.domain.model.valueobjects.Actor;
import com.noctiva.noxway.iam.domain.repositories.AuthSessionRepository;
import com.noctiva.noxway.iam.infrastructure.tokens.jwt.BearerTokenService;
import com.noctiva.noxway.profiles.interfaces.acl.ProfileDirectoryFacade;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Validates HTTP Bearer JWT tokens against active, non-revoked {@code AuthSession} records
 * and binds the resolved {@link Actor} into Spring Security's context.
 */
public class BearerAuthorizationRequestFilter extends OncePerRequestFilter {

  private final BearerTokenService tokenService;
  private final AuthSessionRepository authSessionRepository;
  private final ProfileDirectoryFacade profileDirectory;

  public BearerAuthorizationRequestFilter(
      BearerTokenService tokenService,
      AuthSessionRepository authSessionRepository,
      ProfileDirectoryFacade profileDirectory) {
    this.tokenService = tokenService;
    this.authSessionRepository = authSessionRepository;
    this.profileDirectory = profileDirectory;
  }

  @Override
  protected void doFilterInternal(
      @NonNull HttpServletRequest request,
      @NonNull HttpServletResponse response,
      @NonNull FilterChain filterChain)
      throws ServletException, IOException {
    try {
      String token = tokenService.getBearerTokenFrom(request);
      if (token != null) {
        var accountIdOpt = tokenService.extractAccountIdIfValid(token);
        if (accountIdOpt.isPresent()) {
          String tokenHash = tokenService.hashToken(token);
          var sessionOpt = authSessionRepository.findByTokenHash(tokenHash);
          if (sessionOpt.isPresent()) {
            var session = sessionOpt.get();
            if (!session.isRevoked() && session.getExpiresAt().isAfter(Instant.now())) {
              profileDirectory
                  .findById(accountIdOpt.get())
                  .filter(ProfileDirectoryFacade.AccountSummary::active)
                  .ifPresent(
                      account -> {
                        Actor actor = new Actor(account.id(), account.role());
                        var authorities =
                            List.of(new SimpleGrantedAuthority("ROLE_" + account.role()));
                        var authentication =
                            new UsernamePasswordAuthenticationToken(actor, null, authorities);
                        authentication.setDetails(
                            new WebAuthenticationDetailsSource().buildDetails(request));
                        SecurityContextHolder.getContext().setAuthentication(authentication);
                      });
            }
          }
        }
      }
    } catch (Exception ex) {
      SecurityContextHolder.clearContext();
    }
    filterChain.doFilter(request, response);
  }
}
