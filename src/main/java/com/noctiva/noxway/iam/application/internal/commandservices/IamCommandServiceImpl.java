package com.noctiva.noxway.iam.application.internal.commandservices;

import com.noctiva.noxway.iam.application.commands.IamCommands.*;
import com.noctiva.noxway.iam.application.commandservices.IamCommandService;
import com.noctiva.noxway.iam.domain.model.aggregates.AuthSession;
import com.noctiva.noxway.iam.domain.model.aggregates.PasswordReset;
import com.noctiva.noxway.iam.domain.repositories.AuthSessionRepository;
import com.noctiva.noxway.iam.domain.repositories.PasswordResetRepository;
import com.noctiva.noxway.iam.domain.services.HashingService;
import com.noctiva.noxway.iam.infrastructure.tokens.jwt.BearerTokenService;
import com.noctiva.noxway.profiles.interfaces.acl.ProfileDirectoryFacade;
import com.noctiva.noxway.shared.application.result.ApplicationError;
import com.noctiva.noxway.shared.application.result.Result;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Application command service implementing JWT authentication, BCrypt password verification,
 * persisted session revocation, and single-use password reset tokens.
 */
@Service
@Transactional
public class IamCommandServiceImpl implements IamCommandService {

  private final ProfileDirectoryFacade profileDirectory;
  private final HashingService hashingService;
  private final BearerTokenService tokenService;
  private final AuthSessionRepository authSessionRepository;
  private final PasswordResetRepository passwordResetRepository;

  public IamCommandServiceImpl(
      ProfileDirectoryFacade profileDirectory,
      HashingService hashingService,
      BearerTokenService tokenService,
      AuthSessionRepository authSessionRepository,
      PasswordResetRepository passwordResetRepository) {
    this.profileDirectory = profileDirectory;
    this.hashingService = hashingService;
    this.tokenService = tokenService;
    this.authSessionRepository = authSessionRepository;
    this.passwordResetRepository = passwordResetRepository;
  }

  @Override
  public Result<AuthenticatedSessionView, ApplicationError> handle(SignInCommand command) {
    if (command.email() == null
        || command.email().isBlank()
        || command.password() == null
        || command.password().isBlank()) {
      return Result.failure(
          new ApplicationError.UnauthorizedError(
              "iam.invalid_credentials", "Invalid email or password."));
    }
    var credsOpt = profileDirectory.findCredentialsByEmail(command.email());
    if (credsOpt.isEmpty()) {
      return Result.failure(
          new ApplicationError.UnauthorizedError(
              "iam.invalid_credentials", "Invalid email or password."));
    }
    var creds = credsOpt.get();
    if (!creds.active()
        || creds.passwordHash() == null
        || creds.passwordHash().startsWith("{noop}")
        || !hashingService.matches(command.password(), creds.passwordHash())) {
      return Result.failure(
          new ApplicationError.UnauthorizedError(
              "iam.invalid_credentials", "Invalid email or password."));
    }
    String jwt = issueAndStoreSession(creds.id(), creds.role());
    return Result.success(
        new AuthenticatedSessionView(
            creds.id(), creds.email(), creds.fullName(), creds.role(), jwt));
  }

  @Override
  public Result<RegisteredIdentityView, ApplicationError> handle(SignUpCommand command) {
    if (command.password() == null
        || command.password().length() < 8
        || command.password().getBytes(StandardCharsets.UTF_8).length > 72) {
      return Result.failure(
          new ApplicationError.ValidationError(
              "Password must be between 8 characters and 72 UTF-8 bytes"));
    }
    String encodedPassword = hashingService.encode(command.password());
    var registeredResult =
        profileDirectory.registerAccount(
            command.email(),
            encodedPassword,
            command.fullName(),
            command.phone(),
            command.role(),
            command.shiftType(),
            command.shiftStart(),
            command.shiftEnd(),
            command.timeZone());

    return registeredResult.fold(
        summary -> {
          String jwt = issueAndStoreSession(summary.id(), summary.role());
          return Result.success(
              new RegisteredIdentityView(
                  summary.id(), summary.email(), summary.fullName(), summary.role(), jwt));
        },
        Result::failure);
  }

  @Override
  public Result<Void, ApplicationError> handle(SignOutCommand command) {
    if (command.token() != null && !command.token().isBlank()) {
      String tokenHash = tokenService.hashToken(command.token());
      authSessionRepository
          .findByTokenHash(tokenHash)
          .ifPresent(
              session -> {
                if (!session.isRevoked()) {
                  session.revoke();
                  authSessionRepository.save(session);
                }
              });
    }
    return Result.success(null);
  }

  @Override
  public Result<PasswordResetIssuedView, ApplicationError> handle(
      RequestPasswordResetCommand command) {
    String normalizedEmail =
        command.email() == null ? "" : command.email().trim().toLowerCase(Locale.ROOT);
    var accountOpt =
        profileDirectory
            .findByEmail(normalizedEmail)
            .filter(ProfileDirectoryFacade.AccountSummary::active);
    if (accountOpt.isEmpty()) {
      return Result.success(
          new PasswordResetIssuedView(
              "If the email is registered, a password reset token has been generated.", null));
    }
    String rawResetToken = UUID.randomUUID().toString();
    String tokenHash = tokenService.hashToken(rawResetToken);
    PasswordReset reset =
        PasswordReset.create(
            accountOpt.get().id(), tokenHash, Instant.now().plus(Duration.ofMinutes(30)));
    passwordResetRepository.save(reset);
    return Result.success(
        new PasswordResetIssuedView(
            "Password reset token generated (valid for 30 minutes).", rawResetToken));
  }

  @Override
  public Result<Void, ApplicationError> handle(ConfirmPasswordResetCommand command) {
    if (command.token() == null
        || command.token().isBlank()
        || command.newPassword() == null
        || command.newPassword().length() < 8
        || command.newPassword().getBytes(StandardCharsets.UTF_8).length > 72) {
      return Result.failure(
          new ApplicationError.ValidationError(
              "iam.reset_token_invalid", "Password reset token is invalid or expired."));
    }
    String tokenHash = tokenService.hashToken(command.token().trim());
    var resetOpt = passwordResetRepository.findByTokenHash(tokenHash);
    if (resetOpt.isEmpty()) {
      return Result.failure(
          new ApplicationError.ValidationError(
              "iam.reset_token_invalid", "Password reset token is invalid or expired."));
    }
    PasswordReset reset = resetOpt.get();
    if (reset.isUsed() || !reset.getExpiresAt().isAfter(Instant.now())) {
      return Result.failure(
          new ApplicationError.ValidationError(
              "iam.reset_token_invalid", "Password reset token is invalid or expired."));
    }
    String encoded = hashingService.encode(command.newPassword());
    if (!profileDirectory.updatePasswordHash(reset.getAccountId(), encoded)) {
      return Result.failure(
          new ApplicationError.NotFoundError(
              "profiles.account.not_found", "Account profile was not found."));
    }
    reset.markUsed();
    passwordResetRepository.save(reset);
    for (AuthSession session : authSessionRepository.findByAccountId(reset.getAccountId())) {
      if (!session.isRevoked()) {
        session.revoke();
        authSessionRepository.save(session);
      }
    }
    return Result.success(null);
  }

  private String issueAndStoreSession(UUID accountId, String role) {
    String jwt = tokenService.generateToken(accountId, role);
    String tokenHash = tokenService.hashToken(jwt);
    Instant expiresAt = tokenService.extractExpiration(jwt);
    authSessionRepository.save(AuthSession.create(accountId, tokenHash, expiresAt));
    return jwt;
  }
}
