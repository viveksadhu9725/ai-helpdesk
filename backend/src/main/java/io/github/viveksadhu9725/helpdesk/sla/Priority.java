package io.github.viveksadhu9725.helpdesk.sla;

/**
 * How urgent a ticket is, from lowest to highest. Each priority has its own SLA policy.
 *
 * <p>The order of the constants matters: it is the order from least to most urgent, used for
 * sorting and by {@link #oneLevelUp()}. Stored by name; the database only accepts these four
 * values (check constraint {@code sla_policies_priority_check}), so renaming a constant needs a
 * migration.
 */
public enum Priority {

	LOW,

	MEDIUM,

	HIGH,

	URGENT;

	/** The next higher priority, used when a customer escalates a ticket. URGENT stays URGENT. */
	public Priority oneLevelUp() {
		Priority[] all = values();
		return all[Math.min(ordinal() + 1, all.length - 1)];
	}

}
