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

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NoxwayPlatformIntegrationTest {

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

  @Test
  void simulatedCheckoutIsDisabledByDefault() throws Exception {
    assertFalse(call("GET", "/api/v1/subscriptions/simulated-checkout", WORKER_PRIMARY, null, 200).get("enabled").asBoolean());
    call("POST", "/api/v1/subscriptions/simulated-checkout", WORKER_PRIMARY,
        Map.of("planId", UUID.randomUUID().toString(), "method", "YAPE", "requestId", UUID.randomUUID().toString()), 403);
  }

  @Test
  void iamSignUpSignInBearerEnforcementAndSignOutLifecycle() throws Exception {
    JsonNode status = callWithToken("GET", "/api/v1/auth/status", null, null, null, 200);
    assertTrue(status.get("securityEnabled").asBoolean());
    assertEquals("ENFORCED", status.get("mode").asText());

    // Protected route rejects unauthenticated access with 401
    callWithToken("GET", "/api/v1/accounts/me", null, "en", null, 401);

    // Demo worker seeded with BCrypt password can sign in
    JsonNode demoSignIn =
        callWithToken(
            "POST",
            "/api/v1/auth/sign-in",
            null,
            "es",
            Map.of("email", "jorge.huaman@noxway.pe", "password", "NoxwayPreview!2026"),
            200);
    assertEquals(WORKER_PRIMARY, demoSignIn.get("accountId").asText());
    assertFalse(demoSignIn.get("accessToken").asText().isBlank());

    // Wrong password returns localized 401 RFC 9457 ProblemDetail
    JsonNode badSignIn =
        callWithToken(
            "POST",
            "/api/v1/auth/sign-in",
            null,
            "es",
            Map.of("email", "jorge.huaman@noxway.pe", "password", "WrongPassword123"),
            401);
    assertEquals("https://api.noxway.pe/problems/unauthorized", badSignIn.get("type").asText());

    // Sign-up creates user, returns JWT, and duplicate email fails with 409
    String email = "iam-" + UUID.randomUUID().toString().substring(0, 6) + "@noxway.pe";
    var signUpPayload =
        Map.of(
            "email", email,
            "password", "NoxwayPass!2026",
            "fullName", "Elena Vargas",
            "phone", "+51999777666",
            "role", "WORKER",
            "shiftType", "NIGHT",
            "shiftStart", "22:00",
            "shiftEnd", "06:00",
            "timeZone", "America/Lima");
    JsonNode signedUp =
        callWithToken("POST", "/api/v1/auth/sign-up", null, null, signUpPayload, 201);
    String token = signedUp.get("accessToken").asText();
    assertFalse(token.isBlank());
    callWithToken("POST", "/api/v1/auth/sign-up", null, null, signUpPayload, 409);

    // JWT authenticates /api/v1/accounts/me and /api/v1/auth/me
    JsonNode me = callWithToken("GET", "/api/v1/accounts/me", token, null, null, 200);
    assertEquals(email, me.get("email").asText());
    JsonNode authMe = callWithToken("GET", "/api/v1/auth/me", token, null, null, 200);
    assertEquals("WORKER", authMe.get("role").asText());

    // Sign-out revokes session so token is rejected afterwards
    callWithToken("POST", "/api/v1/auth/sign-out", token, null, null, 204);
    callWithToken("GET", "/api/v1/accounts/me", token, null, null, 401);

    // Password reset flow updates credentials
    JsonNode resetIssued =
        callWithToken(
            "POST", "/api/v1/auth/password-reset?email=" + email, null, null, null, 200);
    String resetToken = resetIssued.get("resetToken").asText();
    assertFalse(resetToken.isBlank());
    callWithToken(
        "POST",
        "/api/v1/auth/password-reset/confirm",
        null,
        null,
        Map.of("token", resetToken, "newPassword", "NewNoxwayPass!2026"),
        204);
    callWithToken(
        "POST",
        "/api/v1/auth/sign-in",
        null,
        null,
        Map.of("email", email, "password", "NewNoxwayPass!2026"),
        200);
  }

  @Test
  void profilesTrustLinksAndPlanContactAllowanceLifecycle() throws Exception {
    JsonNode defaultMe = call("GET", "/api/v1/accounts/me", WORKER_PRIMARY, null, 200);
    assertEquals(WORKER_PRIMARY, defaultMe.get("id").asText());
    assertEquals("jorge.huaman@noxway.pe", defaultMe.get("email").asText());

    JsonNode updated =
        call(
            "PUT",
            "/api/v1/accounts/me",
            WORKER_PRIMARY,
            Map.of(
                "fullName", "Jorge Luis Huam\u00e1n (Verificado)",
                "phone", "+51987654321",
                "shiftType", "NIGHT",
                "shiftStart", "22:00",
                "shiftEnd", "06:00",
                "timeZone", "America/Lima"),
            200);
    assertEquals("Jorge Luis Huam\u00e1n (Verificado)", updated.get("fullName").asText());

    call(
        "PUT",
        "/api/v1/accounts/me/notification-preferences",
        CONTACT_PRIMARY,
        Map.of(
            "channel", "WHATSAPP",
            "enabled", true,
            "priorityStart", "20:00",
            "priorityEnd", "08:00",
            "timeZone", "America/Lima"),
        200);

    // Essential plan allows 1 contact; WORKER_PRIMARY already has CONTACT_PRIMARY active
    call(
        "POST",
        "/api/v1/trust-links",
        WORKER_PRIMARY,
        Map.of("contactEmail", "miguel.quispe@noxway.pe"),
        422);

    // Fresh worker + contact can invite -> reject -> re-invite -> accept -> revoke
    String workerId = createAccount("WORKER");
    String contactEmail = "tc-" + UUID.randomUUID().toString().substring(0, 6) + "@noxway.test";
    JsonNode contactSignUp =
        callWithToken(
            "POST",
            "/api/v1/auth/sign-up",
            null,
            null,
            Map.of(
                "email", contactEmail,
                "password", "NoxwayTest!2026",
                "fullName", "Nuevo Contacto",
                "phone", "+51988000111",
                "role", "TRUSTED_CONTACT",
                "timeZone", "America/Lima"),
            201);
    String contactId = contactSignUp.get("accountId").asText();
    tokenCache.put(contactId, contactSignUp.get("accessToken").asText());

    JsonNode invited =
        call("POST", "/api/v1/trust-links", workerId, Map.of("contactEmail", contactEmail), 201);
    String linkId = invited.get("id").asText();
    assertEquals("PENDING", invited.get("status").asText());

    JsonNode rejected = call("POST", "/api/v1/trust-links/" + linkId + "/reject", contactId, null, 200);
    assertEquals("REJECTED", rejected.get("status").asText());

    JsonNode reInvited =
        call("POST", "/api/v1/trust-links", workerId, Map.of("contactEmail", contactEmail), 201);
    String newLinkId = reInvited.get("id").asText();
    JsonNode accepted = call("POST", "/api/v1/trust-links/" + newLinkId + "/accept", contactId, null, 200);
    assertEquals("ACTIVE", accepted.get("status").asText());

    call("DELETE", "/api/v1/trust-links/" + newLinkId, workerId, null, 204);
    JsonNode reInvitedAfterRevoke =
        call("POST", "/api/v1/trust-links", workerId, Map.of("contactEmail", contactEmail), 201);
    assertEquals("PENDING", reInvitedAfterRevoke.get("status").asText());
  }

  @Test
  void subscriptionsOfflinePaymentsReferralsBenefitsAndFamilyCrew() throws Exception {
    JsonNode plans = call("GET", "/api/v1/plans", WORKER_PRIMARY, null, 200);
    String proPlanId = null;
    for (JsonNode p : plans) {
      if ("SENTINEL_PRO".equals(p.get("code").asText())) {
        proPlanId = p.get("id").asText();
      }
    }
    assertNotNull(proPlanId);

    String workerA = createAccount("WORKER");
    String workerB = createAccount("WORKER");

    String refCode = call("GET", "/api/v1/referral-code", workerB, null, 200).get("code").asText();
    call("POST", "/api/v1/referrals", workerA, Map.of("code", refCode), 201);

    JsonNode subA = call("POST", "/api/v1/subscriptions", workerA, Map.of("planId", proPlanId), 201);
    assertEquals("PENDING_PAYMENT", subA.get("status").asText());

    JsonNode paymentsA = call("GET", "/api/v1/payments", workerA, null, 200).get("items");
    assertFalse(paymentsA.isEmpty());
    String paymentId = paymentsA.get(0).get("id").asText();

    String uniqueReceipt = "YAPE-" + UUID.randomUUID().toString().substring(0, 8);
    JsonNode confirmed =
        call(
            "POST",
            "/api/v1/payments/" + paymentId + "/confirm-offline",
            ADMIN,
            Map.of("reference", uniqueReceipt),
            200);
    assertEquals("CONFIRMED", confirmed.get("status").asText());

    // Duplicate receipt reference rejected on second worker payment
    JsonNode subB = call("POST", "/api/v1/subscriptions", workerB, Map.of("planId", proPlanId), 201);
    assertEquals("PENDING_PAYMENT", subB.get("status").asText());
    String paymentBId = call("GET", "/api/v1/payments", workerB, null, 200).get("items").get(0).get("id").asText();
    call(
        "POST",
        "/api/v1/payments/" + paymentBId + "/confirm-offline",
        ADMIN,
        Map.of("reference", uniqueReceipt),
        409);

    // Referral reward triggered on workerA's first confirmed payment -> workerB can redeem it
    JsonNode rewardsB = call("GET", "/api/v1/referral-rewards", workerB, null, 200);
    assertEquals(1, rewardsB.size());
    String rewardId = rewardsB.get(0).get("id").asText();
    JsonNode redeemed = call("POST", "/api/v1/referral-rewards/" + rewardId + "/redeem", workerB, null, 200);
    assertEquals("REDEEMED", redeemed.get("status").asText());

    // Collective benefit claim requires SENTINEL_PRO -> workerA succeeds, fresh essential worker fails
    JsonNode benefits = call("GET", "/api/v1/benefits", workerA, null, 200);
    String proBenefitId = null;
    for (JsonNode b : benefits) {
      if ("SENTINEL_PRO".equals(b.get("planCode").asText())) {
        proBenefitId = b.get("id").asText();
        break;
      }
    }
    assertNotNull(proBenefitId);
    JsonNode claim = call("POST", "/api/v1/benefits/" + proBenefitId + "/claims", workerA, null, 201);
    assertTrue(claim.get("code").asText().startsWith("NOX-"));

    String essentialWorker = createAccount("WORKER");
    call("POST", "/api/v1/benefits/" + proBenefitId + "/claims", essentialWorker, null, 422);

    // Ownership guard on subscription cancel
    call("POST", "/api/v1/subscriptions/" + subA.get("id").asText() + "/cancel", workerB, null, 403);

    // WORKER_PRIMARY accepts seeded FAMILY_CREW invitation from WORKER_SECONDARY
    JsonNode invitations = call("GET", "/api/v1/subscription-invitations", WORKER_PRIMARY, null, 200);
    assertFalse(invitations.isEmpty());
    String invitationId = invitations.get(0).get("id").asText();
    JsonNode acceptedInvite =
        call("POST", "/api/v1/subscription-invitations/" + invitationId + "/accept", WORKER_PRIMARY, null, 200);
    assertEquals("ACCEPTED", acceptedInvite.get("status").asText());
  }

  @Test
  void communityModerationAndCommutingCompanionLiveFlowWithThreeSeverityPoliceDispatch() throws Exception {
    // 1. Community submission -> Moderation -> Voting
    JsonNode submittedService =
        call(
            "POST",
            "/api/v1/community/services",
            WORKER_PRIMARY,
            Map.of(
                "name", "Grifo 24h Surquillo Test",
                "type", "GAS_STATION",
                "latitude", -12.111,
                "longitude", -77.019,
                "timeZone", "America/Lima",
                "openingHours",
                java.util.List.of(
                    Map.of(
                        "dayOfWeek", 1,
                        "opensAt", "00:00",
                        "closesAt", "00:00",
                        "closesNextDay", false,
                        "is24Hours", true))),
            201);
    String serviceId = submittedService.get("id").asText();
    assertEquals("PENDING", submittedService.get("status").asText());

    // Cannot vote on PENDING service
    call(
        "PUT",
        "/api/v1/community/services/" + serviceId + "/vote",
        WORKER_SECONDARY,
        Map.of("direction", 1),
        422);

    // Moderator approves service in queue
    JsonNode pendingReports = call("GET", "/api/v1/moderation/reports?status=PENDING", ADMIN, null, 200).get("items");
    String serviceReportId = null;
    for (JsonNode r : pendingReports) {
      if (serviceId.equals(r.get("targetId").asText())) {
        serviceReportId = r.get("id").asText();
        break;
      }
    }
    assertNotNull(serviceReportId);
    call(
        "POST",
        "/api/v1/moderation/reports/" + serviceReportId + "/decision",
        ADMIN,
        Map.of("decision", "APPROVE", "notes", "Verified by integration test"),
        200);
    JsonNode actions =
        call("GET", "/api/v1/moderation/reports/" + serviceReportId + "/actions", ADMIN, null, 200);
    assertEquals(1, actions.size());

    JsonNode voted =
        call(
            "PUT",
            "/api/v1/community/services/" + serviceId + "/vote",
            WORKER_SECONDARY,
            Map.of("direction", 1),
            200);
    assertEquals(1, voted.get("direction").asInt());
    JsonNode refreshedService =
        call("GET", "/api/v1/community/services/" + serviceId, WORKER_SECONDARY, null, 200);
    assertEquals(1, refreshedService.get("trustScore").asInt());
    assertEquals(1, refreshedService.get("myVote").asInt());

    // Retracting vote with direction 0 removes the vote cleanly
    JsonNode retracted =
        call(
            "PUT",
            "/api/v1/community/services/" + serviceId + "/vote",
            WORKER_SECONDARY,
            Map.of("direction", 0),
            200);
    assertEquals(0, retracted.get("direction").asInt());
    JsonNode afterRetract =
        call("GET", "/api/v1/community/services/" + serviceId, WORKER_SECONDARY, null, 200);
    assertEquals(0, afterRetract.get("trustScore").asInt());
    assertEquals(0, afterRetract.get("upvotes").asLong());
    assertEquals(0, afterRetract.get("myVote").asInt());

    // Re-voting after retraction works
    call(
        "PUT",
        "/api/v1/community/services/" + serviceId + "/vote",
        WORKER_SECONDARY,
        Map.of("direction", -1),
        200);
    JsonNode afterDownvote =
        call("GET", "/api/v1/community/services/" + serviceId, WORKER_SECONDARY, null, 200);
    assertEquals(-1, afterDownvote.get("trustScore").asInt());
    assertEquals(-1, afterDownvote.get("myVote").asInt());

    // Post ownership test (legacy payload without category/location remains supported)
    JsonNode post =
        call(
            "POST",
            "/api/v1/community/posts",
            WORKER_PRIMARY,
            Map.of("title", "Tramo iluminado", "content", "Av. Arequipa con buena luz", "district", "Lince"),
            201);
    String postId = post.get("id").asText();
    call("DELETE", "/api/v1/community/posts/" + postId, WORKER_SECONDARY, null, 403);
    call("DELETE", "/api/v1/community/posts/" + postId, ADMIN, null, 204);

    // Post with category and OpenStreetMap coordinates persists and returns them in list query
    JsonNode geoPost =
        call(
            "POST",
            "/api/v1/community/posts",
            WORKER_PRIMARY,
            Map.of(
                "title", "Desvio nocturno en Jr. de la Union",
                "content", "Obras municipales hasta las 05:00 AM",
                "district", "Lima Centro",
                "category", "Aviso de seguridad",
                "latitude", -12.0485,
                "longitude", -77.0315),
            201);
    assertEquals("Aviso de seguridad", geoPost.get("category").asText());
    assertFalse(geoPost.get("authorName").asText().isBlank());
    assertEquals(-12.0485, geoPost.get("latitude").asDouble(), 0.0001);
    assertEquals(-77.0315, geoPost.get("longitude").asDouble(), 0.0001);

    // Partial coordinates rejected with 422
    call(
        "POST",
        "/api/v1/community/posts",
        WORKER_PRIMARY,
        Map.of(
            "title", "Aviso incompleto",
            "content", "Solo latitud",
            "district", "Lince",
            "latitude", -12.05),
        422);

    JsonNode limaPosts =
        call("GET", "/api/v1/community/posts?district=Lima Centro", WORKER_PRIMARY, null, 200)
            .get("items");
    assertTrue(
        java.util.stream.StreamSupport.stream(limaPosts.spliterator(), false)
            .anyMatch(
                item ->
                    geoPost.get("id").asText().equals(item.get("id").asText())
                        && "Aviso de seguridad".equals(item.get("category").asText())
                        && !item.get("latitude").isNull()
                        && !item.get("longitude").isNull()));

    // 2. Commute + telemetry + delay + 3-tier Emergency Pings -> Companion & Nearest Police Dispatch -> arrive -> rate route
    Instant start = Instant.now().minusSeconds(60);
    Instant eta = start.plus(35, ChronoUnit.MINUTES);
    JsonNode commute =
        call(
            "POST",
            "/api/v1/commutes",
            WORKER_PRIMARY,
            Map.of(
                "origin", "Hospital Rebagliati",
                "destination", "San Miguel",
                "transport", "BUS",
                "startTime", start.toString(),
                "estimatedArrivalTime", eta.toString(),
                "toleranceMinutes", 10),
            201);
    String commuteId = commute.get("id").asText();

    // Second simultaneous active commute rejected
    call(
        "POST",
        "/api/v1/commutes",
        WORKER_PRIMARY,
        Map.of(
            "origin", "B",
            "destination", "C",
            "transport", "TAXI",
            "startTime", start.toString(),
            "estimatedArrivalTime", eta.toString(),
            "toleranceMinutes", 5),
        409);

    call(
        "POST",
        "/api/v1/commutes/" + commuteId + "/telemetry",
        WORKER_PRIMARY,
        Map.of(
            "latitude", -12.081,
            "longitude", -77.042,
            "speed", 24.5,
            "recordedAt", Instant.now().toString()),
        201);

    JsonNode delayed =
        call("POST", "/api/v1/commutes/" + commuteId + "/delay", WORKER_PRIMARY, Map.of("minutes", 15), 200);
    assertEquals("DELAYED", delayed.get("status").asText());

    // Degree 1 (LOW): notifies trusted contact only, no police dispatch
    JsonNode lowIncident =
        call(
            "POST",
            "/api/v1/commutes/" + commuteId + "/incidents",
            WORKER_PRIMARY,
            Map.of("type", "DELAY", "severity", "LOW", "description", "Tráfico preventivo"),
            201);
    assertEquals("LOW", lowIncident.get("severity").asText());
    assertFalse(lowIncident.get("policeDispatched").asBoolean());

    // Degree 2 (MEDIUM): urgent alert to trusted contact only, no police dispatch
    JsonNode mediumIncident =
        call(
            "POST",
            "/api/v1/commutes/" + commuteId + "/incidents",
            WORKER_PRIMARY,
            Map.of("type", "DEVIATION", "severity", "MEDIUM", "description", "Desvío por calle oscura"),
            201);
    assertEquals("MEDIUM", mediumIncident.get("severity").asText());
    assertFalse(mediumIncident.get("policeDispatched").asBoolean());

    // Degree 3 (CRITICAL): notifies trusted contact AND dispatches nearest police station
    JsonNode criticalIncident =
        call(
            "POST",
            "/api/v1/commutes/" + commuteId + "/incidents",
            WORKER_PRIMARY,
            Map.of(
                "type", "SOS",
                "severity", "CRITICAL",
                "description", "Paradero sin luz - peligro inmediato",
                "latitude", -12.1185,
                "longitude", -77.0290),
            201);
    String incidentId = criticalIncident.get("id").asText();
    assertEquals("CRITICAL", criticalIncident.get("severity").asText());
    assertTrue(criticalIncident.get("policeDispatched").asBoolean());
    assertEquals("Comisaría PNP Miraflores", criticalIncident.get("notifiedPoliceStation").asText());
    assertTrue(criticalIncident.get("policeDistanceKm").asDouble() < 1.0);

    // Companion Rosa checks live feed & alerts (including CRITICAL + police station notice)
    JsonNode live = call("GET", "/api/v1/companion/live", CONTACT_PRIMARY, null, 200);
    assertFalse(live.isEmpty());
    boolean sawJorgeLive = false;
    for (JsonNode entry : live) {
      if (WORKER_PRIMARY.equals(entry.get("workerId").asText())) {
        sawJorgeLive = true;
        assertEquals(commuteId, entry.get("activeCommute").get("id").asText());
        assertNotNull(entry.get("latestPing"));
        assertEquals(3, entry.get("openIncidents").size());
      }
    }
    assertTrue(sawJorgeLive);

    JsonNode alerts = call("GET", "/api/v1/companion/alerts", CONTACT_PRIMARY, null, 200).get("items");
    assertTrue(alerts.size() >= 3);
    assertTrue(
        java.util.stream.StreamSupport.stream(alerts.spliterator(), false)
            .anyMatch(
                a ->
                    "IN_APP".equals(a.get("channel").asText())
                        && "DELIVERED".equals(a.get("status").asText())
                        && a.get("message").asText().contains("Comisaría PNP Miraflores")));

    // Delivery queue shows the automated POLICE_DISPATCH alert
    JsonNode deliveries = call("GET", "/api/v1/alerts/deliveries", CONTACT_PRIMARY, null, 200);
    assertTrue(
        java.util.stream.StreamSupport.stream(deliveries.spliterator(), false)
            .anyMatch(
                d ->
                    "POLICE_DISPATCH".equals(d.get("channel").asText())
                        && "DELIVERED".equals(d.get("status").asText())
                        && d.get("message").asText().contains("Comisaría PNP Miraflores")));

    // Run alert dispatcher
    call("POST", "/api/v1/alerts/deliveries/dispatch", CONTACT_PRIMARY, null, 200);

    // Cannot rate route before arriving
    call(
        "POST",
        "/api/v1/community/route-ratings",
        WORKER_PRIMARY,
        Map.of("commuteId", commuteId, "score", 5, "comments", "Too early"),
        422);

    call("POST", "/api/v1/incidents/" + lowIncident.get("id").asText() + "/resolve", WORKER_PRIMARY, null, 200);
    call("POST", "/api/v1/incidents/" + mediumIncident.get("id").asText() + "/resolve", WORKER_PRIMARY, null, 200);
    call("POST", "/api/v1/incidents/" + incidentId + "/resolve", WORKER_PRIMARY, null, 200);
    JsonNode arrived = call("POST", "/api/v1/commutes/" + commuteId + "/arrive", WORKER_PRIMARY, null, 200);
    assertEquals("ARRIVED", arrived.get("status").asText());

    JsonNode rating =
        call(
            "POST",
            "/api/v1/community/route-ratings",
            WORKER_PRIMARY,
            Map.of("commuteId", commuteId, "score", 5, "comments", "Llegada segura"),
            201);
    assertEquals(5, rating.get("score").asInt());

    // Secondary contact was not linked to WORKER_PRIMARY
    assertEquals(0, call("GET", "/api/v1/companion/live", CONTACT_SECONDARY, null, 200).size());
  }
}
