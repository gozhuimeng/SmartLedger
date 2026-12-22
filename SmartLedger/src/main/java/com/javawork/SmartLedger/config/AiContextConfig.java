package com.javawork.SmartLedger.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
@EnableConfigurationProperties(AiContextProperties.class)
public class AiContextConfig {

	@Bean(name = "aiCompactionExecutor")
	public ThreadPoolTaskExecutor aiCompactionExecutor() {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setCorePoolSize(1);
		executor.setMaxPoolSize(2);
		executor.setQueueCapacity(50);
		executor.setThreadNamePrefix("ai-compaction-");
		executor.initialize();
		return executor;
	}

	@Bean(name = "aiChatExecutor")
	public ThreadPoolTaskExecutor aiChatExecutor() {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setCorePoolSize(4);
		executor.setMaxPoolSize(8);
		executor.setQueueCapacity(50);
		executor.setThreadNamePrefix("ai-chat-");
		executor.initialize();
		return executor;
	}

}
