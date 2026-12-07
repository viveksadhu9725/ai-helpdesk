package io.github.viveksadhu9725.helpdesk.user;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.common.security.CurrentUser;

/**
 * Loads the caller of a request from the database, for endpoints where the role in the access
 * token is not enough. A token stays valid for up to 15 minutes after its user was deactivated or
 * got another role; the returned user always has the current role.
 */
@Component
public class UserAccess {

	private static final Logger log = LoggerFactory.getLogger(UserAccess.class);

	private final UserRepository users;

	public UserAccess(UserRepository users) {
		this.users = users;
	}

	/** @throws UnauthorizedException if the user no longer exists or is disabled */
	@Transactional(readOnly = true)
	public User requireActiveUser(long id) {
		return users.findById(id).filter(User::isActive).orElseThrow(() -> {
			log.warn("Refused a request from user {}, who no longer exists or is disabled", id);
			return new UnauthorizedException(CurrentUser.SESSION_INVALID);
		});
	}

}
