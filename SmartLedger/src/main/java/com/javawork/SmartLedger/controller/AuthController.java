package com.javawork.SmartLedger.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.javawork.SmartLedger.common.Result;
import com.javawork.SmartLedger.dto.LoginRequest;
import com.javawork.SmartLedger.dto.RegisterRequest;
import com.javawork.SmartLedger.security.SecurityUtils;
import com.javawork.SmartLedger.service.AuthService;
import com.javawork.SmartLedger.vo.AuthResponse;
import com.javawork.SmartLedger.vo.UserInfo;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

	private final AuthService authService;

	@PostMapping("/register")
	public Result<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
		return Result.ok(this.authService.register(request));
	}

	@PostMapping("/login")
	public Result<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
		return Result.ok(this.authService.login(request));
	}

	@GetMapping("/me")
	public Result<UserInfo> me(@AuthenticationPrincipal Jwt jwt) {
		return Result.ok(this.authService.getCurrentUser(SecurityUtils.currentUserId(jwt)));
	}

}
