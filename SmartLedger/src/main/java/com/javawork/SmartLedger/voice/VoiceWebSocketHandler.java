package com.javawork.SmartLedger.voice;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.javawork.SmartLedger.config.VoiceProperties;
import com.javawork.SmartLedger.security.SecurityUtils;
import com.javawork.SmartLedger.service.AiContextService;
import com.javawork.SmartLedger.service.VoiceTurnFactory;

/**
 * 浏览器实时语音 WebSocket 入口（/ws/ai/voice）。
 * 首帧通过 auth 消息传入现有 JWT，随后 start 携带 sessionId 与 pendingBill。
 */
@Component
public class VoiceWebSocketHandler extends TextWebSocketHandler {

	private static final Logger log = LoggerFactory.getLogger(VoiceWebSocketHandler.class);

	private final ObjectMapper objectMapper;

	private final JwtDecoder jwtDecoder;

	private final VoiceProperties properties;

	private final VoiceTurnFactory turnFactory;

	private final ThreadPoolTaskExecutor turnExecutor;

	private final AiContextService contextService;

	private final Map<String, VoiceConnection> connections = new ConcurrentHashMap<>();

	public VoiceWebSocketHandler(ObjectMapper objectMapper, JwtDecoder jwtDecoder, VoiceProperties properties,
			VoiceTurnFactory turnFactory, @Qualifier("voiceTurnExecutor") ThreadPoolTaskExecutor turnExecutor,
			AiContextService contextService) {
		this.objectMapper = objectMapper;
		this.jwtDecoder = jwtDecoder;
		this.properties = properties;
		this.turnFactory = turnFactory;
		this.turnExecutor = turnExecutor;
		this.contextService = contextService;
	}

	@Override
	public void afterConnectionEstablished(WebSocketSession session) {
		VoiceConnection connection = new VoiceConnection(session, this.objectMapper, this.properties, this.turnFactory,
				this.turnExecutor, this.contextService);
		this.connections.put(session.getId(), connection);
		log.debug("voice ws connected: {}", session.getId());
	}

	@Override
	protected void handleTextMessage(WebSocketSession session, TextMessage message) {
		VoiceConnection connection = this.connections.get(session.getId());
		if (connection == null) {
			return;
		}
		JsonNode payload;
		try {
			payload = this.objectMapper.readTree(message.getPayload());
		}
		catch (Exception ex) {
			connection.sendEvent(Map.of("type", "error", "stage", "protocol", "message", "消息格式错误"));
			return;
		}
		String type = payload.path("type").asText("");
		if (!connection.isAuthenticated()) {
			if (!"auth".equals(type)) {
				connection.sendEvent(Map.of("type", "error", "stage", "auth", "message", "请先完成登录鉴权"));
				return;
			}
			authenticate(connection, payload);
			return;
		}
		connection.handleText(payload);
	}

	private void authenticate(VoiceConnection connection, JsonNode payload) {
		String token = payload.path("token").asText("");
		try {
			Jwt jwt = this.jwtDecoder.decode(token);
			Long userId = SecurityUtils.currentUserId(jwt);
			connection.authenticate(userId);
			connection.sendEvent(Map.of("type", "auth_ok"));
		}
		catch (Exception ex) {
			connection.sendEvent(Map.of("type", "error", "stage", "auth", "message", "登录已过期，请重新登录"));
		}
	}

	@Override
	protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
		VoiceConnection connection = this.connections.get(session.getId());
		if (connection == null) {
			return;
		}
		ByteBuffer buffer = message.getPayload();
		byte[] audio = new byte[buffer.remaining()];
		buffer.get(audio);
		connection.handleAudio(audio);
	}

	@Override
	public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
		VoiceConnection connection = this.connections.remove(session.getId());
		if (connection != null) {
			connection.close();
		}
		log.debug("voice ws closed: {} status={}", session.getId(), status.getCode());
	}

	@Override
	public void handleTransportError(WebSocketSession session, Throwable exception) {
		log.debug("voice ws transport error: {}: {}", session.getId(), exception.toString());
		VoiceConnection connection = this.connections.remove(session.getId());
		if (connection != null) {
			connection.close();
		}
	}

}
