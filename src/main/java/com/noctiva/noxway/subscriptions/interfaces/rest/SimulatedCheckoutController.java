package com.noctiva.noxway.subscriptions.interfaces.rest;

import com.noctiva.noxway.iam.interfaces.acl.IamContextFacade;
import com.noctiva.noxway.shared.interfaces.rest.transform.ResponseEntityAssembler;
import com.noctiva.noxway.subscriptions.application.internal.commandservices.SimulatedCheckoutService;
import com.noctiva.noxway.subscriptions.application.internal.commandservices.SimulatedCheckoutService.Method;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/subscriptions/simulated-checkout")
public class SimulatedCheckoutController {
  public record CheckoutRequest(@NotNull UUID planId, @NotNull Method method, @NotNull UUID requestId) {}

  private final SimulatedCheckoutService service;
  private final IamContextFacade iam;
  private final ResponseEntityAssembler responses;

  public SimulatedCheckoutController(SimulatedCheckoutService service, IamContextFacade iam,
      ResponseEntityAssembler responses) {
    this.service = service;
    this.iam = iam;
    this.responses = responses;
  }

  @GetMapping
  public Map<String, Boolean> availability() {
    return Map.of("enabled", service.isEnabled());
  }

  @PostMapping
  public ResponseEntity<?> checkout(@Valid @RequestBody CheckoutRequest body,
      HttpServletRequest request, Locale locale) {
    return responses.toOk(service.checkout(iam.resolveCurrentActor().id(), body.planId(),
        body.method(), body.requestId()), receipt -> receipt, request, locale);
  }
}
