package io.github.viveksadhu9725.helpdesk.settings;

import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.NotFoundException;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.settings.dto.SettingResponse;
import io.github.viveksadhu9725.helpdesk.settings.dto.UpdateSettingRequest;
import io.github.viveksadhu9725.helpdesk.user.AdminAccess;

/**
 * App-wide settings. Other code reads them with {@link #getBoolean} and {@link #getInt}; admins
 * read and change them through the API. Only the keys in {@link SettingKey} exist, and a setting
 * nobody has changed has its default from there.
 */
@Service
public class SettingsService {

	static final String UNKNOWN_SETTING = "Unknown setting";

	private static final Logger log = LoggerFactory.getLogger(SettingsService.class);

	private final AppSettingRepository settings;

	private final AdminAccess adminAccess;

	private final Clock clock;

	public SettingsService(AppSettingRepository settings, AdminAccess adminAccess, Clock clock) {
		this.settings = settings;
		this.adminAccess = adminAccess;
		this.clock = clock;
	}

	/**
	 * The value in effect for a BOOLEAN setting.
	 *
	 * @throws IllegalArgumentException if the setting is not a BOOLEAN
	 */
	@Transactional(readOnly = true)
	public boolean getBoolean(SettingKey key) {
		requireType(key, SettingType.BOOLEAN);
		return (Boolean) key.typedValue(effectiveValue(key, settings.findById(key.key())));
	}

	/**
	 * The value in effect for an INTEGER setting.
	 *
	 * @throws IllegalArgumentException if the setting is not an INTEGER
	 */
	@Transactional(readOnly = true)
	public int getInt(SettingKey key) {
		requireType(key, SettingType.INTEGER);
		return (Integer) key.typedValue(effectiveValue(key, settings.findById(key.key())));
	}

	/**
	 * Every setting, in the order of {@link SettingKey}.
	 *
	 * @throws ForbiddenException if the caller is no longer an active admin
	 */
	@Transactional(readOnly = true)
	public List<SettingResponse> list(long actorId) {
		adminAccess.requireActiveAdmin(actorId);
		Map<String, AppSetting> stored = settings.findAll()
			.stream()
			.collect(Collectors.toMap(AppSetting::getKey, Function.identity()));
		return Arrays.stream(SettingKey.values())
			.map(key -> toResponse(key, Optional.ofNullable(stored.get(key.key()))))
			.toList();
	}

	/**
	 * @throws ForbiddenException if the caller is no longer an active admin
	 * @throws NotFoundException if there is no setting with this key
	 */
	@Transactional(readOnly = true)
	public SettingResponse get(long actorId, String key) {
		adminAccess.requireActiveAdmin(actorId);
		SettingKey setting = known(key);
		return toResponse(setting, settings.findById(setting.key()));
	}

	/**
	 * Stores a new value for a setting, recording when and by whom. The value is checked against
	 * the setting's type and range and stored in its canonical form.
	 *
	 * @throws ForbiddenException if the caller is no longer an active admin
	 * @throws NotFoundException if there is no setting with this key
	 * @throws RequestValidationException if the value is not valid for the setting (field {@code value})
	 */
	@Transactional
	public SettingResponse update(long actorId, String key, UpdateSettingRequest request) {
		adminAccess.requireActiveAdmin(actorId);
		SettingKey setting = known(key);
		Optional<String> violation = setting.violation(request.value());
		if (violation.isPresent()) {
			throw new RequestValidationException(List.of(new FieldViolation("value", violation.get())));
		}
		String value = setting.canonical(request.value());
		String before = effectiveValue(setting, settings.findById(setting.key()));
		settings.upsert(setting.key(), value, clock.instant(), actorId);
		log.info("Admin {} set {} from {} to {}", actorId, setting.key(), before, value);
		return toResponse(setting, settings.findById(setting.key()));
	}

	private SettingResponse toResponse(SettingKey key, Optional<AppSetting> stored) {
		return new SettingResponse(key.key(), key.type(), key.typedValue(effectiveValue(key, stored)),
				key.typedValue(key.defaultValue()), stored.isPresent(), key.min(), key.max(), key.description(),
				stored.map(AppSetting::getUpdatedAt).orElse(null), stored.map(AppSetting::getUpdatedBy).orElse(null));
	}

	/**
	 * The stored value, or the default when nothing is stored. A stored value that is no longer
	 * valid (only possible by editing the database by hand, or after narrowing a range) falls back
	 * to the default with a warning, so one bad row can't break every ticket operation that reads
	 * the setting.
	 */
	private static String effectiveValue(SettingKey key, Optional<AppSetting> stored) {
		if (stored.isEmpty()) {
			return key.defaultValue();
		}
		String value = stored.get().getValue();
		Optional<String> violation = key.violation(value);
		if (violation.isPresent()) {
			log.warn("Stored value of setting {} is invalid ({}); using the default {}", key.key(), violation.get(),
					key.defaultValue());
			return key.defaultValue();
		}
		return key.canonical(value);
	}

	private static SettingKey known(String key) {
		return SettingKey.fromKey(key).orElseThrow(() -> new NotFoundException(UNKNOWN_SETTING));
	}

	private static void requireType(SettingKey key, SettingType type) {
		if (key.type() != type) {
			throw new IllegalArgumentException("Setting " + key.key() + " is " + key.type() + ", not " + type);
		}
	}

}
