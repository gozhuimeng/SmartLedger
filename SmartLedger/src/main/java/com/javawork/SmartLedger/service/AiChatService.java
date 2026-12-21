package com.javawork.SmartLedger.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.javawork.SmartLedger.ai.tool.LedgerTools;
import com.javawork.SmartLedger.common.BizException;
import com.javawork.SmartLedger.common.ErrorCode;
import com.javawork.SmartLedger.dto.AiChatRequest;
import com.javawork.SmartLedger.entity.AiChatMessage;
import com.javawork.SmartLedger.mapper.AiChatMessageMapper;
import com.javawork.SmartLedger.mapper.CategoryMapper;
import com.javawork.SmartLedger.vo.AiChatResponse;
import com.javawork.SmartLedger.vo.ChatMessageResponse;

@Service
public class AiChatService {

	private static final Logger log = LoggerFactory.getLogger(AiChatService.class);

	private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

	private static final int HISTORY_LIMIT = 20;

	private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd EEEE", Locale.CHINA);

	private final ChatClient chatClient;

	private final AiChatMessageMapper messageMapper;

	private final StatsService statsService;

	private final BillService billService;

	private final CategoryMapper categoryMapper;

	private final ObjectMapper objectMapper;

	public AiChatService(ChatClient.Builder chatClientBuilder, AiChatMessageMapper messageMapper,
			StatsService statsService, BillService billService, CategoryMapper categoryMapper,
			ObjectMapper objectMapper) {
		this.chatClient = chatClientBuilder.build();
		this.messageMapper = messageMapper;
		this.statsService = statsService;
		this.billService = billService;
		this.categoryMapper = categoryMapper;
		this.objectMapper = objectMapper;
	}

	public AiChatResponse chat(Long userId, AiChatRequest request) {
		String sessionId = StringUtils.hasText(request.sessionId()) ? request.sessionId().trim()
				: UUID.randomUUID().toString();
		String userMessage = request.message().trim();

		List<Message> history = loadHistoryMessages(userId, sessionId);
		LedgerTools tools = new LedgerTools(userId, this.statsService, this.billService, this.categoryMapper,
				this.objectMapper, request.pendingBill());

		String reply;
		try {
			ChatResponse response = this.chatClient.prompt()
				.system(buildSystemPrompt())
				.messages(history)
				.user(userMessage)
				.tools(tools)
				.call()
				.chatResponse();
			reply = extractReply(response);
		}
		catch (Exception ex) {
			log.error("AI chat request failed: {}", ex.getClass().getSimpleName() + ": " + ex.getMessage());
			throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "AI 服务暂时不可用，请稍后重试");
		}

		if (!StringUtils.hasText(reply)) {
			throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "AI 服务未返回有效内容");
		}

		String trimmedReply = reply.trim();
		saveMessage(userId, sessionId, "user", userMessage);
		saveMessage(userId, sessionId, "assistant", trimmedReply);
		return new AiChatResponse(sessionId, trimmedReply, tools.getPendingBill(), tools.getSavedBill());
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
			.map((row) -> new ChatMessageResponse(row.getId(), row.getRole(), row.getContent(), row.getCreatedAt()))
			.toList();
	}

	private List<Message> loadHistoryMessages(Long userId, String sessionId) {
		List<AiChatMessage> rows = this.messageMapper.selectList(new LambdaQueryWrapper<AiChatMessage>()
			.eq(AiChatMessage::getUserId, userId)
			.eq(AiChatMessage::getSessionId, sessionId)
			.orderByDesc(AiChatMessage::getId)
			.last("LIMIT " + HISTORY_LIMIT));
		Collections.reverse(rows);
		List<Message> messages = new ArrayList<>();
		for (AiChatMessage row : rows) {
			if ("user".equals(row.getRole())) {
				messages.add(new UserMessage(row.getContent()));
			}
			else if ("assistant".equals(row.getRole())) {
				messages.add(new AssistantMessage(row.getContent()));
			}
		}
		return messages;
	}

	private void saveMessage(Long userId, String sessionId, String role, String content) {
		AiChatMessage message = new AiChatMessage();
		message.setUserId(userId);
		message.setSessionId(sessionId);
		message.setRole(role);
		message.setContent(content);
		this.messageMapper.insert(message);
	}

	private String extractReply(ChatResponse response) {
		if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
			return null;
		}
		return response.getResult().getOutput().getText();
	}

	private String buildSystemPrompt() {
		String today = LocalDate.now(ZONE).format(DATE_FORMAT);
		return """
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
	}

}
