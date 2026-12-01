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
	void revokingAllOfAUsersTokensLeavesOtherUsersAndDeadTokensAlone() {
		RefreshToken first = tokens.save(token(UUID.randomUUID(), NOW.plus(TTL)));
		RefreshToken second = tokens.save(token(UUID.randomUUID(), NOW.plus(TTL)));
		RefreshToken expired = tokens.save(token(UUID.randomUUID(), NOW.minusSeconds(1)));
		RefreshToken loggedOut = token(UUID.randomUUID(), NOW.plus(TTL));
		loggedOut.revoke(NOW.minusSeconds(60), RevokeReason.LOGOUT);
		tokens.save(loggedOut);
		RefreshToken someoneElses = tokens.save(tokenOf(otherUser(), UUID.randomUUID()));
		tokens.flush();

		int revoked = tokens.revokeActiveForUser(user.getId(), null, NOW, RevokeReason.ROLE_CHANGED);

		assertThat(revoked).isEqualTo(2);
		assertThat(reload(first).getRevokeReason()).isEqualTo(RevokeReason.ROLE_CHANGED);
		assertThat(reload(second).getRevokeReason()).isEqualTo(RevokeReason.ROLE_CHANGED);
		assertThat(reload(expired).isRevoked()).isFalse();
		assertThat(reload(loggedOut).getRevokeReason()).isEqualTo(RevokeReason.LOGOUT);
		assertThat(reload(someoneElses).isRevoked()).isFalse();
	}

	@Test
	void revokingAUsersTokensCanKeepOneFamily() {
		UUID kept = UUID.randomUUID();
		RefreshToken current = tokens.save(token(kept, NOW.plus(TTL)));
		RefreshToken otherDevice = tokens.save(token(UUID.randomUUID(), NOW.plus(TTL)));
		tokens.flush();

		int revoked = tokens.revokeActiveForUser(user.getId(), kept, NOW, RevokeReason.PASSWORD_CHANGED);

		assertThat(revoked).isOne();
		assertThat(reload(current).isRevoked()).isFalse();
		assertThat(reload(otherDevice).getRevokeReason()).isEqualTo(RevokeReason.PASSWORD_CHANGED);
	}

	@Test
	void locksOnlyTheUsersUsableTokens() {
		RefreshToken usable = tokens.save(token(UUID.randomUUID(), NOW.plus(TTL)));
		tokens.save(token(UUID.randomUUID(), NOW.minusSeconds(1)));
		tokens.save(tokenOf(otherUser(), UUID.randomUUID()));
		tokens.flush();

		assertThat(tokens.lockUsableForUser(user.getId(), NOW)).extracting(RefreshToken::getId)
			.containsExactly(usable.getId());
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

	private User otherUser() {
		return users.save(new User("user-" + UUID.randomUUID() + "@example.com", "hash", "Ravi Kumar", Role.CUSTOMER));
	}

	private RefreshToken tokenOf(User owner, UUID family) {
		return new RefreshToken(owner, RefreshTokenService.hash(UUID.randomUUID().toString()), family, NOW.plus(TTL),
				NOW);
	}

	private RefreshToken reload(RefreshToken token) {
		entityManager.clear();
		return tokens.findById(token.getId()).orElseThrow();
	}

}
