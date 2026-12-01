package io.github.viveksadhu9725.helpdesk.category;

import java.util.Objects;

import io.github.viveksadhu9725.helpdesk.common.persistence.AuditedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * What a ticket is about, for example "Billing / Fees". Names are unique ignoring case (unique
 * index {@code categories_name_lower_key}). The description is shown to users and is also what
 * the AI classifier reads to pick a category, so it should say what belongs here.
 */
@Entity
@Table(name = "categories")
public class Category extends AuditedEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, length = 60)
	private String name;

	@Column(nullable = false, length = 500)
	private String description;

	@Column(nullable = false)
	private boolean active = true;

	/** For JPA only. */
	protected Category() {
	}

	/** Creates an active category. Name and description must already be trimmed. */
	public Category(String name, String description) {
		this.name = Objects.requireNonNull(name, "name must not be null");
		this.description = Objects.requireNonNull(description, "description must not be null");
	}

	public void rename(String name) {
		this.name = Objects.requireNonNull(name, "name must not be null");
	}

	public void describe(String description) {
		this.description = Objects.requireNonNull(description, "description must not be null");
	}

	public void activate() {
		this.active = true;
	}

	public void deactivate() {
		this.active = false;
	}

	public Long getId() {
		return id;
	}

	public String getName() {
		return name;
	}

	public String getDescription() {
		return description;
	}

	public boolean isActive() {
		return active;
	}

	/** Two categories are equal when they are the same database row. */
	@Override
	public boolean equals(Object other) {
		return this == other || (other instanceof Category category && id != null && id.equals(category.id));
	}

	@Override
	public int hashCode() {
		return Category.class.hashCode();
	}

	@Override
	public String toString() {
		return "Category[id=" + id + ", name=" + name + ", active=" + active + "]";
	}

}
