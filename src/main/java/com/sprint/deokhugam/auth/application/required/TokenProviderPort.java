package com.sprint.deokhugam.auth.application.required;

import com.sprint.deokhugam.auth.domain.AuthPrincipal;
import com.sprint.deokhugam.auth.domain.TokenPair;

public interface TokenProviderPort {

  TokenPair issueTokenPair(AuthPrincipal principal, String familyId);

  AuthPrincipal parseAccessToken(String token);
}
