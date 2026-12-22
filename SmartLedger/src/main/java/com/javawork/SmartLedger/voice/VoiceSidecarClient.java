package com.javawork.SmartLedger.voice;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Java 后端到本地 Python voice sidecar 的 WebSocket 客户端。
 * 每个浏览器语音连接对应一条 sidecar 连接，sidecar 负责 VAD/端点检测/流式 ASR。
 */
public class VoiceSidecarClient {

	private static final Logger log = LoggerFactory.getLogger(VoiceSidecarClient.class);

	private final URI uri;

	private final ObjectMapper objectMapper;

	private final Consumer<JsonNode> eventHandler;

	private final Consumer<String> errorHandler;

	private final Runnable closeHandler;

	private final Object sendLock = new Object();

	private final Object textAccumulatorLock = new Object();

	private final StringBuilder textAccumulator = new StringBuilder();

	private final AtomicBoolean closed = new AtomicBoolean(false);

	private volatile WebSocket webSocket;

	private volatile boolean connected;

	public VoiceSidecarClient(URI uri, ObjectMapper objectMapper, Consumer<JsonNode> eventHandler,
			Consumer<String> errorHandler, Runnable closeHandler) {
		this.uri = uri;
		this.objectMapper = objectMapper;
		this.eventHandler = eventHandler;
		this.errorHandler = errorHandler;
		this.closeHandler = closeHandler;
	}

	public void connect() {
		HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
		WebSocket.Builder builder = client.newWebSocketBuilder();
		builder.buildAsync(this.uri, new WebSocket.Listener() {

			@Override
			public void onOpen(WebSocket webSocket) {
				VoiceSidecarClient.this.webSocket = webSocket;
				VoiceSidecarClient.this.connected = true;
				log.debug("sidecar ws connected: {}", VoiceSidecarClient.this.uri);
				webSocket.request(1);
			}

			@Override
			public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
				synchronized (VoiceSidecarClient.this.textAccumulatorLock) {
					VoiceSidecarClient.this.textAccumulator.append(data);
					if (last) {
						String json = VoiceSidecarClient.this.textAccumulator.toString();
						VoiceSidecarClient.this.textAccumulator.setLength(0);
						handleIncomingText(json);
					}
				}
				webSocket.request(1);
				return null;
			}

			@Override
			public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
				webSocket.request(1);
				return null;
			}

			@Override
			public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
				VoiceSidecarClient.this.connected = false;
				if (VoiceSidecarClient.this.closed.compareAndSet(false, true)) {
					VoiceSidecarClient.this.closeHandler.run();
				}
				return null;
			}

			@Override
			public void onError(WebSocket webSocket, Throwable error) {
				VoiceSidecarClient.this.connected = false;
				if (VoiceSidecarClient.this.closed.compareAndSet(false, true)) {
					log.warn("sidecar ws error: {}", error.toString());
					VoiceSidecarClient.this.errorHandler.accept(error.getMessage() == null ? error.toString()
							: error.getMessage());
				}
			}
		}).whenComplete((ws, error) -> {
			if (error != null) {
				this.connected = false;
				if (this.closed.compareAndSet(false, true)) {
					log.warn("sidecar connect failed: {}", error.toString());
					this.errorHandler.accept("voice sidecar unavailable: " + error.getMessage());
				}
			}
		});
	}

	private void handleIncomingText(String json) {
		try {
			JsonNode node = this.objectMapper.readTree(json);
			this.eventHandler.accept(node);
		}
		catch (Exception ex) {
			log.warn("bad sidecar JSON: {}", ex.toString());
		}
	}

	public boolean isConnected() {
		return this.connected && !this.closed.get() && this.webSocket != null;
	}

	public void sendBinary(byte[] data) {
		WebSocket ws = this.webSocket;
		if (ws == null || this.closed.get() || data == null || data.length == 0) {
			return;
		}
		synchronized (this.sendLock) {
			try {
				ws.sendBinary(ByteBuffer.wrap(data), true).get(2, TimeUnit.SECONDS);
			}
			catch (Exception ex) {
				if (!this.closed.get()) {
					log.debug("sidecar sendBinary failed: {}", ex.toString());
				}
			}
		}
	}

	public void sendJson(Map<String, Object> payload) {
		WebSocket ws = this.webSocket;
		if (ws == null || this.closed.get()) {
			return;
		}
		String json;
		try {
			json = this.objectMapper.writeValueAsString(payload);
		}
		catch (Exception ex) {
			log.warn("sidecar json encode failed: {}", ex.toString());
			return;
		}
		synchronized (this.sendLock) {
			try {
				ws.sendText(json, true).get(2, TimeUnit.SECONDS);
			}
			catch (Exception ex) {
				if (!this.closed.get()) {
					log.debug("sidecar sendJson failed: {}", ex.toString());
				}
			}
		}
	}

	public void close() {
		if (!this.closed.compareAndSet(false, true)) {
			return;
		}
		this.connected = false;
		WebSocket ws = this.webSocket;
		if (ws != null) {
			try {
				ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").get(1, TimeUnit.SECONDS);
			}
			catch (Exception ignored) {
				try {
					ws.abort();
				}
				catch (Exception ignored2) {
					// best effort
				}
			}
		}
	}

}
