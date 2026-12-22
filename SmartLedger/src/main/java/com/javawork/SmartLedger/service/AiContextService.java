package com.javawork.SmartLedger.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
import org.springframework.ai.openai.OpenAiChatOptions;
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
import com.javawork.SmartLedger.vo.BillDraftResponse;
import com.javawork.SmartLedger.vo.ChatHistoryPageResponse;
import com.javawork.SmartLedger.vo.ChatMessageResponse;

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
		awaitPendingCompaction(userId, sessionId, COMPACTION_WAIT_SECONDS);
	}

	public void awaitPendingCompaction(Long userId, String sessionId, long timeoutSeconds) {
		CompletableFuture<Void> future = this.compactionFutures.get(sessionKey(userId, sessionId));
		if (future == null) {
			return;
		}
		try {
			future.get(Math.max(0, timeoutSeconds), TimeUnit.SECONDS);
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

	/**
	 * 每个账户在服务端对应一个主会话（取该用户最近创建的会话；没有时创建 account-{userId}）。
	 * 同一账户在不同设备访问时会解析到同一个 sessionId，从而共享历史。
	 */
	public String resolveAccountSessionId(Long userId) {
		AiChatSession latest = this.sessionMapper.selectOne(new LambdaQueryWrapper<AiChatSession>()
			.eq(AiChatSession::getUserId, userId)
			.orderByDesc(AiChatSession::getId)
			.last("LIMIT 1"));
		if (latest != null && StringUtils.hasText(latest.getSessionId())) {
			return latest.getSessionId();
		}
		String sessionId = "account-" + userId;
		getOrCreateSession(userId, sessionId);
		return sessionId;
	}

	/**
	 * 按游标分页读取账户历史消息：beforeId 为当前已加载的最旧消息 id，返回更早的一页（按 id 升序）。
	 */
	public ChatHistoryPageResponse historyPage(Long userId, String sessionId, int limit, Long beforeId) {
		String resolvedSessionId = StringUtils.hasText(sessionId) ? sessionId.trim()
				: resolveAccountSessionId(userId);
		int pageSize = Math.max(1, Math.min(limit, 100));
		LambdaQueryWrapper<AiChatMessage> wrapper = new LambdaQueryWrapper<AiChatMessage>()
			.eq(AiChatMessage::getUserId, userId)
			.eq(AiChatMessage::getSessionId, resolvedSessionId);
		if (beforeId != null && beforeId > 0) {
			wrapper.lt(AiChatMessage::getId, beforeId);
		}
		wrapper.orderByDesc(AiChatMessage::getId).last("LIMIT " + (pageSize + 1));
		List<AiChatMessage> rows = this.messageMapper.selectList(wrapper);
		boolean hasMore = rows.size() > pageSize;
		List<AiChatMessage> pageRows = new ArrayList<>(
				hasMore ? rows.subList(0, pageSize) : rows);
		Collections.reverse(pageRows);
		Long nextBeforeId = pageRows.isEmpty() ? null : pageRows.get(0).getId();
		List<ChatMessageResponse> messages = pageRows.stream()
			.map((row) -> new ChatMessageResponse(row.getId(), row.getRole(), row.getContent(), row.getCreatedAt(), null,
					null))
			.toList();
		return new ChatHistoryPageResponse(resolvedSessionId, messages, hasMore, nextBeforeId);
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
				3. 用户表达任何记账/收入/支出意图时，必须调用 createBillDraft 生成待确认账单草稿，不得直接声称已经记账或入账，也不得只在文字里输出草稿而不调用工具。用户一次描述多笔账单时，必须分别多次调用 createBillDraft 生成全部草稿，不得只生成一笔就要求用户先确认再生成下一笔。分类 id 请直接使用 [当前用户分类列表] 中提供的真实 id，不需要每次调用 listCategories；只有用户明确要求查看/核对分类、或列表中没有合适分类时才调用 listCategories。
				4. 如果当前已经存在待确认草稿（请求中的 pendingBills），用户要求修改金额、分类、日期、备注或收支类型时，必须调用 updateBillDraft（默认修改最近一笔草稿），不要重新调用 createBillDraft 覆盖已有草稿；新增另一笔账单时继续调用 createBillDraft。
				5. createBillDraft 或 updateBillDraft 成功后，请用简洁中文说明各笔草稿的分类、金额、日期和备注，并明确提示用户确认后入账。
				6. 只有用户明确确认草稿（例如回复“确认”“没问题”“就按这个记”）时，才调用 confirmBillDraft 将草稿保存为真实账单；用户只是询问或修改时不得调用。用户确认全部草稿时调用 confirmBillDraft 且不传筛选参数（一次保存全部）；用户只确认其中某笔时传入对应的 categoryId 或 amount 筛选。保存成功后说明已经入账的记录，不得重复保存。
				7. 如果用户要求取消草稿，请不要调用保存工具，并告知用户可以忽略或重新发起记账。
				8. 不要向用户索要或猜测 userId；工具已经绑定当前登录用户。
				9. 金额保留两位小数，日期使用 yyyy-MM-dd 格式；回复简洁清晰，使用纯文本，不要输出 Markdown 表格。
				10. 日期相关表述以今天日期为准：“昨天”是今天减一天，“前天”是今天减两天。
				11. 用户输入可能来自语音识别（ASR），可能存在同音字、近音词、英文术语或数字等识别误差；请结合上下文、对话主题和常见表达合理推断真实意图，不要机械按错字曲解用户，也不要在回复中罗列或嘲笑识别错误。如果关键信息存在明显歧义、无法判断真实意图，请先用简洁自然的一句话向用户确认或询问，不要编造。
				12. 若历史助手消息末尾带有“（用户打断）”，表示该回复当时被用户打断、内容可能不完整，不代表用户确认过的事实；后续判断以最新用户消息和工具实时返回为准。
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

	public String appendPendingBillState(String systemPrompt, BillDraftResponse pendingBill) {
		return (systemPrompt == null ? "" : systemPrompt) + pendingBillStatePrompt(pendingBill);
	}

	public String pendingBillStatePrompt(BillDraftResponse pendingBill) {
		return pendingBillStatePrompt(pendingBill == null ? List.of() : List.of(pendingBill));
	}

	public String pendingBillStatePrompt(List<BillDraftResponse> pendingBills) {
		List<BillDraftResponse> drafts = pendingBills == null ? List.of() : pendingBills;
		StringBuilder sb = new StringBuilder();
		sb.append("\n\n[当前待确认草稿状态]\n");
		if (drafts.isEmpty()) {
			sb.append("当前没有待确认账单草稿。\n")
				.append("如果用户本轮描述了新的记账/收入内容（例如“昨天吃饭花了十五块”），你必须先调用 createBillDraft 生成草稿，"
						+ "不能只在文字里复述一份所谓草稿或直接声称已生成草稿；只有工具调用成功后，才能向用户说明草稿内容并请用户确认。\n")
				.append("如果用户一次描述多笔账单，必须分别多次调用 createBillDraft 生成多笔草稿，再一起请用户确认，不要只生成一笔。\n")
				.append("如果用户本轮只说“确认”但当前没有待确认草稿，不要凭空调用 createBillDraft 重建草稿，应告知当前没有可确认的草稿。\n");
		}
		else {
			sb.append("当前存在 ").append(drafts.size()).append(" 笔待确认账单草稿：\n");
			for (int i = 0; i < drafts.size(); i++) {
				BillDraftResponse draft = drafts.get(i);
				sb.append(i + 1).append(". ")
					.append("categoryId=").append(draft.categoryId())
					.append(", categoryName=").append(draft.categoryName() == null ? "" : draft.categoryName())
					.append(", type=").append(draft.type())
					.append(", amount=").append(draft.amount())
					.append(", billTime=").append(draft.billTime())
					.append(", remark=").append(draft.remark() == null ? "" : draft.remark())
					.append("\n");
			}
			sb.append("如果用户明确确认全部草稿（如“确认”“都确认”“没问题”），调用一次 confirmBillDraft 且不传筛选参数，一次保存全部草稿；"
					+ "如果用户只确认其中某笔，可传 categoryId 或 amount 筛选。"
					+ "如果用户要求修改，调用 updateBillDraft 修改最近一笔草稿；"
					+ "如果用户要求新增另一笔，继续调用 createBillDraft，不要重复创建已有草稿。\n");
		}
		sb.append("注意：历史对话中如果存在助手只口头声称“已生成草稿/已入账成功”却没有实际工具记录的旧回复，它们属于历史错误示例，禁止模仿；"
				+ "本轮必须以当前真实草稿状态为准并调用对应工具。\n");
		return sb.toString();
	}

	public List<Message> buildPromptMessages(String systemPrompt, List<AiChatMessage> history, String userMessage) {
		return buildPromptMessages(systemPrompt, history, userMessage, null);
	}

	public List<Message> buildPromptMessages(String systemPrompt, List<AiChatMessage> history, String userMessage,
			String trailingSystemPrompt) {
		List<Message> messages = new ArrayList<>();
		messages.add(new SystemMessage(systemPrompt));
		appendHistory(messages, history);
		if (StringUtils.hasText(trailingSystemPrompt)) {
			messages.add(new SystemMessage(trailingSystemPrompt));
		}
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

	/**
	 * 语音链路可覆盖模型与思考等级；文字链路继续使用全局默认配置。
	 */
	public Flux<String> streamWithTools(List<Message> messages, Object tool, String model, String thinking) {
		if (!StringUtils.hasText(model) && !StringUtils.hasText(thinking)) {
			return streamWithTools(messages, tool);
		}
		OpenAiChatOptions.Builder options = OpenAiChatOptions.builder();
		if (StringUtils.hasText(model)) {
			options.model(model.trim());
		}
		String mode = thinking == null ? "" : thinking.trim().toLowerCase(Locale.ROOT);
		if ("low".equals(mode)) {
			options.reasoningEffort("low");
		}
		else if ("off".equals(mode)) {
			if (model != null && model.toLowerCase(Locale.ROOT).contains("qwen")) {
				options.extraBody(Map.of("chat_template_kwargs", Map.of("enable_thinking", false)));
			}
			else {
				options.reasoningEffort("low");
			}
		}
		return this.chatClient.prompt().messages(messages).options(options).tools(tool).stream().content();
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
				9. 待确认账单草稿是临时会话状态，不计入历史摘要的待处理事项；不要写“当前有待确认草稿”或把草稿写成已入账记录，只保留已确认入账的账目与用户明确提出的其他事项。用户一次确认多笔入账时需全部记录。
				""".formatted(this.properties.summaryMaxChars());
	}

	private String sessionKey(Long userId, String sessionId) {
		return userId + ":" + sessionId;
	}

}
