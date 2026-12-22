package com.javawork.SmartLedger.voice;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.javawork.SmartLedger.config.VoiceProperties;

/**
 * MiMo 流式 TTS 客户端，直接按 OpenAI 兼容 SSE 解析 PCM16 分片。
 * 仅用于 mimo-v2.5-tts 的真实流式输出（24kHz 单声道 PCM16LE）。
 */
@Service
public class TtsClient {

	private static final Logger log = LoggerFactory.getLogger(TtsClient.class);

	private static final int SAMPLE_RATE = 24000;

	private final HttpClient httpClient;

	private final ScheduledExecutorService watchdog;

	private final ObjectMapper objectMapper;

	private final VoiceProperties properties;

	private final String completionsUrl;

	private final String apiKey;

	public TtsClient(@Value("${spring.ai.openai.base-url:https://api.openai.com/v1}") String baseUrl,
			@Value("${spring.ai.openai.api-key:}") String apiKey, VoiceProperties properties,
			ObjectMapper objectMapper) {
		this.apiKey = apiKey;
		this.properties = properties;
		this.objectMapper = objectMapper;
		this.completionsUrl = baseUrl.replaceAll("/+$", "") + "/chat/completions";
		this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
		this.watchdog = Executors.newSingleThreadScheduledExecutor((runnable) -> {
			Thread thread = new Thread(runnable, "voice-tts-watchdog");
			thread.setDaemon(true);
			return thread;
		});
	}

	public TtsStream createStream(String text, String voice, String style) {
		return new TtsStream(text, voice, style == null ? "" : style);
	}

	public static double pcmDurationSeconds(long pcmBytes) {
		return pcmBytes / 2.0 / SAMPLE_RATE;
	}

	public final class TtsStream {

		private final String text;

		private final String voice;

		private final String style;

		private final AtomicBoolean cancelled = new AtomicBoolean(false);

		private final AtomicBoolean timedOut = new AtomicBoolean(false);

		private final AtomicBoolean firstAudioSeen = new AtomicBoolean(false);

		private final AtomicReference<CompletableFuture<HttpResponse<InputStream>>> pendingFuture = new AtomicReference<>();

		private final AtomicReference<InputStream> streamRef = new AtomicReference<>();

		private volatile long bytesReceived;

		private TtsStream(String text, String voice, String style) {
			this.text = text;
			this.voice = voice;
			this.style = style;
		}

		public long bytesReceived() {
			return this.bytesReceived;
		}

		public void cancel() {
			if (!this.cancelled.compareAndSet(false, true)) {
				return;
			}
			CompletableFuture<HttpResponse<InputStream>> future = this.pendingFuture.getAndSet(null);
			if (future != null) {
				future.cancel(true);
			}
			closeQuietly(this.streamRef.getAndSet(null));
		}

		/**
		 * 阻塞读取 TTS 流，每收到一个 PCM16 分片立即回调。
		 */
		public void consume(Consumer<byte[]> onPcm) {
			if (this.cancelled.get()) {
				return;
			}
			long totalNanos = TimeUnit.SECONDS.toNanos(Math.max(1, TtsClient.this.properties.ttsTimeoutSeconds()));
			long firstAudioNanos = TimeUnit.SECONDS.toNanos(
					Math.max(1, TtsClient.this.properties.ttsFirstAudioTimeoutSeconds()));
			long idleNanos = TimeUnit.SECONDS.toNanos(Math.max(1, TtsClient.this.properties.ttsIdleTimeoutSeconds()));
			long startedAt = System.nanoTime();
			long totalDeadline = startedAt + totalNanos;
			AtomicLong activityDeadline = new AtomicLong(startedAt + firstAudioNanos);

			byte[] payloadBytes = buildPayload();
			HttpRequest request = HttpRequest.newBuilder(URI.create(TtsClient.this.completionsUrl))
				.timeout(Duration.ofSeconds(Math.max(10, TtsClient.this.properties.ttsTimeoutSeconds())))
				.header("Authorization", "Bearer " + TtsClient.this.apiKey)
				.header("Content-Type", "application/json")
				.header("Accept", "text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofByteArray(payloadBytes))
				.build();

			CompletableFuture<HttpResponse<InputStream>> future = TtsClient.this.httpClient.sendAsync(request,
					HttpResponse.BodyHandlers.ofInputStream());
			this.pendingFuture.set(future);
			if (this.cancelled.get()) {
				future.cancel(true);
				return;
			}

			InputStream input = null;
			ScheduledFuture<?> watchdogTask = null;
			try {
				HttpResponse<InputStream> response = future.get(Math.max(10,
						TtsClient.this.properties.ttsTimeoutSeconds()), TimeUnit.SECONDS);
				input = response.body();
				InputStream existing = this.streamRef.getAndSet(input);
				if (existing != null && existing != input) {
					closeQuietly(existing);
				}
				if (this.cancelled.get()) {
					closeQuietly(input);
					return;
				}
				if (response.statusCode() != 200) {
					String error = readSmallText(input);
					throw new TtsException("TTS HTTP " + response.statusCode() + ": " + error);
				}

				InputStream finalInput = input;
				watchdogTask = TtsClient.this.watchdog.scheduleAtFixedRate(() -> {
					long now = System.nanoTime();
					boolean expired = now > activityDeadline.get() || now > totalDeadline;
					if (expired) {
						this.timedOut.set(true);
					}
					if (expired || this.cancelled.get()) {
						closeQuietly(finalInput);
					}
				}, 100, 100, TimeUnit.MILLISECONDS);

				BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
				while (!this.cancelled.get()) {
					String line = reader.readLine();
					if (line == null) {
						break;
					}
					line = line.trim();
					if (!line.startsWith("data:")) {
						continue;
					}
					String token = line.substring(5).trim();
					if (token.isEmpty()) {
						continue;
					}
					if ("[DONE]".equals(token)) {
						break;
					}
					JsonNode event = TtsClient.this.objectMapper.readTree(token);
					if (event == null || event.isNull()) {
						continue;
					}
					JsonNode error = event.get("error");
					if (error != null && !error.isNull()) {
						throw new TtsException("TTS stream error: " + error);
					}
					JsonNode choices = event.path("choices");
					if (!choices.isArray() || choices.isEmpty()) {
						continue;
					}
					JsonNode delta = choices.get(0).path("delta");
					JsonNode audio = delta.path("audio");
					if (!audio.isObject()) {
						continue;
					}
					JsonNode dataNode = audio.get("data");
					if (dataNode == null || dataNode.isNull()) {
						continue;
					}
					String base64 = dataNode.asText();
					if (base64 == null || base64.isEmpty()) {
						continue;
					}
					byte[] pcm;
					try {
						pcm = Base64.getDecoder().decode(base64);
					}
					catch (IllegalArgumentException ex) {
						throw new TtsException("TTS audio base64 decode failed: " + ex.getMessage());
					}
					if (pcm.length == 0) {
						continue;
					}
					if (this.firstAudioSeen.compareAndSet(false, true)) {
						log.debug("TTS first audio chunk: {} bytes", pcm.length);
					}
					activityDeadline.set(System.nanoTime() + idleNanos);
					this.bytesReceived += pcm.length;
					onPcm.accept(pcm);
				}
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				if (!this.cancelled.get()) {
					throw new TtsException("TTS interrupted");
				}
			}
			catch (java.util.concurrent.CancellationException ex) {
				if (!this.cancelled.get()) {
					throw new TtsException("TTS cancelled unexpectedly");
				}
			}
			catch (java.util.concurrent.TimeoutException ex) {
				throw new TtsException("TTS timeout after " + TtsClient.this.properties.ttsTimeoutSeconds() + "s");
			}
			catch (java.util.concurrent.ExecutionException ex) {
				if (this.cancelled.get()) {
					return;
				}
				Throwable cause = ex.getCause() == null ? ex : ex.getCause();
				throw new TtsException("TTS connection error: " + cause);
			}
			catch (IOException ex) {
				if (this.cancelled.get()) {
					return;
				}
				if (this.timedOut.get()) {
					if (this.firstAudioSeen.get()) {
						throw new TtsException("TTS stream idle timeout after "
								+ TtsClient.this.properties.ttsIdleTimeoutSeconds() + "s");
					}
					throw new TtsException("TTS first audio timeout after "
							+ TtsClient.this.properties.ttsFirstAudioTimeoutSeconds() + "s");
				}
				throw new TtsException("TTS read error: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
			}
			catch (CompletionException ex) {
				if (this.cancelled.get()) {
					return;
				}
				Throwable cause = ex.getCause() == null ? ex : ex.getCause();
				throw new TtsException("TTS connection error: " + cause);
			}
			catch (RuntimeException ex) {
				if (this.cancelled.get()) {
					return;
				}
				if (ex instanceof TtsException ttsException) {
					throw ttsException;
				}
				throw new TtsException("TTS failed: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
			}
			finally {
				if (watchdogTask != null) {
					watchdogTask.cancel(false);
				}
				closeQuietly(input);
				this.streamRef.compareAndSet(input, null);
				this.pendingFuture.compareAndSet(future, null);
			}
		}

		private byte[] buildPayload() {
			Map<String, Object> payload = new LinkedHashMap<>();
			payload.put("model", TtsClient.this.properties.ttsModel());
			payload.put("messages", List.of(Map.of("role", "user", "content", this.style),
					Map.of("role", "assistant", "content", this.text)));
			Map<String, Object> audio = new LinkedHashMap<>();
			audio.put("format", "pcm16");
			audio.put("voice", this.voice);
			payload.put("audio", audio);
			payload.put("stream", true);
			try {
				return TtsClient.this.objectMapper.writeValueAsBytes(payload);
			}
			catch (Exception ex) {
				throw new TtsException("TTS payload encode failed: " + ex.getMessage());
			}
		}

		private String readSmallText(InputStream input) {
			try {
				byte[] bytes = input.readNBytes(1024);
				return new String(bytes, StandardCharsets.UTF_8);
			}
			catch (IOException ex) {
				return "";
			}
		}

		private void closeQuietly(InputStream stream) {
			if (stream == null) {
				return;
			}
			try {
				stream.close();
			}
			catch (IOException ignored) {
				// best effort
			}
		}

	}

	public static class TtsException extends RuntimeException {

		public TtsException(String message) {
			super(message);
		}

	}

}
