package com.javawork.SmartLedger.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.ai.context")
public record AiContextProperties(int maxMessages, int maxChars, int keepRecentMessages, int summaryMaxChars) {
}
