package io.github.viveksadhu9725.helpdesk.user;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;

/**
 * Checks in the database that the caller of an admin endpoint is still an active admin.
 *
 * <p>The access token says ADMIN, but it may have been issued before another admin demoted or
 * deactivated this user, and it stays valid for up to 15 minutes. Admin requests are rare, so one
 * primary-key lookup per request is a cheap way to close that window for everything an admin can
 * change: users, categories, SLA policies and settings.
 */
@Component
public class AdminAccess {

	public static final String NO_LONGER_ADMIN = "Your admin access has ended. Please sign in again.";

	private static final Logger log = LoggerFactory.getLogger(AdminAccess.class);

	private final UserRepository users;

	public AdminAccess(UserRepository users) {
		this.users = users;
	}

	/** @throws ForbiddenException if the user is unknown, disabled or no longer an admin */
	@Transactional(readOnly = true)
	public void requireActiveAdmin(long actorId) {
		boolean stillAdmin = users.findById(actorId)
			.filter(actor -> actor.isActive() && actor.getRole() == Role.ADMIN)
			.isPresent();
		if (!stillAdmin) {
			throw noLongerAdmin(actorId);
		}
	}

	static ForbiddenException noLongerAdmin(long actorId) {
		log.warn("Refused an admin request from user {}, who is no longer an active admin", actorId);
		return new ForbiddenException(NO_LONGER_ADMIN);
	}

}
