package io.github.viveksadhu9725.helpdesk.auth;

import io.github.viveksadhu9725.helpdesk.auth.RefreshTokenService.IssuedRefreshToken;
import io.github.viveksadhu9725.helpdesk.auth.dto.AuthResponse;

/**
 * What a successful sign-up, login or refresh produces: the JSON body for the client and the
 * refresh token, which the controller puts in a cookie instead of the body.
 */
public record AuthSession(AuthResponse response, IssuedRefreshToken refreshToken) {
}
