package com.javawork.SmartLedger.controller;

import java.util.List;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.javawork.SmartLedger.common.Result;
import com.javawork.SmartLedger.dto.AiChatRequest;
import com.javawork.SmartLedger.security.SecurityUtils;
import com.javawork.SmartLedger.service.AiChatService;
import com.javawork.SmartLedger.vo.AiChatResponse;
import com.javawork.SmartLedger.vo.ChatMessageResponse;

@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
public class AiController {

	private final AiChatService aiChatService;

	@PostMapping("/chat")
	public Result<AiChatResponse> chat(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody AiChatRequest request) {
		return Result.ok(this.aiChatService.chat(SecurityUtils.currentUserId(jwt), request));
	}

	@GetMapping("/chat/history")
	public Result<List<ChatMessageResponse>> history(@AuthenticationPrincipal Jwt jwt,
			@RequestParam String sessionId) {
		return Result.ok(this.aiChatService.history(SecurityUtils.currentUserId(jwt), sessionId));
	}

}
