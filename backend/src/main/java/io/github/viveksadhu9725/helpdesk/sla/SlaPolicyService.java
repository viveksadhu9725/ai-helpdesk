package io.github.viveksadhu9725.helpdesk.sla;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.sla.dto.SlaPolicyResponse;
import io.github.viveksadhu9725.helpdesk.sla.dto.UpdateSlaPolicyRequest;
import io.github.viveksadhu9725.helpdesk.user.AdminAccess;

/**
 * SLA policies: everyone signed in reads them, admins change them, and tickets use
 * {@link #dueTimes} to get their deadlines.
 */
@Service
public class SlaPolicyService {

	static final String FIRST_RESPONSE_NOT_BEFORE_RESOLUTION = "First response minutes must be less than "
			+ "resolution minutes.";

	private static final Logger log = LoggerFactory.getLogger(SlaPolicyService.class);

	private final SlaPolicyRepository policies;

	private final AdminAccess adminAccess;

	public SlaPolicyService(SlaPolicyRepository policies, AdminAccess adminAccess) {
		this.policies = policies;
		this.adminAccess = adminAccess;
	}

	/** All four policies, from LOW to URGENT. */
	@Transactional(readOnly = true)
	public List<SlaPolicyResponse> list() {
		return policies.findAll()
			.stream()
			.sorted(Comparator.comparing(SlaPolicy::getPriority))
			.map(SlaPolicyMapper::toResponse)
			.toList();
	}

	/**
	 * Replaces the targets of one priority. Only new deadlines use them: tickets that already have
	 * due times keep them until their priority changes.
	 *
	 * @throws ForbiddenException if the caller is no longer an active admin
	 * @throws RequestValidationException if the first response is not due before the resolution
	 */
	@Transactional
	public SlaPolicyResponse update(long actorId, Priority priority, UpdateSlaPolicyRequest request) {
		adminAccess.requireActiveAdmin(actorId);
		if (request.firstResponseMinutes() >= request.resolutionMinutes()) {
			throw new RequestValidationException(
					List.of(new FieldViolation("firstResponseMinutes", FIRST_RESPONSE_NOT_BEFORE_RESOLUTION)));
		}
		SlaPolicy policy = find(priority);
		String before = policy.getFirstResponseMinutes() + "/" + policy.getResolutionMinutes();
		policy.changeTimes(request.firstResponseMinutes(), request.resolutionMinutes());
		// Flush now so updatedAt in the response is the stored one.
		policies.saveAndFlush(policy);
		log.info("Admin {} changed the {} SLA policy from {} to {}/{} minutes", actorId, priority, before,
				request.firstResponseMinutes(), request.resolutionMinutes());
		return SlaPolicyMapper.toResponse(policy);
	}

	/**
	 * The due times for a ticket of this priority whose SLA clock starts at {@code from}, using the
	 * current policy.
	 *
	 * @throws IllegalStateException if the policy row is missing, which only a broken database can
	 * cause (migration V6 creates all four and nothing deletes them)
	 */
	@Transactional(readOnly = true)
	public SlaDueTimes dueTimes(Priority priority, Instant from) {
		return find(priority).dueTimes(from);
	}

	private SlaPolicy find(Priority priority) {
		return policies.findById(priority)
			.orElseThrow(() -> new IllegalStateException("No SLA policy for priority " + priority));
	}

}
