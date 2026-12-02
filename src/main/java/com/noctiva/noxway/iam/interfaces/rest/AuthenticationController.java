package com.noctiva.noxway.iam.interfaces.rest;

import com.noctiva.noxway.iam.application.commands.IamCommands.*;
import com.noctiva.noxway.iam.application.commandservices.IamCommandService;
import com.noctiva.noxway.iam.application.queries.IamQueries.GetSecurityStatusQuery;
import com.noctiva.noxway.iam.application.queryservices.IamQueryService;
import com.noctiva.noxway.iam.infrastructure.tokens.jwt.BearerTokenService;
import com.noctiva.noxway.iam.interfaces.acl.IamContextFacade;
import com.noctiva.noxway.iam.interfaces.rest.resources.ConfirmPasswordResetResource;
import com.noctiva.noxway.iam.interfaces.rest.resources.SecurityStatusResource;
import com.noctiva.noxway.iam.interfaces.rest.resources.SignInResource;
import com.noctiva.noxway.iam.interfaces.rest.resources.SignUpResource;
import com.noctiva.noxway.profiles.interfaces.acl.ProfileDirectoryFacade;
import com.noctiva.noxway.shared.application.result.ApplicationError;
import com.noctiva.noxway.shared.application.result.Result;
import com.noctiva.noxway.shared.interfaces.rest.transform.ResponseEntityAssembler;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.Locale;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * IAM authentication REST controller managing JWT sign-in, sign-up, sign-out,
 * active actor inspection, and password recovery.
 */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication (IAM)", description = "JWT authentication, registration, session management, and password recovery")
public class AuthenticationController {

  private final IamCommandService commandService;
  private final IamQueryService queryService;
  private final BearerTokenService bearerTokenService;
  private final IamContextFacade iamFacade;
  private final ProfileDirectoryFacade profileDirectory;
  private final ResponseEntityAssembler responseAssembler;

  public AuthenticationController(
      IamCommandService commandService,
      IamQueryService queryService,
      BearerTokenService bearerTokenService,
      IamContextFacade iamFacade,
      ProfileDirectoryFacade profileDirectory,
      ResponseEntityAssembler responseAssembler) {
    this.commandService = commandService;
    this.queryService = queryService;
    this.bearerTokenService = bearerTokenService;
    this.iamFacade = iamFacade;
    this.profileDirectory = profileDirectory;
    this.responseAssembler = responseAssembler;
  }

  @GetMapping("/status")
  @Operation(summary = "Get IAM module enforcement status")
  public ResponseEntity<?> status(HttpServletRequest request, Locale locale) {
    return responseAssembler.toOk(
        queryService.handle(new GetSecurityStatusQuery()),
        view -> new SecurityStatusResource(view.securityEnabled(), view.mode(), view.message()),
        request,
        locale);
  }

  @GetMapping("/me")
  @Operation(summary = "Get current authenticated actor summary")
  public ResponseEntity<?> me(HttpServletRequest request, Locale locale) {
    var actor = iamFacade.resolveCurrentActor();
    Result<ProfileDirectoryFacade.AccountSummary, ApplicationError> result =
        profileDirectory
            .findById(actor.id())
            .<Result<ProfileDirectoryFacade.AccountSummary, ApplicationError>>map(Result::success)
            .orElseGet(
                () ->
                    Result.failure(
                        new ApplicationError.NotFoundError(
                            "profiles.account.not_found", "Account profile was not found.")));
    return responseAssembler.toOk(result, summary -> summary, request, locale);
  }

  @PostMapping("/sign-in")
  @Operation(summary = "Authenticate with email and password to receive a JWT access token")
  public ResponseEntity<?> signIn(
      @Valid @RequestBody SignInResource body, HttpServletRequest request, Locale locale) {
    return responseAssembler.toOk(
        commandService.handle(new SignInCommand(body.email(), body.password())),
        v -> v,
        request,
        locale);
  }

  @PostMapping("/sign-up")
  @Operation(summary = "Register a new worker or trusted contact account and issue a JWT token")
  public ResponseEntity<?> signUp(
      @Valid @RequestBody SignUpResource body, HttpServletRequest request, Locale locale) {
    return responseAssembler.toCreated(
        commandService.handle(
            new SignUpCommand(
                body.email(),
                body.password(),
                body.fullName(),
                body.phone(),
                body.role(),
                body.shiftType(),
                body.shiftStart(),
                body.shiftEnd(),
                body.timeZone())),
        v -> v,
        v -> URI.create("/api/v1/accounts/" + v.accountId()),
        request,
        locale);
  }

  @PostMapping("/sign-out")
  @Operation(summary = "Revoke the active Bearer JWT session")
  public ResponseEntity<?> signOut(HttpServletRequest request, Locale locale) {
    String token = bearerTokenService.getBearerTokenFrom(request);
    return responseAssembler.toNoContent(
        commandService.handle(new SignOutCommand(token == null ? "" : token)), request, locale);
  }

  @PostMapping("/password-reset")
  @Operation(summary = "Request a single-use password reset token")
  public ResponseEntity<?> passwordReset(
      @RequestParam String email, HttpServletRequest request, Locale locale) {
    return responseAssembler.toOk(
        commandService.handle(new RequestPasswordResetCommand(email)),
        v -> v,
        request,
        locale);
  }

  @PostMapping("/password-reset/confirm")
  @Operation(summary = "Confirm password reset with token and new password")
  public ResponseEntity<?> confirmPasswordReset(
      @Valid @RequestBody ConfirmPasswordResetResource body,
      HttpServletRequest request,
      Locale locale) {
    return responseAssembler.toNoContent(
        commandService.handle(new ConfirmPasswordResetCommand(body.token(), body.newPassword())),
        request,
        locale);
  }
}
