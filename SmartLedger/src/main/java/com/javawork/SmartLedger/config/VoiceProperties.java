package com.javawork.SmartLedger.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.voice")
public record VoiceProperties(String sidecarUrl, String ttsModel, String ttsVoice, String ttsStyle,
		double playbackRate, int contextWaitSeconds, int ttsTimeoutSeconds, int ttsFirstAudioTimeoutSeconds,
		int ttsIdleTimeoutSeconds, String llmModel, String llmThinking) {
}
