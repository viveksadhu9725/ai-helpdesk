package io.github.viveksadhu9725.helpdesk.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import io.github.viveksadhu9725.helpdesk.MutableClock;

class LoginRateLimiterTest {

	private static final String IP = "203.0.113.7";

	private static final String EMAIL = "asha@example.com";

	private final MutableClock clock = new MutableClock(Instant.parse("2026-03-01T10:00:00Z"));

	private final LoginRateLimiter limiter = new LoginRateLimiter(clock);

	@Test
	void allowsFiveAttemptsWithinAMinute() {
		for (int i = 0; i < 5; i++) {
			assertThat(limiter.tryAcquire(IP, EMAIL).allowed()).as("attempt %d", i + 1).isTrue();
		}
	}

	@Test
	void blocksTheSixthAttemptAndSaysWhenToRetry() {
		attempts(IP, EMAIL, 5);
		clock.advance(Duration.ofSeconds(20));

		var decision = limiter.tryAcquire(IP, EMAIL);

		assertThat(decision.allowed()).isFalse();
		assertThat(decision.retryAfter()).isEqualTo(Duration.ofSeconds(40));
	}

	@Test
	void allowsAttemptsAgainOnceTheMinuteIsOver() {
		attempts(IP, EMAIL, 6);
		clock.advance(Duration.ofMinutes(1));

		assertThat(limiter.tryAcquire(IP, EMAIL).allowed()).isTrue();
	}

	@Test
	void blockedAttemptsDoNotExtendTheWindow() {
		attempts(IP, EMAIL, 5);
		clock.advance(Duration.ofSeconds(59));
		attempts(IP, EMAIL, 10);
		clock.advance(Duration.ofSeconds(1));

		assertThat(limiter.tryAcquire(IP, EMAIL).allowed()).isTrue();
	}

	@Test
	void otherEmailsFromTheSameAddressAreCountedSeparately() {
		attempts(IP, EMAIL, 5);

		assertThat(limiter.tryAcquire(IP, "ravi@example.com").allowed()).isTrue();
	}

	@Test
	void otherAddressesForTheSameEmailAreCountedSeparately() {
		attempts(IP, EMAIL, 5);

		assertThat(limiter.tryAcquire("198.51.100.9", EMAIL).allowed()).isTrue();
	}

	@Test
	void forgetsExpiredEntries() {
		attempts(IP, "a@example.com", 1);
		attempts(IP, "b@example.com", 1);
		attempts("198.51.100.9", "c@example.com", 1);
		assertThat(limiter.trackedKeys()).isEqualTo(3);
		clock.advance(Duration.ofMinutes(1));

		limiter.tryAcquire(IP, "d@example.com");

		assertThat(limiter.trackedKeys()).isEqualTo(1);
	}

	@Test
	void cleanupKeepsWindowsThatAreStillOpen() {
		clock.advance(Duration.ofSeconds(30));
		attempts(IP, EMAIL, 5);
		clock.advance(Duration.ofSeconds(30));
		limiter.tryAcquire("198.51.100.9", "other@example.com"); // the cleanup is due now

		var decision = limiter.tryAcquire(IP, EMAIL);

		assertThat(decision.allowed()).isFalse();
		assertThat(decision.retryAfter()).isEqualTo(Duration.ofSeconds(30));
	}

	@Test
	void onlyTheFirstRejectionOfAWindowIsMarked() {
		attempts(IP, EMAIL, 5);

		assertThat(limiter.tryAcquire(IP, EMAIL).firstRejection()).isTrue();
		assertThat(limiter.tryAcquire(IP, EMAIL).firstRejection()).isFalse();
		assertThat(limiter.tryAcquire(IP, EMAIL).allowed()).isFalse();
	}

	private void attempts(String ip, String email, int count) {
		for (int i = 0; i < count; i++) {
			limiter.tryAcquire(ip, email);
		}
	}

}
