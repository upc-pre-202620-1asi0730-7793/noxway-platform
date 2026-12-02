package com.noctiva.noxway.iam.infrastructure.authorization.sfs.configuration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.noctiva.noxway.iam.domain.repositories.AuthSessionRepository;
import com.noctiva.noxway.iam.infrastructure.authorization.sfs.pipeline.BearerAuthorizationRequestFilter;
import com.noctiva.noxway.iam.infrastructure.authorization.sfs.pipeline.UnauthorizedRequestHandlerEntryPoint;
import com.noctiva.noxway.iam.infrastructure.tokens.jwt.BearerTokenService;
import com.noctiva.noxway.profiles.interfaces.acl.ProfileDirectoryFacade;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;

/**
 * Spring Security configuration enforcing stateless JWT Bearer authentication when {@code app.security.enabled=true}.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@ConditionalOnProperty(name = "app.security.enabled", havingValue = "true", matchIfMissing = true)
public class WebSecurityConfiguration {

  private final BearerTokenService tokenService;
  private final AuthSessionRepository authSessionRepository;
  private final ProfileDirectoryFacade profileDirectory;
  private final UnauthorizedRequestHandlerEntryPoint unauthorizedEntryPoint;
  private final ObjectMapper objectMapper;
  private final MessageSource messageSource;

  public WebSecurityConfiguration(
      BearerTokenService tokenService,
      AuthSessionRepository authSessionRepository,
      ProfileDirectoryFacade profileDirectory,
      UnauthorizedRequestHandlerEntryPoint unauthorizedEntryPoint,
      ObjectMapper objectMapper,
      MessageSource messageSource) {
    this.tokenService = tokenService;
    this.authSessionRepository = authSessionRepository;
    this.profileDirectory = profileDirectory;
    this.unauthorizedEntryPoint = unauthorizedEntryPoint;
    this.objectMapper = objectMapper;
    this.messageSource = messageSource;
  }

  @Bean
  public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
    http.csrf(AbstractHttpConfigurer::disable)
        .cors(
            cors ->
                cors.configurationSource(
                    request -> {
                      var configuration = new CorsConfiguration();
                      configuration.setAllowedOriginPatterns(List.of("*"));
                      configuration.setAllowedMethods(
                          List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
                      configuration.setAllowedHeaders(List.of("*"));
                      return configuration;
                    }))
        .exceptionHandling(
            ex ->
                ex.authenticationEntryPoint(unauthorizedEntryPoint)
                    .accessDeniedHandler(accessDeniedHandler()))
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            auth ->
                auth.requestMatchers(HttpMethod.OPTIONS, "/**")
                    .permitAll()
                    .requestMatchers(
                        "/api/v1/auth/status",
                        "/api/v1/auth/sign-in",
                        "/api/v1/auth/sign-up",
                        "/api/v1/auth/sign-out",
                        "/api/v1/auth/password-reset",
                        "/api/v1/auth/password-reset/**",
                        "/swagger-ui/**",
                        "/swagger-ui.html",
                        "/v3/api-docs/**",
                        "/actuator/health")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .addFilterBefore(
            new BearerAuthorizationRequestFilter(
                tokenService, authSessionRepository, profileDirectory),
            UsernamePasswordAuthenticationFilter.class);
    return http.build();
  }

  @Bean
  public AccessDeniedHandler accessDeniedHandler() {
    return (request, response, accessDeniedException) -> {
      Locale locale = request.getLocale() != null ? request.getLocale() : Locale.ENGLISH;
      String title =
          messageSource.getMessage("error.forbidden.title", null, "Access denied", locale);
      String detail =
          messageSource.getMessage(
              "error.forbidden.detail",
              new Object[] {"Insufficient permissions"},
              "You do not have permission to perform this action.",
              locale);
      ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, detail);
      problem.setType(URI.create("https://api.noxway.pe/problems/forbidden"));
      problem.setTitle(title);
      problem.setInstance(URI.create(request.getRequestURI()));
      problem.setProperty("errorKey", "error.forbidden.detail");
      problem.setProperty("timestamp", Instant.now().toString());
      response.setStatus(HttpStatus.FORBIDDEN.value());
      response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
      objectMapper.writeValue(response.getOutputStream(), problem);
    };
  }

  @Bean
  public PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder();
  }
}
