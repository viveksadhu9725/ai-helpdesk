package io.github.viveksadhu9725.helpdesk.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.MutableClock;
import io.github.viveksadhu9725.helpdesk.auth.RefreshTokenService.IssuedRefreshToken;
import io.github.viveksadhu9725.helpdesk.auth.RefreshTokenService.Rotation;
import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

class RefreshTokenServiceTest {

	private static final Instant NOW = Instant.parse("2026-03-01T10:00:00Z");

	private static final Duration TTL = Duration.ofDays(7);

	private static final Duration GRACE = Duration.ofSeconds(10);

	private static final String SESSION_EXPIRED = "Session expired, please sign in again";

	private final MutableClock clock = new MutableClock(NOW);

	private final RefreshTokenRepository tokens = mock(RefreshTokenRepository.class);

	/** Every token the service saved, in order. */
	private final List<RefreshToken> saved = new ArrayList<>();

	private final AtomicLong ids = new AtomicLong(100);

	private final RefreshTokenService service = new RefreshTokenService(tokens,
			new RefreshTokenProperties(TTL, GRACE, true, "-"), clock);

	private User user;

	@BeforeEach
	void setUp() {
		user = new User("asha@example.com", "hash", "Asha Rao", Role.CUSTOMER);
		ReflectionTestUtils.setField(user, "id", 7L);
		// Like the real repository: an IDENTITY insert gives the entity its id right away.
		when(tokens.save(any(RefreshToken.class))).thenAnswer(invocation -> {
			RefreshToken token = invocation.getArgument(0);
			ReflectionTestUtils.setField(token, "id", ids.incrementAndGet());
			saved.add(token);
			return token;
		});
	}

	@Test
	void issuedTokenIs32RandomBytesInBase64UrlWithoutPadding() {
		IssuedRefreshToken issued = service.issue(user);

		assertThat(issued.value()).hasSize(43).matches("[A-Za-z0-9_-]{43}");
		assertThat(Base64.getUrlDecoder().decode(issued.value())).hasSize(32);
	}

	@Test
	void everyIssuedTokenIsDifferent() {
		assertThat(service.issue(user).value()).isNotEqualTo(service.issue(user).value());
	}

	@Test
	void onlyTheHashOfTheTokenIsStored() {
		IssuedRefreshToken issued = service.issue(user);

		RefreshToken stored = saved.getFirst();
		assertThat(stored.getTokenHash()).hasSize(64)
			.matches("[0-9a-f]{64}")
			.isEqualTo(RefreshTokenService.hash(issued.value()))
			.doesNotContain(issued.value());
	}

	@Test
	void hashIsTheSha256HexOfTheToken() {
		// Known SHA-256 test vector for "abc".
		assertThat(RefreshTokenService.hash("abc"))
			.isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
	}

	@Test
	void eachLoginStartsANewFamilyAndTheTokenExpiresAfterTheTtl() {
		IssuedRefreshToken issued = service.issue(user);
		service.issue(user);

		assertThat(issued.expiresAt()).isEqualTo(NOW.plus(TTL));
		assertThat(saved.get(0).getExpiresAt()).isEqualTo(NOW.plus(TTL));
		assertThat(saved.get(0).getCreatedAt()).isEqualTo(NOW);
		assertThat(saved.get(0).getUser()).isSameAs(user);
		assertThat(saved.get(0).getFamilyId()).isNotEqualTo(saved.get(1).getFamilyId());
	}

	@Test
	void issuedTokenNeverAppearsInToString() {
		IssuedRefreshToken issued = service.issue(user);

		assertThat(issued.toString()).doesNotContain(issued.value());
	}

	@Test
	void rotationRevokesThePresentedTokenAndLinksItToTheNewOne() {
		RefreshToken current = stored("current", NOW.plus(TTL));
		clock.advance(Duration.ofHours(1));

		Rotation rotation = service.rotate("current");

		RefreshToken next = saved.getLast();
		assertThat(current.getRevokeReason()).isEqualTo(RevokeReason.ROTATED);
		assertThat(current.getRevokedAt()).isEqualTo(clock.instant());
		assertThat(current.getLastUsedAt()).isEqualTo(clock.instant());
		assertThat(current.getReplacedById()).isEqualTo(next.getId());
		assertThat(next.getFamilyId()).isEqualTo(current.getFamilyId());
		assertThat(next.getTokenHash()).isEqualTo(RefreshTokenService.hash(rotation.token().value()));
		assertThat(next.getExpiresAt()).isEqualTo(clock.instant().plus(TTL));
		assertThat(next.isRevoked()).isFalse();
	}

	@Test
	void rotationReturnsTheUserAndANewTokenValue() {
		stored("current", NOW.plus(TTL));

		Rotation rotation = service.rotate("current");

		assertThat(rotation.user()).isSameAs(user);
		assertThat(rotation.token().value()).isNotEqualTo("current").hasSize(43);
		assertThat(rotation.token().expiresAt()).isEqualTo(NOW.plus(TTL));
	}

	@Test
	void unknownTokenIsRejected() {
		when(tokens.findByTokenHashForUpdate(anyString())).thenReturn(Optional.empty());

		assertRejected("unknown");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "  " })
	void missingTokenIsRejectedWithoutADatabaseLookup(String rawToken) {
		assertRejected(rawToken);
		verifyNoInteractions(tokens);
	}

	@Test
	void tokenIsRejectedFromTheMomentItExpires() {
		stored("current", NOW.plus(TTL));
		clock.setInstant(NOW.plus(TTL));

		assertRejected("current");
		assertThat(saved).isEmpty();
	}

	@Test
	void tokenIsStillAcceptedOneSecondBeforeItExpires() {
		stored("current", NOW.plus(TTL));
		clock.setInstant(NOW.plus(TTL).minusSeconds(1));

		assertThat(service.rotate("current").user()).isSameAs(user);
	}

	@Test
	void reuseAfterTheGraceWindowRevokesTheWholeFamily() {
		RefreshToken old = stored("old", NOW.plus(TTL));
		old.revoke(NOW, RevokeReason.ROTATED);
		clock.setInstant(NOW.plus(GRACE));

		assertRejected("old");

		// Lock first, then revoke: the lock waits for a rotation in flight, so the revoke also
		// catches the token that rotation creates.
		var order = inOrder(tokens);
		order.verify(tokens).lockUsableInFamily(old.getFamilyId(), clock.instant());
		order.verify(tokens).revokeActiveInFamily(old.getFamilyId(), clock.instant(), RevokeReason.REUSE_DETECTED);
		assertThat(saved).isEmpty();
	}

	@Test
	void reuseInsideTheGraceWindowIsRejectedWithoutRevokingTheFamily() {
		RefreshToken old = stored("old", NOW.plus(TTL));
		old.revoke(NOW, RevokeReason.ROTATED);
		clock.setInstant(NOW.plus(GRACE).minusMillis(1));

		assertRejected("old");

		verify(tokens, never()).revokeActiveInFamily(any(), any(), any());
		assertThat(saved).isEmpty();
	}

	@Test
	void tokenRevokedForAnotherReasonIsRejectedWithoutRevokingAgain() {
		RefreshToken loggedOut = stored("logged-out", NOW.plus(TTL));
		loggedOut.revoke(NOW, RevokeReason.LOGOUT);
		clock.advance(Duration.ofHours(1));

		assertRejected("logged-out");

		verify(tokens, never()).revokeActiveInFamily(any(), any(), any());
	}

	@Test
	void tokenOfADisabledUserRevokesTheFamily() {
		RefreshToken current = stored("current", NOW.plus(TTL));
		user.deactivate();

		assertRejected("current");

		verify(tokens).revokeActiveInFamily(current.getFamilyId(), NOW, RevokeReason.USER_DISABLED);
		assertThat(saved).isEmpty();
	}

	@Test
	void logoutRevokesTheFamilyOfThePresentedToken() {
		RefreshToken current = stored("current", NOW.plus(TTL));

		service.logout("current");

		var order = inOrder(tokens);
		order.verify(tokens).lockUsableInFamily(current.getFamilyId(), NOW);
		order.verify(tokens).revokeActiveInFamily(current.getFamilyId(), NOW, RevokeReason.LOGOUT);
	}

	@Test
	void logoutWithATokenRotatedInsideTheGraceWindowIsANormalLogout() {
		// Another tab refreshed a moment ago; this tab still holds the old cookie.
		RefreshToken old = stored("old", NOW.plus(TTL));
		old.revoke(NOW, RevokeReason.ROTATED);
		clock.advance(GRACE.minusMillis(1));

		service.logout("old");

		verify(tokens).revokeActiveInFamily(old.getFamilyId(), clock.instant(), RevokeReason.LOGOUT);
	}

	@Test
	void logoutWithATokenRotatedLongAgoIsTreatedAsReuse() {
		RefreshToken old = stored("old", NOW.plus(TTL));
		old.revoke(NOW, RevokeReason.ROTATED);
		clock.advance(GRACE);

		service.logout("old");

		verify(tokens).revokeActiveInFamily(old.getFamilyId(), clock.instant(), RevokeReason.REUSE_DETECTED);
	}

	@Test
	void logoutWithATokenRevokedForAnotherReasonChangesNothing() {
		RefreshToken loggedOut = stored("logged-out", NOW.plus(TTL));
		loggedOut.revoke(NOW, RevokeReason.LOGOUT);

		service.logout("logged-out");

		verify(tokens, never()).revokeActiveInFamily(any(), any(), any());
	}

	@Test
	void logoutWithAnUnknownTokenDoesNothing() {
		when(tokens.findByTokenHashForUpdate(anyString())).thenReturn(Optional.empty());

		service.logout("unknown");

		verify(tokens, never()).revokeActiveInFamily(any(), any(), any());
	}

	@ParameterizedTest
	@NullAndEmptySource
	void logoutWithoutATokenDoesNothing(String rawToken) {
		service.logout(rawToken);

		verifyNoInteractions(tokens);
	}

	@Test
	void cleanupDeletesTokensThatExpiredMoreThanADayAgo() {
		when(tokens.deleteExpiredBefore(NOW.minus(Duration.ofDays(1)))).thenReturn(3);

		assertThat(service.deleteExpired()).isEqualTo(3);
	}

	@Test
	void endingAllSessionsLocksTheUsersTokensBeforeRevokingThem() {
		when(tokens.revokeActiveForUser(7L, null, NOW, RevokeReason.ROLE_CHANGED)).thenReturn(2);

		int revoked = service.endAllSessions(7L, RevokeReason.ROLE_CHANGED);

		assertThat(revoked).isEqualTo(2);
		var order = inOrder(tokens);
		order.verify(tokens).lockUsableForUser(7L, NOW);
		order.verify(tokens).revokeActiveForUser(7L, null, NOW, RevokeReason.ROLE_CHANGED);
	}

	@Test
	void endingOtherSessionsKeepsTheFamilyOfTheCurrentToken() {
		RefreshToken current = known("current", user, NOW.plus(TTL));

		service.endOtherSessions(7L, "current", RevokeReason.PASSWORD_CHANGED);

		var order = inOrder(tokens);
		order.verify(tokens).lockUsableForUser(7L, NOW);
		order.verify(tokens).revokeActiveForUser(7L, current.getFamilyId(), NOW, RevokeReason.PASSWORD_CHANGED);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = "unknown")
	void endingOtherSessionsWithoutAKnownCurrentTokenEndsThemAll(String rawToken) {
		service.endOtherSessions(7L, rawToken, RevokeReason.PASSWORD_CHANGED);

		verify(tokens).revokeActiveForUser(7L, null, NOW, RevokeReason.PASSWORD_CHANGED);
	}

	@Test
	void endingOtherSessionsDoesNotKeepAnotherUsersFamily() {
		User someoneElse = new User("ravi@example.com", "hash", "Ravi Kumar", Role.CUSTOMER);
		ReflectionTestUtils.setField(someoneElse, "id", 8L);
		known("theirs", someoneElse, NOW.plus(TTL));

		service.endOtherSessions(7L, "theirs", RevokeReason.PASSWORD_CHANGED);

		verify(tokens).revokeActiveForUser(7L, null, NOW, RevokeReason.PASSWORD_CHANGED);
	}

	@Test
	void endingOtherSessionsDoesNotKeepTheFamilyOfAnUnusableToken() {
		RefreshToken revoked = known("rotated", user, NOW.plus(TTL));
		revoked.revoke(NOW, RevokeReason.ROTATED);
		known("expired", user, NOW);

		service.endOtherSessions(7L, "rotated", RevokeReason.PASSWORD_CHANGED);
		service.endOtherSessions(7L, "expired", RevokeReason.PASSWORD_CHANGED);

		verify(tokens, org.mockito.Mockito.times(2)).revokeActiveForUser(7L, null, NOW, RevokeReason.PASSWORD_CHANGED);
	}

	/** A token the plain (unlocked) lookup finds. */
	private RefreshToken known(String rawToken, User owner, Instant expiresAt) {
		RefreshToken token = new RefreshToken(owner, RefreshTokenService.hash(rawToken), UUID.randomUUID(), expiresAt,
				NOW);
		when(tokens.findByTokenHash(RefreshTokenService.hash(rawToken))).thenReturn(Optional.of(token));
		return token;
	}

	private RefreshToken stored(String rawToken, Instant expiresAt) {
		RefreshToken token = new RefreshToken(user, RefreshTokenService.hash(rawToken), UUID.randomUUID(), expiresAt,
				NOW);
		ReflectionTestUtils.setField(token, "id", ids.incrementAndGet());
		when(tokens.findByTokenHashForUpdate(RefreshTokenService.hash(rawToken))).thenReturn(Optional.of(token));
		return token;
	}

	private void assertRejected(String rawToken) {
		assertThatExceptionOfType(UnauthorizedException.class).isThrownBy(() -> service.rotate(rawToken))
			.withMessage(SESSION_EXPIRED);
	}

}
