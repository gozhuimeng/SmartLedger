package com.javawork.SmartLedger.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

import com.javawork.SmartLedger.voice.VoiceWebSocketHandler;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

	private final VoiceWebSocketHandler voiceWebSocketHandler;

	public WebSocketConfig(VoiceWebSocketHandler voiceWebSocketHandler) {
		this.voiceWebSocketHandler = voiceWebSocketHandler;
	}

	@Override
	public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
		registry.addHandler(this.voiceWebSocketHandler, "/ws/ai/voice").setAllowedOriginPatterns("*");
	}

}
