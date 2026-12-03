package com.noctiva.noxway.subscriptions.application.internal.commandservices;

import com.noctiva.noxway.profiles.domain.repositories.AccountProfileRepository;
import com.noctiva.noxway.shared.application.result.ApplicationError;
import com.noctiva.noxway.shared.application.result.Result;
import com.noctiva.noxway.subscriptions.domain.model.aggregates.*;
import com.noctiva.noxway.subscriptions.domain.repositories.*;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Checkout for demonstration environments. It never contacts a payment provider. */
@Service
public class SimulatedCheckoutService {
  public enum Method { YAPE, PLIN, CARD }

  public record Receipt(UUID subscriptionId, String planName, BigDecimal amount,
      String currency, Method method, String reference, Instant endsAt) {}

  private final AccountProfileRepository accounts;
  private final PlanRepository plans;
  private final SubscriptionRepository subscriptions;
  private final PaymentTransactionRepository payments;
  private final Clock clock;
  private final boolean enabled;

  public SimulatedCheckoutService(AccountProfileRepository accounts, PlanRepository plans,
      SubscriptionRepository subscriptions, PaymentTransactionRepository payments, Clock clock,
      @Value("${app.payments.simulation-enabled:false}") boolean enabled) {
    this.accounts = accounts;
    this.plans = plans;
    this.subscriptions = subscriptions;
    this.payments = payments;
    this.clock = clock;
    this.enabled = enabled;
  }

  public boolean isEnabled() { return enabled; }

  @Transactional
  public Result<Receipt, ApplicationError> checkout(UUID actorId, UUID planId, Method method, UUID requestId) {
    if (!enabled) return Result.failure(new ApplicationError.ForbiddenError("Payment simulation is disabled"));
    if (planId == null || method == null || requestId == null)
      return Result.failure(new ApplicationError.ValidationError("Plan, method and request ID are required"));

    // Serialize purchases for the same account, including different plans and repeated requests.
    var account = accounts.findByIdForUpdate(actorId).orElse(null);
    if (account == null || !account.isActive()
        || !("WORKER".equals(account.getRole()) || "ADMIN".equals(account.getRole())))
      return Result.failure(new ApplicationError.ForbiddenError("An active worker account is required"));

    String reference = "SIM-" + method + "-" + actorId + "-" + requestId;
    var previous = payments.findByWorkerId(actorId).stream()
        .filter(p -> p.getReference().startsWith("SIM-") && p.getReference().endsWith("-" + requestId))
        .findFirst();
    if (previous.isPresent()) {
      var payment = previous.get();
      var sub = subscriptions.findById(payment.getSubscriptionId()).orElseThrow();
      if (!reference.equals(payment.getReference()) || !planId.equals(sub.getPlanId())
          || !sub.isActiveAt(clock.instant()))
        return Result.failure(new ApplicationError.ConflictError("This checkout request has already been used"));
      return Result.success(receipt(sub, plans.findById(planId).orElseThrow(), payment, method));
    }

    var plan = plans.findById(planId).orElse(null);
    if (plan == null) return Result.failure(new ApplicationError.NotFoundError("Subscription plan not found"));
    if (!plan.isActive() || !plan.isPaid())
      return Result.failure(new ApplicationError.BusinessRuleError("Choose an active paid plan"));
    Instant now = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    var owned = subscriptions.findByWorkerId(actorId);
    if (owned.stream().anyMatch(s -> "PENDING_PAYMENT".equals(s.getStatus()) && planId.equals(s.getPlanId())))
      return Result.failure(new ApplicationError.ConflictError("Cancel the existing request before starting a new purchase"));
    if (owned.stream().anyMatch(s -> s.isActiveAt(now)
        && plans.findById(s.getPlanId()).map(Plan::isPaid).orElse(false)))
      return Result.failure(new ApplicationError.ConflictError("Worker already has an active paid subscription"));

    for (var existing : owned) {
      if (existing.isActiveAt(now)) {
        existing.cancel();
        subscriptions.save(existing);
      }
    }
    var sub = subscriptions.save(Subscription.create(actorId, planId, "ACTIVE", now, now.plus(Duration.ofDays(30))));
    var payment = PaymentTransaction.createPending(sub.getId(), actorId, plan.getMonthlyPrice(), "PEN");
    payment.confirmOffline(reference);
    payment = payments.save(payment);
    return Result.success(receipt(sub, plan, payment, method));
  }

  private Receipt receipt(Subscription sub, Plan plan, PaymentTransaction payment, Method method) {
    return new Receipt(sub.getId(), plan.getName(), payment.getAmount(), payment.getCurrency(),
        method, payment.getReference(), sub.getEndsAt());
  }
}
