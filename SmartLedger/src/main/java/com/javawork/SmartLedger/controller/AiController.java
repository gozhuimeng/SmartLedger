package com.javawork.SmartLedger.controller;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.javawork.SmartLedger.common.BizException;
import com.javawork.SmartLedger.common.ErrorCode;
import com.javawork.SmartLedger.common.Result;
import com.javawork.SmartLedger.dto.AiChatRequest;
import com.javawork.SmartLedger.security.SecurityUtils;
import com.javawork.SmartLedger.service.AiChatService;
import com.javawork.SmartLedger.vo.AiChatResponse;
import com.javawork.SmartLedger.vo.AiProgressEvent;
import com.javawork.SmartLedger.vo.ChatHistoryPageResponse;
import com.javawork.SmartLedger.vo.ChatMessageResponse;

@RestController
@RequestMapping("/api/ai")
public class AiController {

	private static final Logger log = LoggerFactory.getLogger(AiController.class);

	private final AiChatService aiChatService;

	private final ObjectMapper objectMapper;

	private final ThreadPoolTaskExecutor aiChatExecutor;

	public AiController(AiChatService aiChatService, ObjectMapper objectMapper,
			@Qualifier("aiChatExecutor") ThreadPoolTaskExecutor aiChatExecutor) {
		this.aiChatService = aiChatService;
		this.objectMapper = objectMapper;
		this.aiChatExecutor = aiChatExecutor;
	}

	@PostMapping("/chat")
	public Result<AiChatResponse> chat(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody AiChatRequest request) {
		return Result.ok(this.aiChatService.chat(SecurityUtils.currentUserId(jwt), request));
	}

	/**
	 * 流式响应：阶段进度通过 status 事件推送，模型回复正文通过 token 事件逐段推送，结束后通过 done 事件返回完整结果。
	 */
	@PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	public SseEmitter chatStream(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody AiChatRequest request) {
		Long userId = SecurityUtils.currentUserId(jwt);
		SseEmitter emitter = new SseEmitter(180000L);
		this.aiChatExecutor.execute(() -> streamChat(userId, request, emitter));
		return emitter;
	}

	private void streamChat(Long userId, AiChatRequest request, SseEmitter emitter) {
		Consumer<AiProgressEvent> listener = (event) -> {
			try {
				sendEvent(emitter, "status", event);
			}
			catch (Exception ignored) {
				// 客户端断开或阶段事件发送失败时继续完成对话，最终结果发送失败会结束连接
			}
		};
		try {
			AiChatResponse response = this.aiChatService.chatStream(userId, request, listener, (token) -> {
				try {
					sendEvent(emitter, "token", Map.of("content", token));
				}
				catch (Exception ignored) {
					// 客户端断开或 token 发送失败时继续消费模型流，最终结果发送失败会结束连接
				}
			}, (update) -> {
				try {
					sendEvent(emitter, "draft_update", update);
				}
				catch (Exception ignored) {
					// 客户端断开或草稿事件发送失败时继续完成对话
				}
			});
			try {
				sendEvent(emitter, "done", Result.ok(response));
				emitter.complete();
			}
			catch (Exception ex) {
				emitter.completeWithError(ex);
			}
		}
		catch (BizException ex) {
			sendErrorAndComplete(emitter, Result.error(ex.getCode(), ex.getMessage()));
		}
		catch (Exception ex) {
			log.error("AI stream chat failed: {}", ex.getClass().getSimpleName() + ": " + ex.getMessage());
			sendErrorAndComplete(emitter, Result.error(ErrorCode.INTERNAL_ERROR.getCode(), "服务器内部错误"));
		}
	}

	private void sendErrorAndComplete(SseEmitter emitter, Result<Void> error) {
		try {
			sendEvent(emitter, "error", error);
			emitter.complete();
		}
		catch (Exception ex) {
			emitter.completeWithError(ex);
		}
	}

	private void sendEvent(SseEmitter emitter, String name, Object payload) throws Exception {
		String json = this.objectMapper.writeValueAsString(payload);
		emitter.send(SseEmitter.event().name(name).data(json));
	}

	@GetMapping("/chat/history")
	public Result<List<ChatMessageResponse>> history(@AuthenticationPrincipal Jwt jwt,
			@RequestParam String sessionId) {
		return Result.ok(this.aiChatService.history(SecurityUtils.currentUserId(jwt), sessionId));
	}

	@GetMapping("/chat/history/page")
	public Result<ChatHistoryPageResponse> historyPage(@AuthenticationPrincipal Jwt jwt,
			@RequestParam(required = false) String sessionId,
			@RequestParam(defaultValue = "20") int limit,
			@RequestParam(required = false) Long beforeId) {
		return Result.ok(this.aiChatService.historyPage(SecurityUtils.currentUserId(jwt), sessionId, limit, beforeId));
	}

}
