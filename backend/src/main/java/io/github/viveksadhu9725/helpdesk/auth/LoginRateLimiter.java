package io.github.viveksadhu9725.helpdesk.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.springframework.stereotype.Component;

/**
 * Limits login attempts to {@value #MAX_ATTEMPTS} per minute for each pair of client address and
 * email, to slow down password guessing.
 *
 * <p>It uses a fixed window: the first attempt for a pair opens a one-minute window, and every
 * attempt inside it counts, successful or not. Counting per pair (not per address alone) means
 * users behind one shared address, such as a college network, don't lock each other out.
 *
 * <p>State lives in memory, so it is per instance and lost on restart, which is fine for a single
 * instance. Expired windows are removed at most once a minute, so memory only holds the pairs seen
 * in the last minute. Their number is itself bounded: each new pair costs one BCrypt check, which
 * caps how fast new pairs can be created.
 */
@Component
public class LoginRateLimiter {

	static final int MAX_ATTEMPTS = 5;

	static final Duration WINDOW = Duration.ofMinutes(1);

	private final Clock clock;

	private final ConcurrentMap<Key, Window> windows = new ConcurrentHashMap<>();

	private volatile Instant nextCleanup;

	public LoginRateLimiter(Clock clock) {
		this.clock = clock;
		this.nextCleanup = clock.instant().plus(WINDOW);
	}

	/**
	 * Records one attempt and says whether it may go ahead.
	 *
	 * @param clientIp the client's address
	 * @param normalizedEmail the email after {@code EmailNormalizer}, so spelling variants share a count
	 */
	public Decision tryAcquire(String clientIp, String normalizedEmail) {
		Instant now = clock.instant();
		removeExpiredWindowsIfDue(now);
		// compute() runs atomically per key, so parallel attempts can't both see a free slot.
		Window window = windows.compute(new Key(clientIp, normalizedEmail),
				(key, current) -> current == null || current.isOverAt(now) ? new Window(now, 1) : current.plusOne());
		if (window.attempts() <= MAX_ATTEMPTS) {
			return Decision.ALLOWED;
		}
		return new Decision(false, Duration.between(now, window.end()), window.attempts() == MAX_ATTEMPTS + 1);
	}

	/** How many pairs are currently remembered. For tests of the cleanup. */
	int trackedKeys() {
		return windows.size();
	}

	private void removeExpiredWindowsIfDue(Instant now) {
		if (now.isBefore(nextCleanup)) {
			return;
		}
		nextCleanup = now.plus(WINDOW);
		windows.values().removeIf(window -> window.isOverAt(now));
	}

	/**
	 * The answer for one attempt.
	 *
	 * @param allowed whether the attempt may go ahead
	 * @param retryAfter when blocked, how long until the next attempt is allowed; zero otherwise
	 * @param firstRejection whether this is the first blocked attempt of its window. Lets the
	 * caller log once per window instead of once per request, which an attacker could use to flood the log
	 */
	public record Decision(boolean allowed, Duration retryAfter, boolean firstRejection) {

		static final Decision ALLOWED = new Decision(true, Duration.ZERO, false);

	}

	private record Key(String clientIp, String email) {
	}

	private record Window(Instant start, int attempts) {

		Instant end() {
			return start.plus(WINDOW);
		}

		boolean isOverAt(Instant now) {
			return !now.isBefore(end());
		}

		Window plusOne() {
			return new Window(start, attempts + 1);
		}

	}

}
