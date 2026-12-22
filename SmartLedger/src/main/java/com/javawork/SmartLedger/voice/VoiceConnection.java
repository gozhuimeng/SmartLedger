package com.javawork.SmartLedger.voice;

import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.javawork.SmartLedger.config.VoiceProperties;
import com.javawork.SmartLedger.service.AiContextService;
import com.javawork.SmartLedger.service.VoiceTurn;
import com.javawork.SmartLedger.service.VoiceTurnFactory;
import com.javawork.SmartLedger.vo.BillDraftResponse;
import com.javawork.SmartLedger.vo.BillResponse;

/**
 * 单条浏览器语音 WebSocket 会话：鉴权后连接本地 Python sidecar，转发音频/事件，
 * 串行执行用户语音轮次，并处理自动打断和草稿状态同步。
 */
public class VoiceConnection implements VoiceTurnPort {

	private static final Logger log = LoggerFactory.getLogger(VoiceConnection.class);

	private final WebSocketSession session;

	private final ObjectMapper objectMapper;

	private final VoiceProperties properties;

	private final VoiceTurnFactory turnFactory;

	private final ThreadPoolTaskExecutor turnExecutor;

	private final AiContextService contextService;

	private final URI sidecarUri;

	private volatile Long userId;

	private volatile String sessionId;

	private volatile List<BillDraftResponse> pendingBills = List.of();

	private volatile boolean dictation;

	private volatile boolean pushToTalk;

	private final AtomicBoolean closed = new AtomicBoolean(false);

	private volatile VoiceSidecarClient sidecar;

	private volatile boolean sidecarReady;

	private final Object queueLock = new Object();

	private final Deque<String> pendingTurns = new ArrayDeque<>();

	private boolean workerRunning;

	private volatile VoiceTurn activeTurn;

	public VoiceConnection(WebSocketSession session, ObjectMapper objectMapper, VoiceProperties properties,
			VoiceTurnFactory turnFactory, ThreadPoolTaskExecutor turnExecutor, AiContextService contextService) {
		this.session = session;
		this.objectMapper = objectMapper;
		this.properties = properties;
		this.turnFactory = turnFactory;
		this.turnExecutor = turnExecutor;
		this.contextService = contextService;
		this.sidecarUri = URI.create(properties.sidecarUrl());
	}

	public void authenticate(Long userId) {
		this.userId = userId;
	}

	public boolean isAuthenticated() {
		return this.userId != null;
	}

	public void start(JsonNode payload) {
		if (this.userId == null) {
			sendError("auth", "请先登录");
			return;
		}
		if (this.sidecar != null) {
			sendError("start", "语音会话已启动");
			return;
		}
		String requested = text(payload, "sessionId");
		this.sessionId = (requested != null && !requested.isBlank()) ? requested.trim()
				: this.contextService.resolveAccountSessionId(this.userId);
		this.pendingBills = parseDrafts(payload);
		this.dictation = payload.path("dictation").asBoolean(false);
		this.pushToTalk = payload.path("pushToTalk").asBoolean(false);
		this.sidecar = new VoiceSidecarClient(this.sidecarUri, this.objectMapper, this::handleSidecarEvent,
				this::handleSidecarError, this::handleSidecarClose);
		this.sidecar.connect();
	}

	public void handleAudio(byte[] audio) {
		if (this.closed.get() || !this.sidecarReady || audio == null || audio.length == 0) {
			return;
		}
		VoiceSidecarClient client = this.sidecar;
		if (client != null) {
			client.sendBinary(audio);
		}
	}

	public void handleText(JsonNode payload) {
		String type = text(payload, "type");
		if (type == null) {
			return;
		}
		switch (type) {
			case "set_pending_bill", "set_pending_bills" -> this.pendingBills = parseDrafts(payload);
			case "cancel_draft" -> this.pendingBills = List.of();
			case "asr_finalize" -> {
				VoiceSidecarClient client = this.sidecar;
				if (client != null) {
					client.sendJson(Map.of("type", "asr_finalize"));
				}
			}
			case "text_turn" -> {
				String text = text(payload, "text");
				if (text != null && !text.isBlank()) {
					enqueueTurn(text.trim());
				}
			}
			case "interrupt" -> {
				VoiceTurn turn = this.activeTurn;
				if (turn != null) {
					turn.interrupt();
				}
			}
			case "ping" -> sendEvent(Map.of("type", "pong"));
			case "start" -> start(payload);
			default -> log.debug("unknown client voice message type: {}", type);
		}
	}

	private void handleSidecarEvent(JsonNode node) {
		if (this.closed.get()) {
			return;
		}
		String type = text(node, "type");
		if (type == null) {
			return;
		}
		switch (type) {
			case "ready" -> {
				this.sidecarReady = true;
				VoiceSidecarClient client = this.sidecar;
				if (client != null) {
					client.sendJson(Map.of("type", "set_ptt", "enabled", this.pushToTalk));
				}
				Map<String, Object> ready = new LinkedHashMap<>();
				ready.put("type", "ready");
				ready.put("sampleRate", node.path("sampleRate").asInt(16000));
				ready.put("ttsSampleRate", node.path("ttsSampleRate").asInt(24000));
				ready.put("frameMs", node.path("frameMs").asInt(100));
				ready.put("vadBackend", node.path("vadBackend").asText("energy"));
				ready.put("playbackRate", this.properties.playbackRate());
				ready.put("ttsVoice", this.properties.ttsVoice());
				ready.put("ttsModel", this.properties.ttsModel());
				sendEvent(ready);
				log.info("voice session ready userId={} sessionId={} vad={}", this.userId, this.sessionId,
						node.path("vadBackend").asText(""));
			}
			case "user_start" -> {
				Map<String, Object> event = new LinkedHashMap<>();
				event.put("type", "user_start");
				event.put("turnId", node.path("turnId").asInt());
				sendEvent(event);
			}
			case "asr_partial" -> {
				Map<String, Object> event = new LinkedHashMap<>();
				event.put("type", "asr_partial");
				event.put("turnId", node.path("turnId").asInt());
				event.put("text", node.path("text").asText(""));
				sendEvent(event);
			}
			case "asr_final" -> {
				String text = node.path("text").asText("").trim();
				Map<String, Object> event = new LinkedHashMap<>();
				event.put("type", "asr_final");
				event.put("turnId", node.path("turnId").asInt());
				event.put("text", text);
				sendEvent(event);
				if (!text.isEmpty() && !this.dictation) {
					enqueueTurn(text);
				}
			}
			case "barge_in" -> {
				VoiceTurn turn = this.activeTurn;
				if (turn != null) {
					turn.interrupt();
				}
				sendEvent(Map.of("type", "barge_in"));
			}
			case "pong" -> {
			}
			default -> log.debug("unknown sidecar event type: {}", type);
		}
	}

	private void handleSidecarError(String message) {
		log.warn("voice sidecar error userId={} sessionId={}: {}", this.userId, this.sessionId, message);
		sendError("asr", "语音识别服务连接异常");
	}

	private void handleSidecarClose() {
		if (!this.closed.get()) {
			this.sidecarReady = false;
			sendError("asr", "语音识别服务已断开");
		}
	}

	private void enqueueTurn(String text) {
		if (this.closed.get()) {
			return;
		}
		boolean schedule = false;
		synchronized (this.queueLock) {
			this.pendingTurns.addLast(text);
			if (!this.workerRunning) {
				this.workerRunning = true;
				schedule = true;
			}
		}
		if (schedule) {
			this.turnExecutor.execute(this::processQueue);
		}
	}

	private void processQueue() {
		while (true) {
			String text;
			synchronized (this.queueLock) {
				text = this.pendingTurns.pollFirst();
				if (text == null || this.closed.get()) {
					this.pendingTurns.clear();
					this.workerRunning = false;
					return;
				}
			}
			VoiceSidecarClient client = this.sidecar;
			if (client != null) {
				client.sendJson(Map.of("type", "set_busy", "busy", true));
			}
			VoiceTurn turn = this.turnFactory.create(this.userId, this.sessionId, text, this);
			this.activeTurn = turn;
			try {
				turn.run();
			}
			catch (Exception ex) {
				log.error("voice turn worker failed: {}", ex.toString(), ex);
			}
			finally {
				this.activeTurn = null;
				if (client != null && !this.closed.get()) {
					client.sendJson(Map.of("type", "set_busy", "busy", false));
				}
			}
		}
	}

	@Override
	public void sendEvent(Map<String, Object> event) {
		if (this.closed.get() || !this.session.isOpen()) {
			return;
		}
		try {
			String json = this.objectMapper.writeValueAsString(event);
			synchronized (this.session) {
				this.session.sendMessage(new TextMessage(json));
			}
		}
		catch (Exception ex) {
			if (!this.closed.get()) {
				log.debug("browser ws send text failed: {}", ex.toString());
			}
		}
	}

	@Override
	public void sendPcm(byte[] pcm) {
		if (this.closed.get() || !this.session.isOpen() || pcm == null || pcm.length == 0) {
			return;
		}
		try {
			synchronized (this.session) {
				this.session.sendMessage(new BinaryMessage(pcm));
			}
		}
		catch (Exception ex) {
			if (!this.closed.get()) {
				log.debug("browser ws send pcm failed: {}", ex.toString());
			}
		}
	}

	@Override
	public List<BillDraftResponse> pendingBills() {
		return this.pendingBills;
	}

	@Override
	public void onDraftUpdate(List<BillDraftResponse> pendingBills, List<BillResponse> savedBills) {
		this.pendingBills = pendingBills == null ? List.of() : List.copyOf(pendingBills);
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("type", "draft_update");
		event.put("pendingBills", pendingBills == null ? List.of() : pendingBills);
		event.put("savedBills", savedBills == null ? List.of() : savedBills);
		event.put("pendingBill", pendingBills == null || pendingBills.isEmpty() ? null : pendingBills.get(0));
		event.put("savedBill", savedBills == null || savedBills.isEmpty() ? null : savedBills.get(0));
		sendEvent(event);
	}

	@Override
	public boolean isClientOpen() {
		return !this.closed.get() && this.session.isOpen();
	}

	private void sendError(String stage, String message) {
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("type", "error");
		event.put("stage", stage);
		event.put("message", message);
		sendEvent(event);
	}

	private List<BillDraftResponse> parseDrafts(JsonNode node) {
		List<BillDraftResponse> drafts = new ArrayList<>();
		if (node == null || node.isNull()) {
			return drafts;
		}
		JsonNode listNode = node.get("pendingBills");
		if (listNode != null && listNode.isArray()) {
			for (JsonNode item : listNode) {
				BillDraftResponse draft = parseDraft(item);
				if (draft != null) {
					drafts.add(draft);
				}
			}
		}
		if (drafts.isEmpty()) {
			BillDraftResponse legacy = parseDraft(node.get("pendingBill"));
			if (legacy != null) {
				drafts.add(legacy);
			}
		}
		return drafts;
	}

	private BillDraftResponse parseDraft(JsonNode node) {
		if (node == null || node.isNull() || node.isMissingNode() || !node.isObject()) {
			return null;
		}
		try {
			JsonNode categoryIdNode = node.get("categoryId");
			JsonNode typeNode = node.get("type");
			JsonNode amountNode = node.get("amount");
			JsonNode billTimeNode = node.get("billTime");
			if (categoryIdNode == null || categoryIdNode.isNull() || typeNode == null || typeNode.isNull()
					|| amountNode == null || amountNode.isNull() || billTimeNode == null || billTimeNode.isNull()) {
				return null;
			}
			Long categoryId = categoryIdNode.asLong();
			Integer type = typeNode.asInt();
			BigDecimal amount = new BigDecimal(amountNode.asText());
			LocalDate billTime = LocalDate.parse(billTimeNode.asText());
			String categoryName = text(node, "categoryName");
			String remark = node.path("remark").asText("");
			Integer source = node.path("source").asInt(2);
			return new BillDraftResponse(categoryId, categoryName, type, amount, billTime, remark, source);
		}
		catch (Exception ex) {
			log.debug("ignore invalid pendingBill: {}", ex.toString());
			return null;
		}
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node == null ? null : node.get(field);
		if (value == null || value.isNull() || value.isMissingNode()) {
			return null;
		}
		String text = value.asText();
		return text == null ? null : text;
	}

	public void close() {
		if (!this.closed.compareAndSet(false, true)) {
			return;
		}
		VoiceTurn turn = this.activeTurn;
		if (turn != null) {
			turn.interrupt();
		}
		synchronized (this.queueLock) {
			this.pendingTurns.clear();
		}
		VoiceSidecarClient client = this.sidecar;
		if (client != null) {
			client.close();
		}
		this.sidecarReady = false;
	}

	public Long userId() {
		return this.userId;
	}

	public String sessionId() {
		return this.sessionId;
	}

}
