package io.github.viveksadhu9725.helpdesk.settings;

import java.time.Instant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/** Stored settings, by key. */
public interface AppSettingRepository extends JpaRepository<AppSetting, String> {

	/**
	 * Inserts the setting, or replaces it if it is already stored. One statement, so two admins
	 * changing the same setting for the first time at once can't both try to insert it; the later
	 * one simply wins.
	 */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query(value = """
			insert into app_settings (key, value, updated_at, updated_by)
			values (:key, :value, :updatedAt, :updatedBy)
			on conflict (key) do update
			set value = excluded.value, updated_at = excluded.updated_at, updated_by = excluded.updated_by
			""", nativeQuery = true)
	void upsert(String key, String value, Instant updatedAt, long updatedBy);

}
