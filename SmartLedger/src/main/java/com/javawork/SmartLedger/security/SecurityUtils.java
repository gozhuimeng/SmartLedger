package com.javawork.SmartLedger.security;

import org.springframework.security.oauth2.jwt.Jwt;

import com.javawork.SmartLedger.common.BizException;
import com.javawork.SmartLedger.common.ErrorCode;

public final class SecurityUtils {

	private SecurityUtils() {
	}

	public static Long currentUserId(Jwt jwt) {
		if (jwt == null || jwt.getSubject() == null) {
			throw new BizException(ErrorCode.UNAUTHORIZED);
		}
		try {
			return Long.valueOf(jwt.getSubject());
		}
		catch (NumberFormatException ex) {
			throw new BizException(ErrorCode.UNAUTHORIZED);
		}
	}

}
