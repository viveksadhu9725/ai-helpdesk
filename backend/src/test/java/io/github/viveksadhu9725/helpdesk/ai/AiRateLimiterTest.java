package io.github.viveksadhu9725.helpdesk.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.viveksadhu9725.helpdesk.MutableClock;

class AiRateLimiterTest {

	private static final Instant START = Instant.parse("2026-12-17T10:00:00Z");

	private static final int MAX = 3;

	private static final Duration WINDOW = Duration.ofMinutes(1);

	private MutableClock clock;

	private AiRateLimiter limiter;

	@BeforeEach
	void setUp() {
		this.clock = new MutableClock(START);
		this.limiter = new AiRateLimiter(this.clock, properties(MAX, WINDOW));
	}

	@Test
	void letsAUserThroughUpToTheLimit() {
		for (int attempt = 1; attempt <= MAX; attempt++) {
			assertThat(this.limiter.tryAcquire(7L).allowed()).as("attempt %d", attempt).isTrue();
		}
	}

	@Test
	void refusesTheNextCallAfterTheLimit() {
		exhaust(7L);

		AiRateLimiter.Decision decision = this.limiter.tryAcquire(7L);

		assertThat(decision.allowed()).isFalse();
		assertThat(decision.retryAfter()).isEqualTo(WINDOW);
		assertThat(decision.firstRejection()).isTrue();
	}

	@Test
	void saysOnlyOnceThatAUserHasBeenRefused() {
		exhaust(7L);

		assertThat(this.limiter.tryAcquire(7L).firstRejection()).isTrue();
		assertThat(this.limiter.tryAcquire(7L).firstRejection()).isFalse();
	}

	@Test
	void countsTheTimeLeftFromWhenTheCallWasMade() {
		exhaust(7L);
		this.clock.advance(Duration.ofSeconds(20));

		assertThat(this.limiter.tryAcquire(7L).retryAfter()).isEqualTo(Duration.ofSeconds(40));
	}

	@Test
	void letsTheUserThroughAgainWhenTheWindowIsOver() {
		exhaust(7L);
		assertThat(this.limiter.tryAcquire(7L).allowed()).isFalse();

		this.clock.advance(WINDOW);

		assertThat(this.limiter.tryAcquire(7L).allowed()).isTrue();
	}

	@Test
	void countsEachUserOnTheirOwn() {
		exhaust(7L);

		assertThat(this.limiter.tryAcquire(7L).allowed()).isFalse();
		assertThat(this.limiter.tryAcquire(8L).allowed()).isTrue();
	}

	@Test
	void forgetsAUserWhoseWindowIsLongOver() {
		exhaust(7L);
		assertThat(this.limiter.trackedUsers()).isEqualTo(1);

		this.clock.advance(WINDOW.plusSeconds(1));
		this.limiter.tryAcquire(8L);

		assertThat(this.limiter.trackedUsers()).isEqualTo(1);
	}

	@Test
	void takesItsNumbersFromTheSettings() {
		AiRateLimiter tighter = new AiRateLimiter(this.clock, properties(1, Duration.ofSeconds(30)));

		assertThat(tighter.tryAcquire(7L).allowed()).isTrue();
		AiRateLimiter.Decision refused = tighter.tryAcquire(7L);
		assertThat(refused.allowed()).isFalse();
		assertThat(refused.retryAfter()).isEqualTo(Duration.ofSeconds(30));
	}

	@Test
	void countsAUserWhoIsRefusedWhateverTheAiIsSetTo() {
		// The limit is about how much one account may ask for, so it does not depend on the client
		// being switched on: a feature asks the limiter and the client in that order.
		AiRateLimiter withAiOff = new AiRateLimiter(this.clock,
				new AiProperties(false, null, null, new AiProperties.RateLimit(1, WINDOW)));

		assertThat(withAiOff.tryAcquire(7L).allowed()).isTrue();
		assertThat(withAiOff.tryAcquire(7L).allowed()).isFalse();
	}

	private void exhaust(long userId) {
		for (int attempt = 0; attempt < MAX; attempt++) {
			this.limiter.tryAcquire(userId);
		}
	}

	private static AiProperties properties(int maxRequests, Duration window) {
		return new AiProperties(true, "http://localhost:8000", "secret",
				new AiProperties.RateLimit(maxRequests, window));
	}

}
