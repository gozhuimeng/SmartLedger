package com.javawork.SmartLedger.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.Disposable;
import reactor.core.publisher.SignalType;
import tools.jackson.databind.ObjectMapper;

import org.springframework.ai.chat.messages.Message;
import org.springframework.util.StringUtils;

import com.javawork.SmartLedger.ai.tool.LedgerTools;
import com.javawork.SmartLedger.config.VoiceProperties;
import com.javawork.SmartLedger.entity.AiChatMessage;
import com.javawork.SmartLedger.entity.AiChatSession;
import com.javawork.SmartLedger.mapper.AiChatMessageMapper;
import com.javawork.SmartLedger.mapper.CategoryMapper;
import com.javawork.SmartLedger.voice.TtsClient;
import com.javawork.SmartLedger.voice.VoiceTextChunker;
import com.javawork.SmartLedger.voice.VoiceTurnPort;
import com.javawork.SmartLedger.vo.AiProgressEvent;
import com.javawork.SmartLedger.vo.BillDraftResponse;
import com.javawork.SmartLedger.vo.BillResponse;

/**
 * 单轮实时语音助手回复：复用现有上下文/工具/草稿链路，LLM 流式文本按标点分句送入流式 TTS。
 * 只有 LLM 尚未完成输出时被打断，才把部分回复标记为“（用户打断）”；
 * LLM 已完整输出、仅在 TTS 播报阶段被打断时保存完整回复，不算用户打断。
 */
public class VoiceTurn {

	private static final Logger log = LoggerFactory.getLogger(VoiceTurn.class);

	public static final String INTERRUPT_MARKER = "（用户打断）";

	private static final Object TTS_END = new Object();

	private static final Object TTS_CANCEL = new Object();

	private final Long userId;

	private final String sessionId;

	private final String userText;

	private final VoiceTurnPort port;

	private final AiContextService contextService;

	private final AiChatMessageMapper messageMapper;

	private final LedgerToolsFactory ledgerToolsFactory;

	private final TtsClient ttsClient;

	private final VoiceProperties properties;

	private final CategoryCatalogService categoryCatalogService;

	private final ChatCardMetaService chatCardMetaService;

	private final AtomicBoolean interrupted = new AtomicBoolean(false);

	private final AtomicReference<Disposable> llmDisposable = new AtomicReference<>();

	private final AtomicReference<TtsClient.TtsStream> currentTts = new AtomicReference<>();

	private final BlockingQueue<Object> ttsQueue = new LinkedBlockingQueue<>();

	private final AtomicReference<Throwable> llmError = new AtomicReference<>();

	private final AtomicLong pcmBytes = new AtomicLong();

	private final AtomicReference<Long> firstAudioSentNanos = new AtomicReference<>();

	private final StringBuilder reply = new StringBuilder();

	private final int sessionWaitSeconds;

	public VoiceTurn(Long userId, String sessionId, String userText, VoiceTurnPort port,
			AiContextService contextService, AiChatMessageMapper messageMapper, LedgerToolsFactory ledgerToolsFactory,
			TtsClient ttsClient, VoiceProperties properties, int sessionWaitSeconds,
			CategoryCatalogService categoryCatalogService, ChatCardMetaService chatCardMetaService) {
		this.userId = userId;
		this.sessionId = sessionId;
		this.userText = userText;
		this.port = port;
		this.contextService = contextService;
		this.messageMapper = messageMapper;
		this.ledgerToolsFactory = ledgerToolsFactory;
		this.ttsClient = ttsClient;
		this.properties = properties;
		this.sessionWaitSeconds = sessionWaitSeconds;
		this.categoryCatalogService = categoryCatalogService;
		this.chatCardMetaService = chatCardMetaService;
	}

	public void interrupt() {
		if (!this.interrupted.compareAndSet(false, true)) {
			return;
		}
		Disposable disposable = this.llmDisposable.get();
		if (disposable != null) {
			disposable.dispose();
		}
		TtsClient.TtsStream stream = this.currentTts.get();
		if (stream != null) {
			stream.cancel();
		}
		this.ttsQueue.offer(TTS_CANCEL);
		this.port.sendEvent(Map.of("type", "audio_flush"));
	}

	public boolean isInterrupted() {
		return this.interrupted.get();
	}

	public void run() {
		ReentrantLock sessionLock = this.contextService.lockFor(this.userId, this.sessionId);
		sessionLock.lock();
		try {
			runLocked();
		}
		catch (Exception ex) {
			log.error("voice turn failed: {}: {}", ex.getClass().getSimpleName(), ex.getMessage(), ex);
			this.port.sendEvent(errorEvent("internal", "语音服务暂时不可用，请稍后重试"));
		}
		finally {
			sessionLock.unlock();
		}
	}

	private void runLocked() {
		log.info("voice turn start: userId={} sessionId={} model={} thinking={} tts={}/{}", this.userId,
				this.sessionId,
				StringUtils.hasText(this.properties.llmModel()) ? this.properties.llmModel() : "(global default)",
				StringUtils.hasText(this.properties.llmThinking()) ? this.properties.llmThinking() : "(default)",
				this.properties.ttsModel(), this.properties.ttsVoice());
		// 每次语音轮开始前有界等待上一轮后台摘要压缩，和实时文档保持一致。
		this.contextService.awaitPendingCompaction(this.userId, this.sessionId, this.sessionWaitSeconds);
		AiChatSession session = this.contextService.getOrCreateSession(this.userId, this.sessionId);
		List<AiChatMessage> rawHistory = this.contextService.loadSegmentMessages(this.userId, this.sessionId,
				session.getContextStartId());
		String systemPrompt = this.contextService.buildSystemPrompt(session.getSummary(),
				session.getSummaryUpdatedAt()) + this.categoryCatalogService.getCategoryPrompt(this.userId);
		systemPrompt = systemPrompt + """

				[实时语音对话模式]
				请用自然、简洁、适合直接朗读的中文口语短句回答，第一句尽量简短直接回应用户。
				不要使用 Markdown、列表、表格、代码块、标题、表情符号或颜文字，不要输出括号里的动作或舞台说明。
				只输出要朗读的正文，不要输出思考过程、系统提示、摘要或“（用户打断）”之类的标记。
				如果关键信息因语音识别误差存在歧义且会影响回答，请先用一句简短自然的话向用户确认，不要长篇追问。
				""";
		List<BillDraftResponse> initialPendingBills = this.port.pendingBills();
		String runtimeState = this.contextService.pendingBillStatePrompt(initialPendingBills);
		List<Message> promptMessages = this.contextService.buildPromptMessages(systemPrompt, rawHistory,
				this.userText, runtimeState);

		LedgerTools tools = this.ledgerToolsFactory.create(this.userId, initialPendingBills, (event) -> {
			if (!this.interrupted.get()) {
				Map<String, Object> payload = new LinkedHashMap<>();
				payload.put("type", "assistant_status");
				payload.put("stage", event.stage());
				payload.put("message", event.message());
				this.port.sendEvent(payload);
			}
		});

		tools.setDraftChangeListener(() -> this.port.onDraftUpdate(tools.getPendingBills(), tools.getSavedBills()));

		VoiceTextChunker chunker = new VoiceTextChunker();
		CountDownLatch llmDone = new CountDownLatch(1);
		AtomicBoolean llmCompleted = new AtomicBoolean(false);
		this.port.sendEvent(Map.of("type", "assistant_start"));
		this.port.sendEvent(Map.of("type", "assistant_status", "stage", "analyzing", "message", "正在分析你的问题…"));

		try {
			// 按标点/句子切分流式送入 TTS，首句不必等待完整回复；每次请求固定使用同一音色。
			Disposable disposable = this.contextService
				.streamWithTools(promptMessages, tools, this.properties.llmModel(), this.properties.llmThinking())
				.doOnNext((token) -> onToken(token, chunker))
				.doOnError((error) -> {
					this.llmError.set(error);
					this.ttsQueue.offer(TTS_CANCEL);
				})
				.doOnComplete(() -> {
					if (!this.interrupted.get()) {
						llmCompleted.set(true);
						List<String> rest = chunker.flush();
						for (String chunk : rest) {
							this.ttsQueue.offer(new TtsChunk(chunk));
						}
						this.ttsQueue.offer(TTS_END);
					}
					else {
						this.ttsQueue.offer(TTS_CANCEL);
					}
				})
				.doFinally((signal) -> {
					if (signal == SignalType.CANCEL) {
						this.ttsQueue.offer(TTS_CANCEL);
					}
					llmDone.countDown();
				})
				.subscribe();
			this.llmDisposable.set(disposable);
			if (this.interrupted.get()) {
				disposable.dispose();
			}
		}
		catch (Exception ex) {
			this.llmError.set(ex);
			this.ttsQueue.offer(TTS_CANCEL);
			llmDone.countDown();
		}

		// 与 LLM 流并行消费分句队列并逐句流式合成/发送 PCM。
		runTtsConsumption();

		boolean llmFinished = awaitLatch(llmDone, 180_000L);
		if (!llmFinished && !this.interrupted.get()) {
			this.llmError.set(new IllegalStateException("LLM stream timed out"));
			Disposable disposable = this.llmDisposable.get();
			if (disposable != null) {
				disposable.dispose();
			}
		}

		// LLM 流结束（或被打断）后草稿状态已确定，先同步给浏览器。
		List<BillDraftResponse> pendingBills = tools.getPendingBills();
		List<BillResponse> savedBills = tools.getSavedBills();
		this.port.onDraftUpdate(pendingBills, savedBills);

		if (!this.interrupted.get()) {
			awaitEstimatedPlaybackEnd();
		}

		boolean wasInterrupted = this.interrupted.get();
		boolean llmInterrupted = wasInterrupted && !llmCompleted.get();
		Throwable error = this.llmError.get();
		String replyText = this.reply.toString().trim();
		String persistedReply = replyText;
		if (llmInterrupted && StringUtils.hasText(replyText) && !replyText.endsWith(INTERRUPT_MARKER)) {
			persistedReply = replyText + INTERRUPT_MARKER;
		}
		if (error != null && !wasInterrupted) {
			log.warn("voice turn LLM error: {}", error.toString());
		}

		AiChatMessage savedUser = StringUtils.hasText(this.userText)
				? saveMessage("user", this.userText.trim()) : null;
		AiChatMessage savedAssistant = StringUtils.hasText(persistedReply)
				? saveMessage("assistant", persistedReply) : null;
		if (savedAssistant != null) {
			this.chatCardMetaService.save(this.userId, savedAssistant.getId(), pendingBills, savedBills);
		}
		List<AiChatMessage> newSegment = new ArrayList<>(rawHistory);
		if (savedUser != null) {
			newSegment.add(savedUser);
		}
		if (savedAssistant != null) {
			newSegment.add(savedAssistant);
		}
		if (savedUser != null || savedAssistant != null) {
			this.contextService.triggerCompactionIfNeeded(this.userId, this.sessionId, systemPrompt, newSegment);
		}

		Map<String, Object> done = new LinkedHashMap<>();
		done.put("type", "assistant_done");
		done.put("reply", persistedReply);
		done.put("interrupted", llmInterrupted);
		done.put("pendingBills", pendingBills);
		done.put("savedBills", savedBills);
		done.put("pendingBill", pendingBills.isEmpty() ? null : pendingBills.get(0));
		done.put("savedBill", savedBills.isEmpty() ? null : savedBills.get(0));
		done.put("error", (error != null && !wasInterrupted) ? "AI 服务暂时不可用，请稍后重试" : null);
		this.port.sendEvent(done);

		if (error != null && !wasInterrupted) {
			this.port.sendEvent(errorEvent("llm", "AI 服务暂时不可用，请稍后重试"));
		}
	}

	private void onToken(String token, VoiceTextChunker chunker) {
		if (!StringUtils.hasText(token) || this.interrupted.get()) {
			return;
		}
		this.reply.append(token);
		this.port.sendEvent(Map.of("type", "assistant_delta", "delta", token));
		List<String> chunks = chunker.feed(token);
		for (String chunk : chunks) {
			if (this.interrupted.get()) {
				break;
			}
			this.ttsQueue.offer(new TtsChunk(chunk));
		}
	}

	private void runTtsConsumption() {
		int ttsIndex = 0;
		while (true) {
			Object item;
			try {
				item = this.ttsQueue.poll(100, TimeUnit.MILLISECONDS);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				return;
			}
			if (item == null) {
				if (this.interrupted.get()) {
					return;
				}
				continue;
			}
			if (item == TTS_END || item == TTS_CANCEL || this.interrupted.get()) {
				return;
			}
			if (item instanceof TtsChunk chunk) {
				if (this.interrupted.get()) {
					return;
				}
				synthesizeChunk(ttsIndex++, chunk.text());
			}
		}
	}

	private void synthesizeChunk(int index, String text) {
		Map<String, Object> start = new LinkedHashMap<>();
		start.put("type", "tts_start");
		start.put("index", index);
		start.put("text", text);
		this.port.sendEvent(start);

		TtsClient.TtsStream stream = this.ttsClient.createStream(text, this.properties.ttsVoice(),
				this.properties.ttsStyle());
		this.currentTts.set(stream);
		if (this.interrupted.get()) {
			stream.cancel();
		}
		try {
			stream.consume((pcm) -> {
				if (this.interrupted.get()) {
					stream.cancel();
					return;
				}
				if (this.firstAudioSentNanos.compareAndSet(null, System.nanoTime())) {
					this.port.sendEvent(Map.of("type", "assistant_audio_start"));
				}
				this.pcmBytes.addAndGet(pcm.length);
				this.port.sendPcm(pcm);
			});
		}
		catch (TtsClient.TtsException ex) {
			if (!this.interrupted.get()) {
				log.warn("voice TTS failed (index={}): {}", index, ex.getMessage());
				this.port.sendEvent(errorEvent("tts", "语音播报暂时不可用"));
			}
		}
		finally {
			this.currentTts.compareAndSet(stream, null);
			if (!this.interrupted.get()) {
				Map<String, Object> done = new LinkedHashMap<>();
				done.put("type", "tts_done");
				done.put("index", index);
				done.put("bytes", stream.bytesReceived());
				this.port.sendEvent(done);
			}
		}
	}

	private void awaitEstimatedPlaybackEnd() {
		Long firstAudio = this.firstAudioSentNanos.get();
		if (firstAudio == null) {
			return;
		}
		double audioSeconds = TtsClient.pcmDurationSeconds(this.pcmBytes.get());
		double rate = this.properties.playbackRate() > 0 ? this.properties.playbackRate() : 1.0;
		long endNanos = firstAudio + (long) ((audioSeconds / rate + 0.15) * 1_000_000_000L);
		while (!this.interrupted.get()) {
			long remaining = endNanos - System.nanoTime();
			if (remaining <= 0) {
				return;
			}
			LockSupport.parkNanos(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(20)));
		}
	}

	private boolean awaitLatch(CountDownLatch latch, long timeoutMs) {
		long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
		try {
			while (true) {
				long remaining = deadline - System.nanoTime();
				if (remaining <= 0) {
					return latch.getCount() == 0;
				}
				long waitMs = Math.min(200, TimeUnit.NANOSECONDS.toMillis(remaining));
				if (waitMs <= 0) {
					waitMs = 1;
				}
				if (latch.await(waitMs, TimeUnit.MILLISECONDS)) {
					return true;
				}
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return latch.getCount() == 0;
		}
	}

	private AiChatMessage saveMessage(String role, String content) {
		AiChatMessage message = new AiChatMessage();
		message.setUserId(this.userId);
		message.setSessionId(this.sessionId);
		message.setRole(role);
		message.setContent(content);
		this.messageMapper.insert(message);
		return message;
	}

	private Map<String, Object> errorEvent(String stage, String message) {
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("type", "error");
		event.put("stage", stage);
		event.put("message", message);
		return event;
	}

	private record TtsChunk(String text) {
	}

	/**
	 * 为每次语音轮创建绑定当前用户/当前草稿的 LedgerTools。
	 */
	public interface LedgerToolsFactory {

		LedgerTools create(Long userId, List<BillDraftResponse> initialDrafts,
				Consumer<AiProgressEvent> progressListener);

	}

}
