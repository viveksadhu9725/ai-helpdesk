package io.github.viveksadhu9725.helpdesk.notification;

import io.github.viveksadhu9725.helpdesk.user.Role;

/** What a notification needs to know about a user, as they are now. */
record Person(long id, String email, String fullName, Role role, boolean active) {

	/** Whether they still belong to the team and can do something about a ticket. */
	boolean isActiveStaff() {
		return active && role.isStaff();
	}

	/** Leaves out the email address, so a person can be logged safely. */
	@Override
	public String toString() {
		return "Person[id=" + id + ", role=" + role + ", active=" + active + "]";
	}

}
