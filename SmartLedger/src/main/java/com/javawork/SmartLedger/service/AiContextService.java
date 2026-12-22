package com.javawork.SmartLedger.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

import com.javawork.SmartLedger.config.AiContextProperties;
import com.javawork.SmartLedger.entity.AiChatMessage;
import com.javawork.SmartLedger.entity.AiChatSession;
import com.javawork.SmartLedger.mapper.AiChatMessageMapper;
import com.javawork.SmartLedger.mapper.AiChatSessionMapper;

/**
 * 会话上下文与静默压缩管理。
 *
 * 上下文使用按角色组织的 Message 列表，不做对话字符串拼接；同一上下文段内只追加，
 * 达到阈值后在最后一条助手回复后触发后台压缩，压缩请求复用当前 SystemMessage 并追加一条临时
 * UserMessage 作为压缩指令。
 */
@Service
public class AiContextService {

	private static final Logger log = LoggerFactory.getLogger(AiContextService.class);

	private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

	private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd EEEE", Locale.CHINA);

	private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	private static final int LOCK_STRIPES = 64;

	private static final long COMPACTION_WAIT_SECONDS = 65;

	private final AiChatMessageMapper messageMapper;

	private final AiChatSessionMapper sessionMapper;

	private final ChatClient chatClient;

	private final AiContextProperties properties;

	private final ThreadPoolTaskExecutor compactionExecutor;

	private final ReentrantLock[] sessionLocks = new ReentrantLock[LOCK_STRIPES];

	private final ConcurrentHashMap<String, CompletableFuture<Void>> compactionFutures = new ConcurrentHashMap<>();

	public AiContextService(AiChatMessageMapper messageMapper, AiChatSessionMapper sessionMapper,
			ChatClient.Builder chatClientBuilder, AiContextProperties properties,
			@Qualifier("aiCompactionExecutor") ThreadPoolTaskExecutor compactionExecutor) {
		this.messageMapper = messageMapper;
		this.sessionMapper = sessionMapper;
		this.chatClient = chatClientBuilder.build();
		this.properties = properties;
		this.compactionExecutor = compactionExecutor;
		for (int i = 0; i < LOCK_STRIPES; i++) {
			this.sessionLocks[i] = new ReentrantLock();
		}
	}

	public ReentrantLock lockFor(Long userId, String sessionId) {
		int index = (Objects.hash(userId, sessionId) & Integer.MAX_VALUE) % LOCK_STRIPES;
		return this.sessionLocks[index];
	}

	public void awaitPendingCompaction(Long userId, String sessionId) {
		CompletableFuture<Void> future = this.compactionFutures.get(sessionKey(userId, sessionId));
		if (future == null) {
			return;
		}
		try {
			future.get(COMPACTION_WAIT_SECONDS, TimeUnit.SECONDS);
		}
		catch (Exception ex) {
			log.warn("Waiting for AI context compaction did not complete cleanly: {}",
					ex.getClass().getSimpleName());
		}
	}

	public AiChatSession getOrCreateSession(Long userId, String sessionId) {
		AiChatSession session = findSession(userId, sessionId);
		if (session != null) {
			return session;
		}
		AiChatSession created = new AiChatSession();
		created.setUserId(userId);
		created.setSessionId(sessionId);
		created.setSummarizedUntilId(0L);
		created.setContextStartId(0L);
		created.setEpoch(1);
		created.setCompressionStatus(AiChatSession.STATUS_IDLE);
		try {
			this.sessionMapper.insert(created);
			return created;
		}
		catch (DuplicateKeyException ex) {
			AiChatSession existing = findSession(userId, sessionId);
			if (existing != null) {
				return existing;
			}
			throw ex;
		}
	}

	public List<AiChatMessage> loadSegmentMessages(Long userId, String sessionId, Long contextStartId) {
		LambdaQueryWrapper<AiChatMessage> wrapper = new LambdaQueryWrapper<AiChatMessage>()
			.eq(AiChatMessage::getUserId, userId)
			.eq(AiChatMessage::getSessionId, sessionId);
		if (contextStartId != null && contextStartId > 0) {
			wrapper.ge(AiChatMessage::getId, contextStartId);
		}
		wrapper.orderByAsc(AiChatMessage::getId);
		return this.messageMapper.selectList(wrapper);
	}

	public boolean shouldCompact(List<AiChatMessage> messages) {
		if (messages.size() >= this.properties.maxMessages()) {
			return true;
		}
		return totalChars(messages) >= this.properties.maxChars();
	}

	public long totalChars(List<AiChatMessage> messages) {
		long chars = 0;
		for (AiChatMessage message : messages) {
			if (message.getContent() != null) {
				chars += message.getContent().length();
			}
		}
		return chars;
	}

	public String buildSystemPrompt(String summary, LocalDateTime summaryUpdatedAt) {
		String today = LocalDate.now(ZONE).format(DATE_FORMAT);
		String base = """
				你是 SmartLedger 智能记账助手，帮助个人用户记录收支、查询账单、统计消费并提供简洁的财务建议。

				今天是 %s（Asia/Shanghai）。

				必须遵守以下规则：
				1. 只处理记账、账单查询、消费统计、分类说明和基础理财建议等范围，拒绝无关请求。
				2. 涉及用户的账单、统计或分类信息时，必须调用工具获取真实数据，禁止编造金额、分类或统计结果。
				3. 用户表达任何记账/收入/支出意图时，必须调用 createBillDraft 生成待确认账单草稿，不得直接声称已经记账或入账。
				4. 如果当前已经存在待确认草稿（请求中的 pendingBill），用户要求修改金额、分类、日期、备注或收支类型时，必须调用 updateBillDraft，不要重新调用 createBillDraft。
				5. createBillDraft 或 updateBillDraft 成功后，请用简洁中文说明分类、金额、日期和备注，并明确提示用户确认后入账。
				6. 只有用户明确确认草稿（例如回复“确认”“没问题”“就按这个记”）时，才调用 confirmBillDraft 将草稿保存为真实账单；用户只是询问或修改时不得调用。保存成功后说明已经入账及记录内容，不得重复保存。
				7. 如果用户要求取消草稿，请不要调用保存工具，并告知用户可以忽略或重新发起记账。
				8. 不要向用户索要或猜测 userId；工具已经绑定当前登录用户。
				9. 金额保留两位小数，日期使用 yyyy-MM-dd 格式；回复简洁清晰，使用纯文本，不要输出 Markdown 表格。
				10. 日期相关表述以今天日期为准：“昨天”是今天减一天，“前天”是今天减两天。
				""".formatted(today);
		if (!StringUtils.hasText(summary)) {
			return base;
		}
		String updatedAt = summaryUpdatedAt == null ? "未知" : summaryUpdatedAt.format(TIME_FORMAT);
		return base + """

				[历史对话摘要｜生成时间：%s]
				%s

				[信息使用规则]
				以下摘要仅作为理解背景的压缩记录，不代表当前实时状态。
				信息优先级：工具实时查询结果 > 之后出现的原始对话或本轮最新用户消息 > 历史摘要。
				如果摘要与后续原始消息、本轮新消息或工具结果冲突，必须以更新、更晚的信息为准，不得沿用摘要中的旧值。
				涉及当前账单、统计、分类、余额等数据时，必须调用工具查询，不得仅依据摘要回答。
				""".formatted(updatedAt, summary.trim());
	}

	public List<Message> buildPromptMessages(String systemPrompt, List<AiChatMessage> history, String userMessage) {
		List<Message> messages = new ArrayList<>();
		messages.add(new SystemMessage(systemPrompt));
		appendHistory(messages, history);
		messages.add(new UserMessage(userMessage));
		return messages;
	}

	public List<Message> buildCompactionMessages(String systemPromptUsed, List<AiChatMessage> segmentMessages) {
		List<Message> messages = new ArrayList<>();
		messages.add(new SystemMessage(systemPromptUsed));
		appendHistory(messages, segmentMessages);
		messages.add(new UserMessage(compressionInstruction()));
		return messages;
	}

	public ChatResponse callWithTools(List<Message> messages, Object tool) {
		return this.chatClient.prompt().messages(messages).tools(tool).call().chatResponse();
	}

	public Flux<String> streamWithTools(List<Message> messages, Object tool) {
		return this.chatClient.prompt().messages(messages).tools(tool).stream().content();
	}

	public String extractReply(ChatResponse response) {
		if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
			return null;
		}
		return response.getResult().getOutput().getText();
	}

	/**
	 * 在最后一条助手回复保存后调用；达到阈值时异步执行静默压缩，不阻塞当前回复。
	 */
	public void triggerCompactionIfNeeded(Long userId, String sessionId, String systemPromptUsed,
			List<AiChatMessage> segmentMessages) {
		if (segmentMessages.size() <= 1 || !shouldCompact(segmentMessages)) {
			return;
		}
		String key = sessionKey(userId, sessionId);
		CompletableFuture<Void> future = new CompletableFuture<>();
		if (this.compactionFutures.putIfAbsent(key, future) != null) {
			return;
		}
		updateCompressionStatus(userId, sessionId, AiChatSession.STATUS_RUNNING);
		List<AiChatMessage> snapshot = new ArrayList<>(segmentMessages);
		try {
			this.compactionExecutor.execute(() -> {
				try {
					compactSession(userId, sessionId, systemPromptUsed, snapshot);
					future.complete(null);
				}
				catch (Exception ex) {
					log.error("AI context compaction failed: {}", ex.getClass().getSimpleName() + ": " + ex.getMessage());
					updateCompressionStatus(userId, sessionId, AiChatSession.STATUS_FAILED);
					future.completeExceptionally(ex);
				}
				finally {
					this.compactionFutures.remove(key, future);
				}
			});
		}
		catch (RuntimeException ex) {
			this.compactionFutures.remove(key, future);
			updateCompressionStatus(userId, sessionId, AiChatSession.STATUS_FAILED);
			future.completeExceptionally(ex);
			log.error("Could not schedule AI context compaction: {}", ex.getClass().getSimpleName());
		}
	}

	private void compactSession(Long userId, String sessionId, String systemPromptUsed,
			List<AiChatMessage> rawMessages) {
		List<Message> compactionMessages = buildCompactionMessages(systemPromptUsed, rawMessages);
		ChatResponse response = this.chatClient.prompt().messages(compactionMessages).call().chatResponse();
		String summary = extractReply(response);
		if (!StringUtils.hasText(summary)) {
			throw new IllegalStateException("Empty compaction summary");
		}

		int keep = Math.max(1, Math.min(this.properties.keepRecentMessages(), rawMessages.size() - 1));
		int splitIndex = rawMessages.size() - keep;
		AiChatMessage lastSummarized = rawMessages.get(splitIndex - 1);
		AiChatMessage firstRetained = rawMessages.get(splitIndex);

		AiChatSession session = findSession(userId, sessionId);
		if (session == null) {
			throw new IllegalStateException("Chat session disappeared during compaction");
		}
		LocalDateTime now = LocalDateTime.now();
		session.setSummary(summary.trim());
		session.setSummarizedUntilId(lastSummarized.getId());
		session.setContextStartId(firstRetained.getId());
		session.setEpoch((session.getEpoch() == null ? 1 : session.getEpoch()) + 1);
		session.setCompressionStatus(AiChatSession.STATUS_READY);
		session.setSummaryUpdatedAt(now);
		session.setUpdatedAt(now);
		this.sessionMapper.updateById(session);
	}

	private void updateCompressionStatus(Long userId, String sessionId, String status) {
		try {
			AiChatSession session = findSession(userId, sessionId);
			if (session == null) {
				return;
			}
			session.setCompressionStatus(status);
			session.setUpdatedAt(LocalDateTime.now());
			this.sessionMapper.updateById(session);
		}
		catch (Exception ex) {
			log.warn("Could not update compaction status to {}: {}", status, ex.getClass().getSimpleName());
		}
	}

	private AiChatSession findSession(Long userId, String sessionId) {
		return this.sessionMapper.selectOne(new LambdaQueryWrapper<AiChatSession>()
			.eq(AiChatSession::getUserId, userId)
			.eq(AiChatSession::getSessionId, sessionId));
	}

	private void appendHistory(List<Message> messages, List<AiChatMessage> history) {
		for (AiChatMessage row : history) {
			if ("user".equals(row.getRole())) {
				messages.add(new UserMessage(row.getContent()));
			}
			else if ("assistant".equals(row.getRole())) {
				messages.add(new AssistantMessage(row.getContent()));
			}
		}
	}

	private String compressionInstruction() {
		return """
				【系统内部压缩指令，不属于真实用户发言】
				请对以上对话进行一次静默压缩，生成可继续使用的历史摘要。

				要求：
				1. 保留用户的身份背景、偏好与明确约束。
				2. 保留已经确认的关键事实：金额、日期、分类、预算、计划、订阅等。
				3. 对于用户更正过的信息，只保留更正后的最新值作为当前事实，不要把已被推翻的旧值写成当前事实。
				4. 对于带生效时间的变更，保留当前值和未来生效值及生效时间，不得提前把未来值当成当前值。
				5. 保留尚未决定、尚未执行的事项，并明确其状态。
				6. 摘要只作为历史背景，不要写成当前实时账单或余额；实时财务数据以工具查询为准。
				7. 不得编造信息，不得将推测写成事实。
				8. 使用简洁中文纯文本，不超过 %d 字，只输出摘要正文。
				""".formatted(this.properties.summaryMaxChars());
	}

	private String sessionKey(Long userId, String sessionId) {
		return userId + ":" + sessionId;
	}

}
