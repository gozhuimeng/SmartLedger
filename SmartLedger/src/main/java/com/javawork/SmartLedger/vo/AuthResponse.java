package com.javawork.SmartLedger.vo;

public record AuthResponse(String token, String tokenType, long expiresIn, UserInfo user) {
}
