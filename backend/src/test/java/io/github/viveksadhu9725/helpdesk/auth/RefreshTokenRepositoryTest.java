package io.github.viveksadhu9725.helpdesk.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import io.github.viveksadhu9725.helpdesk.RepositoryTest;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;
import jakarta.persistence.EntityManager;

@RepositoryTest
class RefreshTokenRepositoryTest {

	private static final Instant NOW = RepositoryTest.START;

	private static final Duration TTL = Duration.ofDays(7);

	@Autowired
	private RefreshTokenRepository tokens;

	@Autowired
	private UserRepository users;

	@Autowired
	private EntityManager entityManager;

	private User user;

	@BeforeEach
	void createUser() {
		user = users.saveAndFlush(new User("user-" + UUID.randomUUID() + "@example.com", "hash", "Asha Rao",
				Role.CUSTOMER));
	}

	@Test
	void findsATokenByItsHash() {
		RefreshToken saved = tokens.saveAndFlush(token(UUID.randomUUID(), NOW.plus(TTL)));
		entityManager.clear();

		RefreshToken found = tokens.findByTokenHashForUpdate(saved.getTokenHash()).orElseThrow();

		assertThat(found.getId()).isEqualTo(saved.getId());
		assertThat(found.getFamilyId()).isEqualTo(saved.getFamilyId());
		assertThat(found.getExpiresAt()).isEqualTo(NOW.plus(TTL));
		assertThat(found.getCreatedAt()).isEqualTo(NOW);
		assertThat(found.getUser().getId()).isEqualTo(user.getId());
		assertThat(found.isRevoked()).isFalse();
	}

	@Test
	void twoTokensCannotHaveTheSameHash() {
		RefreshToken first = tokens.saveAndFlush(token(UUID.randomUUID(), NOW.plus(TTL)));

		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> tokens
			.saveAndFlush(new RefreshToken(user, first.getTokenHash(), UUID.randomUUID(), NOW.plus(TTL), NOW)));
	}

	@Test
	void revokingAFamilyRevokesOnlyItsActiveTokens() {
		UUID family = UUID.randomUUID();
		RefreshToken rotated = token(family, NOW.plus(TTL));
		rotated.revoke(NOW.minusSeconds(60), RevokeReason.ROTATED);
		tokens.save(rotated);
		RefreshToken active = tokens.save(token(family, NOW.plus(TTL)));
		RefreshToken otherFamily = tokens.save(token(UUID.randomUUID(), NOW.plus(TTL)));
		tokens.flush();

		int revoked = tokens.revokeActiveInFamily(family, NOW, RevokeReason.REUSE_DETECTED);

		assertThat(revoked).isEqualTo(1);
		assertThat(reload(active).getRevokeReason()).isEqualTo(RevokeReason.REUSE_DETECTED);
		assertThat(reload(active).getRevokedAt()).isEqualTo(NOW);
		assertThat(reload(rotated).getRevokeReason()).isEqualTo(RevokeReason.ROTATED);
		assertThat(reload(otherFamily).isRevoked()).isFalse();
	}

	@Test
	void deletesOnlyTokensThatExpiredBeforeTheCutoff() {
		Instant cutoff = NOW.minus(Duration.ofDays(1));
		RefreshToken longExpired = tokens.save(token(UUID.randomUUID(), cutoff.minusSeconds(1)));
		RefreshToken recentlyExpired = tokens.save(token(UUID.randomUUID(), cutoff.plusSeconds(1)));
		RefreshToken valid = tokens.save(token(UUID.randomUUID(), NOW.plus(TTL)));
		tokens.flush();

		int deleted = tokens.deleteExpiredBefore(cutoff);

		assertThat(deleted).isEqualTo(1);
		assertThat(tokens.findById(longExpired.getId())).isEmpty();
		assertThat(tokens.findById(recentlyExpired.getId())).isPresent();
		assertThat(tokens.findById(valid.getId())).isPresent();
	}

	@Test
	void deletingAReplacementTokenKeepsTheOlderToken() {
		UUID family = UUID.randomUUID();
		RefreshToken older = tokens.save(token(family, NOW.plus(TTL)));
		RefreshToken replacement = tokens.saveAndFlush(token(family, NOW.minus(Duration.ofDays(2))));
		older.rotateTo(replacement, NOW);
		tokens.flush();

		tokens.deleteExpiredBefore(NOW.minus(Duration.ofDays(1)));

		assertThat(reload(older).getReplacedById()).isNull();
	}

	@Test
	void deletingAUserDeletesTheirTokens() {
		RefreshToken saved = tokens.saveAndFlush(token(UUID.randomUUID(), NOW.plus(TTL)));
		entityManager.clear();

		users.deleteById(user.getId());
		users.flush();
		entityManager.clear();

		assertThat(tokens.findById(saved.getId())).isEmpty();
	}

	private RefreshToken token(UUID family, Instant expiresAt) {
		return new RefreshToken(user, RefreshTokenService.hash(UUID.randomUUID().toString()), family, expiresAt, NOW);
	}

	private RefreshToken reload(RefreshToken token) {
		entityManager.clear();
		return tokens.findById(token.getId()).orElseThrow();
	}

}
