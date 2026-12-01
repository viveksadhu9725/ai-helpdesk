package io.github.viveksadhu9725.helpdesk.settings;

import java.time.Instant;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A setting an admin has changed. Read-only for JPA: writes go through
 * {@link AppSettingRepository#upsert}, which inserts or replaces the row in one statement.
 */
@Entity
@Table(name = "app_settings")
public class AppSetting {

	@Id
	@Column(length = 100)
	private String key;

	@Column(nullable = false)
	private String value;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	/** The admin who made the change. A plain id: the user is never loaded with the setting. */
	@Column(name = "updated_by")
	private Long updatedBy;

	/** For JPA only. */
	protected AppSetting() {
	}

	AppSetting(String key, String value, Instant updatedAt, Long updatedBy) {
		this.key = Objects.requireNonNull(key, "key must not be null");
		this.value = Objects.requireNonNull(value, "value must not be null");
		this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt must not be null");
		this.updatedBy = updatedBy;
	}

	public String getKey() {
		return key;
	}

	public String getValue() {
		return value;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	public Long getUpdatedBy() {
		return updatedBy;
	}

	@Override
	public boolean equals(Object other) {
		return this == other || (other instanceof AppSetting setting && Objects.equals(key, setting.key));
	}

	@Override
	public int hashCode() {
		return Objects.hashCode(key);
	}

	@Override
	public String toString() {
		return "AppSetting[" + key + "=" + value + "]";
	}

}
