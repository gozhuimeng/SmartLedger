package com.javawork.SmartLedger.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
@EnableConfigurationProperties(VoiceProperties.class)
public class VoiceConfig {

	@Bean(name = "voiceTurnExecutor")
	public ThreadPoolTaskExecutor voiceTurnExecutor() {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setCorePoolSize(4);
		executor.setMaxPoolSize(8);
		executor.setQueueCapacity(100);
		executor.setThreadNamePrefix("voice-turn-");
		executor.initialize();
		return executor;
	}

}
