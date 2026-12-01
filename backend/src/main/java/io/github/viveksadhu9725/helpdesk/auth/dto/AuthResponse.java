package io.github.viveksadhu9725.helpdesk.auth.dto;

import io.github.viveksadhu9725.helpdesk.auth.JwtService.AccessToken;
import io.github.viveksadhu9725.helpdesk.user.dto.UserResponse;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What sign-up and login return: a short-lived access token and the signed-in user.
 *
 * @param accessToken send it as {@code Authorization: Bearer <accessToken>}
 * @param tokenType always "Bearer"
 * @param expiresIn seconds until the access token expires
 */
public record AuthResponse(
		@Schema(example = "eyJ0eXAiOiJKV1QiLCJhbGciOiJIUzI1NiJ9.eyJzdWIiOiI0MiJ9.c2lnbmF0dXJl") String accessToken,
		@Schema(example = "Bearer") String tokenType,
		@Schema(example = "900") long expiresIn,
		UserResponse user) {

	public static final String BEARER = "Bearer";

	public static AuthResponse of(AccessToken token, UserResponse user) {
		return new AuthResponse(token.value(), BEARER, token.expiresInSeconds(), user);
	}

	/** The token is a credential, so it never appears in logs. */
	@Override
	public String toString() {
		return "AuthResponse[tokenType=" + tokenType + ", expiresIn=" + expiresIn + ", user=" + user + "]";
	}

}
