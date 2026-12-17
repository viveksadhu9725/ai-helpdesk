package io.github.viveksadhu9725.helpdesk.ai;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.springframework.stereotype.Component;

/**
 * Limits how much AI work one account may ask for: {@code helpdesk.ai.rate-limit.max-requests} in
 * each {@code helpdesk.ai.rate-limit.window}, counted per user.
 *
 * <p>This is not about passwords, it is about money and fairness. Every AI call costs a provider's
 * quota, and the quota is shared by everybody in the institute; one person holding the refresh
 * button on "suggest a reply" would spend the day's allowance before lunch and every other agent
 * would get {@code 503}. The limit is deliberately far above real use - an agent working a queue
 * might ask for a reply, a summary and similar tickets on a handful of tickets a minute - so it is
 * invisible until something is wrong, and then it stops at one account rather than at the service.
 *
 * <p>It is keyed on the authenticated user id, not on the client address, and that difference from
 * {@code LoginRateLimiter} is the point rather than an accident. The address the backend can read
 * is not reliably the visitor's: on the deployment the proxy answers from a pool, which left the
 * login limit counting nothing at all for a while until the CDN's own header could be trusted. A
 * user id has none of that trouble - it comes from a signed token the backend verified itself, it
 * is the same whatever network the person is on, and it is exactly the thing being limited here.
 * The login limit cannot use it, because a login has no authenticated user yet; every AI call does.
 *
 * <p>Like the login limit, the state is in memory and therefore per instance and lost on restart
 * (one instance today; a second one would double the allowance). A fixed window is used rather than
 * a sliding one: the first call of a user opens the window and every call inside it counts.
 */
@Component
public class AiRateLimiter {

	private final Clock clock;

	private final int maxRequests;

	private final Duration window;

	private final ConcurrentMap<Long, Window> windows = new ConcurrentHashMap<>();

	private volatile Instant nextCleanup;

	public AiRateLimiter(Clock clock, AiProperties properties) {
		this.clock = clock;
		this.maxRequests = properties.rateLimit().maxRequests();
		this.window = properties.rateLimit().window();
		this.nextCleanup = clock.instant().plus(this.window);
	}

	/**
	 * Records one AI request for a user and says whether it may go ahead. A feature calls this
	 * before it calls {@link AiClient}, and throws
	 * {@code RateLimitedException(…, decision.retryAfter())} when the answer is no.
	 *
	 * @param userId the id of the authenticated user the work is being done for
	 */
	public Decision tryAcquire(long userId) {
		Instant now = this.clock.instant();
		removeExpiredWindowsIfDue(now);
		// compute() runs atomically per key, so two requests of the same user cannot both see a
		// free slot.
		Window current = this.windows.compute(userId,
				(key, existing) -> existing == null || existing.isOverAt(now, this.window) ? new Window(now, 1)
						: existing.plusOne());
		if (current.requests() <= this.maxRequests) {
			return Decision.ALLOWED;
		}
		return new Decision(false, Duration.between(now, current.end(this.window)),
				current.requests() == this.maxRequests + 1);
	}

	/** How many users are currently remembered. For the test of the cleanup. */
	int trackedUsers() {
		return this.windows.size();
	}

	private void removeExpiredWindowsIfDue(Instant now) {
		if (now.isBefore(this.nextCleanup)) {
			return;
		}
		this.nextCleanup = now.plus(this.window);
		this.windows.values().removeIf(window -> window.isOverAt(now, this.window));
	}

	/**
	 * The answer for one request.
	 *
	 * @param allowed whether the request may go ahead
	 * @param retryAfter when refused, how long until the next request is allowed; zero otherwise
	 * @param firstRejection whether this is the first refusal of its window, so the caller can log
	 * once per window instead of once per request
	 */
	public record Decision(boolean allowed, Duration retryAfter, boolean firstRejection) {

		static final Decision ALLOWED = new Decision(true, Duration.ZERO, false);

	}

	/**
	 * The window length is passed in rather than held, because it is a setting and the same for
	 * every window; holding a copy of it in each one would be a copy that can go stale.
	 */
	private record Window(Instant start, int requests) {

		Instant end(Duration length) {
			return this.start.plus(length);
		}

		boolean isOverAt(Instant now, Duration length) {
			return !now.isBefore(end(length));
		}

		Window plusOne() {
			return new Window(this.start, this.requests + 1);
		}

	}

}
