package io.github.viveksadhu9725.helpdesk.sla;

import io.github.viveksadhu9725.helpdesk.sla.dto.SlaPolicyResponse;

/** Converts SLA policies to API responses, so the entity never leaves the service layer. */
public final class SlaPolicyMapper {

	private SlaPolicyMapper() {
	}

	public static SlaPolicyResponse toResponse(SlaPolicy policy) {
		return new SlaPolicyResponse(policy.getPriority(), policy.getFirstResponseMinutes(),
				policy.getResolutionMinutes(), policy.getUpdatedAt());
	}

}
