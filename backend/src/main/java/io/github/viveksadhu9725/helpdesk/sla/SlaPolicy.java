package io.github.viveksadhu9725.helpdesk.sla;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * How quickly tickets of one priority must be answered and resolved, in minutes of wall-clock
 * time. There is exactly one policy per priority, so the priority is the primary key; the four
 * rows are created by migration V6 and only ever updated.
 */
@Entity
@Table(name = "sla_policies")
@EntityListeners(AuditingEntityListener.class)
public class SlaPolicy {

	/** 60 days. The database refuses anything longer, too (check {@code sla_policies_resolution_check}). */
	public static final int MAX_MINUTES = 86_400;

	@Id
	@Enumerated(EnumType.STRING)
	@Column(length = 10)
	private Priority priority;

	@Column(name = "first_response_minutes", nullable = false)
	private int firstResponseMinutes;

	@Column(name = "resolution_minutes", nullable = false)
	private int resolutionMinutes;

	@LastModifiedDate
	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	/** For JPA only. */
	protected SlaPolicy() {
	}

	SlaPolicy(Priority priority, int firstResponseMinutes, int resolutionMinutes) {
		this.priority = Objects.requireNonNull(priority, "priority must not be null");
		changeTimes(firstResponseMinutes, resolutionMinutes);
	}

	/** The caller validates the values first; the database checks them again. */
	public void changeTimes(int firstResponseMinutes, int resolutionMinutes) {
		this.firstResponseMinutes = firstResponseMinutes;
		this.resolutionMinutes = resolutionMinutes;
	}

	/**
	 * The due times for a ticket that starts its clock at {@code from}: plain wall-clock minutes,
	 * no business hours or holidays.
	 */
	public SlaDueTimes dueTimes(Instant from) {
		return new SlaDueTimes(from.plus(Duration.ofMinutes(firstResponseMinutes)),
				from.plus(Duration.ofMinutes(resolutionMinutes)));
	}

	public Priority getPriority() {
		return priority;
	}

	public int getFirstResponseMinutes() {
		return firstResponseMinutes;
	}

	public int getResolutionMinutes() {
		return resolutionMinutes;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	@Override
	public boolean equals(Object other) {
		return this == other || (other instanceof SlaPolicy policy && priority == policy.priority);
	}

	@Override
	public int hashCode() {
		return Objects.hashCode(priority);
	}

	@Override
	public String toString() {
		return "SlaPolicy[" + priority + " " + firstResponseMinutes + "/" + resolutionMinutes + " min]";
	}

}
