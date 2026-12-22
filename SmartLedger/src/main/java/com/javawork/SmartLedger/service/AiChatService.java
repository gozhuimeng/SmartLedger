package com.javawork.SmartLedger.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.javawork.SmartLedger.ai.tool.LedgerTools;
import com.javawork.SmartLedger.common.BizException;
import com.javawork.SmartLedger.common.ErrorCode;
import com.javawork.SmartLedger.dto.AiChatRequest;
import com.javawork.SmartLedger.entity.AiChatMessage;
import com.javawork.SmartLedger.entity.AiChatSession;
import com.javawork.SmartLedger.mapper.AiChatMessageMapper;
import com.javawork.SmartLedger.mapper.CategoryMapper;
import com.javawork.SmartLedger.vo.AiChatResponse;
import com.javawork.SmartLedger.vo.AiDraftUpdate;
import com.javawork.SmartLedger.vo.AiProgressEvent;
import com.javawork.SmartLedger.vo.BillDraftResponse;
import com.javawork.SmartLedger.vo.ChatHistoryPageResponse;
import com.javawork.SmartLedger.vo.ChatMessageResponse;

@Service
public class AiChatService {

	private static final Logger log = LoggerFactory.getLogger(AiChatService.class);

	private final AiContextService contextService;

	private final AiChatMessageMapper messageMapper;

	private final StatsService statsService;

	private final BillService billService;

	private final CategoryMapper categoryMapper;

	private final ObjectMapper objectMapper;

	private final CategoryCatalogService categoryCatalogService;

	private final ChatCardMetaService chatCardMetaService;

	public AiChatService(AiContextService contextService, AiChatMessageMapper messageMapper,
			StatsService statsService, BillService billService, CategoryMapper categoryMapper,
			ObjectMapper objectMapper, CategoryCatalogService categoryCatalogService,
			ChatCardMetaService chatCardMetaService) {
		this.contextService = contextService;
		this.messageMapper = messageMapper;
		this.statsService = statsService;
		this.billService = billService;
		this.categoryMapper = categoryMapper;
		this.objectMapper = objectMapper;
		this.categoryCatalogService = categoryCatalogService;
		this.chatCardMetaService = chatCardMetaService;
	}

	public AiChatResponse chat(Long userId, AiChatRequest request) {
		return chat(userId, request, (event) -> {
		});
	}

	public AiChatResponse chat(Long userId, AiChatRequest request, Consumer<AiProgressEvent> progressListener) {
		return doChat(userId, request, progressListener, null, false, null);
	}

	public ChatHistoryPageResponse historyPage(Long userId, String sessionId, int limit, Long beforeId) {
		ChatHistoryPageResponse page = this.contextService.historyPage(userId, sessionId, limit, beforeId);
		List<Long> ids = page.messages().stream().map(ChatMessageResponse::id).toList();
		Map<Long, ChatCardMetaService.ChatCardMeta> cards = this.chatCardMetaService.load(userId, ids);
		List<ChatMessageResponse> enriched = page.messages()
			.stream()
			.map((message) -> {
				ChatCardMetaService.ChatCardMeta card = cards.get(message.id());
				return new ChatMessageResponse(message.id(), message.role(), message.content(), message.createdAt(),
						card == null ? List.of() : card.pendingBills(),
						card == null ? List.of() : card.savedBills());
			})
			.toList();
		return new ChatHistoryPageResponse(page.sessionId(), enriched, page.hasMore(), page.nextBeforeId());
	}

	public AiChatResponse chatStream(Long userId, AiChatRequest request, Consumer<AiProgressEvent> progressListener,
			Consumer<String> tokenListener) {
		return chatStream(userId, request, progressListener, tokenListener, null);
	}

	public AiChatResponse chatStream(Long userId, AiChatRequest request, Consumer<AiProgressEvent> progressListener,
			Consumer<String> tokenListener, Consumer<AiDraftUpdate> draftListener) {
		return doChat(userId, request, progressListener, tokenListener, true, draftListener);
	}

	private AiChatResponse doChat(Long userId, AiChatRequest request, Consumer<AiProgressEvent> progressListener,
			Consumer<String> tokenListener, boolean streaming, Consumer<AiDraftUpdate> draftListener) {
		String sessionId = StringUtils.hasText(request.sessionId()) ? request.sessionId().trim()
				: this.contextService.resolveAccountSessionId(userId);
		String userMessage = request.message().trim();

		ReentrantLock sessionLock = this.contextService.lockFor(userId, sessionId);
		sessionLock.lock();
		try {
			notifyProgress(progressListener, "analyzing", "正在分析你的问题…");
			// 如果上一轮结束后触发了静默压缩，先等待压缩完成再读取最新摘要与消息区间
			this.contextService.awaitPendingCompaction(userId, sessionId);
			AiChatSession session = this.contextService.getOrCreateSession(userId, sessionId);
			List<AiChatMessage> rawHistory = this.contextService.loadSegmentMessages(userId, sessionId,
					session.getContextStartId());
			List<BillDraftResponse> pendingBills = request.effectivePendingBills();
			String systemPrompt = this.contextService.buildSystemPrompt(session.getSummary(),
					session.getSummaryUpdatedAt()) + this.categoryCatalogService.getCategoryPrompt(userId);
			String runtimeState = this.contextService.pendingBillStatePrompt(pendingBills);
			List<Message> promptMessages = this.contextService.buildPromptMessages(systemPrompt, rawHistory,
					userMessage, runtimeState);

			LedgerTools tools = new LedgerTools(userId, this.statsService, this.billService, this.categoryMapper,
					this.objectMapper, pendingBills,
					(event) -> notifyProgress(progressListener, event.stage(), event.message()));
			if (draftListener != null) {
				tools.setDraftChangeListener(() -> notifyDraftUpdate(draftListener, tools));
			}

			String reply;
			try {
				if (streaming) {
					StringBuilder replyBuilder = new StringBuilder();
					this.contextService.streamWithTools(promptMessages, tools).doOnNext((token) -> {
						if (!StringUtils.hasText(token)) {
							return;
						}
						replyBuilder.append(token);
						notifyToken(tokenListener, token);
					}).blockLast();
					reply = replyBuilder.toString();
				}
				else {
					ChatResponse response = this.contextService.callWithTools(promptMessages, tools);
					reply = this.contextService.extractReply(response);
				}
			}
			catch (Exception ex) {
				log.error("AI chat request failed: {}", ex.getClass().getSimpleName() + ": " + ex.getMessage());
				throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "AI 服务暂时不可用，请稍后重试");
			}

			if (!StringUtils.hasText(reply)) {
				throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "AI 服务未返回有效内容");
			}

			notifyProgress(progressListener, "finalizing", "正在整理回答…");
			String trimmedReply = reply.trim();
			AiChatMessage savedUser = saveMessage(userId, sessionId, "user", userMessage);
			AiChatMessage savedAssistant = saveMessage(userId, sessionId, "assistant", trimmedReply);
			List<BillDraftResponse> resultPending = tools.getPendingBills();
			List<com.javawork.SmartLedger.vo.BillResponse> resultSaved = tools.getSavedBills();
			this.chatCardMetaService.save(userId, savedAssistant.getId(), resultPending, resultSaved);

			List<AiChatMessage> newSegment = new ArrayList<>(rawHistory);
			newSegment.add(savedUser);
			newSegment.add(savedAssistant);
			// 在最后一次助手回复保存后检查阈值，异步静默压缩，不阻塞本次响应
			this.contextService.triggerCompactionIfNeeded(userId, sessionId, systemPrompt, newSegment);

			return new AiChatResponse(sessionId, trimmedReply, resultPending, resultSaved);
		}
		finally {
			sessionLock.unlock();
		}
	}

	private void notifyDraftUpdate(Consumer<AiDraftUpdate> draftListener, LedgerTools tools) {
		try {
			draftListener.accept(new AiDraftUpdate(tools.getPendingBills(), tools.getSavedBills()));
		}
		catch (RuntimeException ignored) {
			// 草稿状态推送失败不能中断模型流式输出或工具调用
		}
	}

	private void notifyToken(Consumer<String> tokenListener, String token) {
		if (tokenListener == null) {
			return;
		}
		try {
			tokenListener.accept(token);
		}
		catch (RuntimeException ignored) {
			// 客户端断开或 token 推送失败不能中断模型流式输出
		}
	}

	public List<ChatMessageResponse> history(Long userId, String sessionId) {
		if (!StringUtils.hasText(sessionId)) {
			throw new BizException(ErrorCode.BAD_REQUEST, "会话标识不能为空");
		}
		List<AiChatMessage> rows = this.messageMapper.selectList(new LambdaQueryWrapper<AiChatMessage>()
			.eq(AiChatMessage::getUserId, userId)
			.eq(AiChatMessage::getSessionId, sessionId.trim())
			.orderByAsc(AiChatMessage::getId));
		return rows.stream()
			.map((row) -> new ChatMessageResponse(row.getId(), row.getRole(), row.getContent(), row.getCreatedAt(), null,
					null))
			.toList();
	}

	private void notifyProgress(Consumer<AiProgressEvent> listener, String stage, String message) {
		if (listener == null) {
			return;
		}
		try {
			listener.accept(new AiProgressEvent(stage, message));
		}
		catch (RuntimeException ignored) {
			// 进度提示失败不能中断正常对话
		}
	}

	private AiChatMessage saveMessage(Long userId, String sessionId, String role, String content) {
		AiChatMessage message = new AiChatMessage();
		message.setUserId(userId);
		message.setSessionId(sessionId);
		message.setRole(role);
		message.setContent(content);
		this.messageMapper.insert(message);
		return message;
	}

}
