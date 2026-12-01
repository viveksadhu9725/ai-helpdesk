package io.github.viveksadhu9725.helpdesk.common.persistence;

import java.time.Instant;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import jakarta.persistence.Column;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.MappedSuperclass;

/**
 * Base class for entities with {@code created_at} and {@code updated_at} columns.
 *
 * <p>Spring Data's {@link AuditingEntityListener} fills both fields just before an insert and
 * refreshes {@code updatedAt} before every update. The time comes from the application's
 * {@link java.time.Clock} (see {@link JpaAuditingConfig}), never from the database or the JVM
 * directly, so tests can control it.
 */
@MappedSuperclass
@EntityListeners(AuditingEntityListener.class)
public abstract class AuditedEntity {

	@CreatedDate
	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@LastModifiedDate
	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

}
