package com.javawork.SmartLedger.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.util.StringUtils;

/**
 * 自动加载项目本地 .env（UTF-8）并作为 Spring 属性源。
 * 约定 KEY=VALUE，一行一条，支持空行、# 注释和 export 前缀。
 * 默认查找当前目录 .env、SmartLedger/.env，也可用 SMARTLEDGER_ENV_FILE 指定路径。
 */
public class DotenvEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

	private static final Logger log = LoggerFactory.getLogger(DotenvEnvironmentPostProcessor.class);

	private static final String SOURCE_NAME = "smartledgerDotenv";

	@Override
	public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
		Path envFile = resolveEnvFile();
		if (envFile == null) {
			return;
		}
		try {
			Map<String, Object> values = parse(envFile);
			if (values.isEmpty()) {
				return;
			}
			MapPropertySource source = new MapPropertySource(SOURCE_NAME, values);
			if (environment.getPropertySources().contains(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME)) {
				environment.getPropertySources()
					.addAfter(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, source);
			}
			else {
				environment.getPropertySources().addFirst(source);
			}
			log.info("Loaded local env config: {} ({} keys)", envFile.toAbsolutePath(), values.size());
		}
		catch (IOException ex) {
			log.warn("Could not load local env config {}: {}", envFile, ex.getMessage());
		}
	}

	private Path resolveEnvFile() {
		String explicit = System.getenv("SMARTLEDGER_ENV_FILE");
		if (StringUtils.hasText(explicit)) {
			Path path = Path.of(explicit.trim());
			if (Files.isRegularFile(path)) {
				return path;
			}
			log.warn("SMARTLEDGER_ENV_FILE is set but file does not exist: {}", path);
		}
		List<Path> candidates = List.of(Path.of(".env"), Path.of("SmartLedger", ".env"),
				Path.of("..", "SmartLedger", ".env"));
		for (Path candidate : candidates) {
			if (Files.isRegularFile(candidate)) {
				return candidate;
			}
		}
		return null;
	}

	private Map<String, Object> parse(Path file) throws IOException {
		Map<String, Object> values = new LinkedHashMap<>();
		List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
		for (String rawLine : lines) {
			String line = rawLine.strip();
			if (line.isEmpty() || line.startsWith("#")) {
				continue;
			}
			if (line.startsWith("export ")) {
				line = line.substring(7).strip();
			}
			int index = line.indexOf('=');
			if (index <= 0) {
				continue;
			}
			String key = line.substring(0, index).strip();
			String value = line.substring(index + 1).strip();
			if (value.length() >= 2
					&& ((value.startsWith("\"") && value.endsWith("\""))
							|| (value.startsWith("'") && value.endsWith("'")))) {
				value = value.substring(1, value.length() - 1);
			}
			if (!key.isEmpty()) {
				values.put(key, value);
			}
		}
		return values;
	}

	@Override
	public int getOrder() {
		return Ordered.LOWEST_PRECEDENCE;
	}

}
