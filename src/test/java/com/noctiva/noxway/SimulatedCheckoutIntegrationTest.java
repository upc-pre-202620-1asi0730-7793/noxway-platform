package com.noctiva.noxway;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.noctiva.noxway.iam.domain.model.aggregates.AuthSession;
import com.noctiva.noxway.iam.domain.repositories.AuthSessionRepository;
import com.noctiva.noxway.iam.infrastructure.tokens.jwt.BearerTokenService;
import com.noctiva.noxway.profiles.interfaces.acl.ProfileDirectoryFacade;
import com.noctiva.noxway.shared.infrastructure.configuration.BootstrapData;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

@SpringBootTest(properties = "app.payments.simulation-enabled=true")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SimulatedCheckoutIntegrationTest {

  private static final String WORKER_PRIMARY = BootstrapData.WORKER_PRIMARY_ID.toString();
  private static final String WORKER_SECONDARY = BootstrapData.WORKER_SECONDARY_ID.toString();
  private static final String CONTACT_PRIMARY = BootstrapData.CONTACT_PRIMARY_ID.toString();
  private static final String CONTACT_SECONDARY = BootstrapData.CONTACT_SECONDARY_ID.toString();
  private static final String ADMIN = BootstrapData.ADMIN_ID.toString();

  private final Map<String, String> tokenCache = new ConcurrentHashMap<>();

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @Autowired BearerTokenService tokenService;
  @Autowired AuthSessionRepository authSessionRepository;
  @Autowired ProfileDirectoryFacade profileDirectory;

  private String tokenFor(String actorId) {
    return tokenCache.computeIfAbsent(
        actorId,
        id -> {
          UUID accountUuid = UUID.fromString(id);
          String role =
              profileDirectory
                  .findById(accountUuid)
                  .map(ProfileDirectoryFacade.AccountSummary::role)
                  .orElse("WORKER");
          String jwt = tokenService.generateToken(accountUuid, role);
          authSessionRepository.save(
              AuthSession.create(
                  accountUuid,
                  tokenService.hashToken(jwt),
                  tokenService.extractExpiration(jwt)));
          return jwt;
        });
  }

  private JsonNode call(String method, String path, String actorId, Object body, int expected)
      throws Exception {
    return callWithToken(
        method, path, actorId != null ? tokenFor(actorId) : null, null, body, expected);
  }

  private JsonNode callWithToken(
      String method,
      String path,
      String bearerToken,
      String acceptLang,
      Object body,
      int expected)
      throws Exception {
    var req =
        MockMvcRequestBuilders.request(HttpMethod.valueOf(method), path)
            .contentType(MediaType.APPLICATION_JSON);
    if (bearerToken != null && !bearerToken.isBlank()) {
      req.header("Authorization", "Bearer " + bearerToken);
    }
    if (acceptLang != null) {
      req.header("Accept-Language", acceptLang);
    }
    if (body != null) {
      req.content(json.writeValueAsString(body));
    }
    var result = mvc.perform(req).andReturn();
    String text = result.getResponse().getContentAsString();
    assertEquals(
        expected,
        result.getResponse().getStatus(),
        method + " " + path + ": " + text);
    return text.isBlank() ? json.createObjectNode() : json.readTree(text);
  }

  private String createAccount(String role) throws Exception {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    var body =
        role.equals("WORKER")
            ? Map.of(
                "email", "w-" + suffix + "@noxway.test",
                "password", "NoxwayTest!2026",
                "fullName", "Worker " + suffix,
                "phone", "+51988112233",
                "role", "WORKER",
                "shiftType", "NIGHT",
                "shiftStart", "22:00",
                "shiftEnd", "06:00",
                "timeZone", "America/Lima")
            : Map.of(
                "email", "c-" + suffix + "@noxway.test",
                "password", "NoxwayTest!2026",
                "fullName", "Contact " + suffix,
                "phone", "+51988445566",
                "role", "TRUSTED_CONTACT",
                "timeZone", "America/Lima");
    JsonNode res = callWithToken("POST", "/api/v1/auth/sign-up", null, null, body, 201);
    String accountId = res.get("accountId").asText();
    tokenCache.put(accountId, res.get("accessToken").asText());
    return accountId;
  }

  private String planId(String actor, String code) throws Exception {
    for (var plan : call("GET", "/api/v1/plans", actor, null, 200))
      if (code.equals(plan.get("code").asText())) return plan.get("id").asText();
    throw new AssertionError("Missing plan " + code);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"YAPE", "PLIN", "CARD"})
  void purchaseActivatesFamilyPlanAndPersistsSimulatedReceipt(String method) throws Exception {
    String actor = createAccount("WORKER");
    String plan = planId(actor, "FAMILY_CREW");
    assertTrue(call("GET", "/api/v1/subscriptions/simulated-checkout", actor, null, 200).get("enabled").asBoolean());
    call("POST", "/api/v1/subscriptions/simulated-checkout", actor,
        Map.of("planId", plan, "method", method, "requestId", UUID.randomUUID().toString(), "amount", 0), 400);
    var body = Map.of("planId", plan, "method", method, "requestId", UUID.randomUUID().toString());
    var receipt = call("POST", "/api/v1/subscriptions/simulated-checkout", actor, body, 200);
    assertEquals(25, receipt.get("amount").asInt());
    assertEquals(method, receipt.get("method").asText());
    assertTrue(receipt.get("reference").asText().startsWith("SIM-" + method + "-"));
    var again = call("POST", "/api/v1/subscriptions/simulated-checkout", actor, body, 200);
    assertEquals(receipt, again);
    var subs = call("GET", "/api/v1/subscriptions", actor, null, 200);
    assertEquals(1, subs.size());
    assertEquals("ACTIVE", subs.get(0).get("status").asText());
    assertEquals(5, subs.get(0).get("maxWorkers").asInt());
    var payments = call("GET", "/api/v1/payments", actor, null, 200).get("items");
    assertEquals(1, payments.size());
    assertEquals("CONFIRMED", payments.get(0).get("status").asText());
    // Active family entitlement can invite a member immediately.
    call("POST", "/api/v1/subscriptions/" + receipt.get("subscriptionId").asText() + "/members", actor,
        Map.of("workerEmail", "carlos.mendoza@noxway.pe"), 201);
  }

  @Test
  void rejectsInvalidRequestsAndRequiresAuthentication() throws Exception {
    String actor = createAccount("WORKER");
    String plan = planId(actor, "FAMILY_CREW");
    var body = Map.of("planId", plan, "method", "YAPE", "requestId", UUID.randomUUID().toString());
    call("POST", "/api/v1/subscriptions/simulated-checkout", null, body, 401);
    call("POST", "/api/v1/subscriptions/simulated-checkout", actor,
        Map.of("planId", plan, "method", "CASH", "requestId", UUID.randomUUID().toString()), 400);
    call("POST", "/api/v1/subscriptions/simulated-checkout", actor, Map.of("planId", plan), 400);
    String contact = createAccount("TRUSTED_CONTACT");
    call("POST", "/api/v1/subscriptions/simulated-checkout", contact, body, 403);
    assertEquals(0, call("GET", "/api/v1/subscriptions", actor, null, 200).size());
  }

  @Test
  void preventsConflictingPurchasesAndDoesNotReactivateCancelledPlan() throws Exception {
    String actor = createAccount("WORKER");
    String plan = planId(actor, "FAMILY_CREW");
    String requestId = UUID.randomUUID().toString();
    var body = Map.of("planId", plan, "method", "YAPE", "requestId", requestId);
    var receipt = call("POST", "/api/v1/subscriptions/simulated-checkout", actor, body, 200);
    call("POST", "/api/v1/subscriptions/simulated-checkout", actor,
        Map.of("planId", plan, "method", "PLIN", "requestId", requestId), 409);
    call("POST", "/api/v1/subscriptions/simulated-checkout", actor,
        Map.of("planId", planId(actor, "SENTINEL_PRO"), "method", "CARD", "requestId", UUID.randomUUID().toString()), 409);
    call("POST", "/api/v1/subscriptions/" + receipt.get("subscriptionId").asText() + "/cancel", actor, Map.of(), 200);
    call("POST", "/api/v1/subscriptions/simulated-checkout", actor, body, 409);
    assertEquals("CANCELLED", call("GET", "/api/v1/subscriptions", actor, null, 200).get(0).get("status").asText());
  }

  @Test
  void serializesConcurrentCheckoutRetries() throws Exception {
    String actor = createAccount("WORKER");
    var body = Map.of("planId", planId(actor, "FAMILY_CREW"), "method", "CARD", "requestId", UUID.randomUUID().toString());
    try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      var start = new java.util.concurrent.CountDownLatch(1);
      java.util.concurrent.Callable<JsonNode> purchase = () -> {
        start.await();
        return call("POST", "/api/v1/subscriptions/simulated-checkout", actor, body, 200);
      };
      var first = executor.submit(purchase);
      var second = executor.submit(purchase);
      start.countDown();
      assertEquals(first.get(10, java.util.concurrent.TimeUnit.SECONDS), second.get(10, java.util.concurrent.TimeUnit.SECONDS));
    }
    assertEquals(1, call("GET", "/api/v1/payments", actor, null, 200).get("items").size());
  }
}
