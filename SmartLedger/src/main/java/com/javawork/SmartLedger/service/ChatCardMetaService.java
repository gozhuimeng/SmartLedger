package com.javawork.SmartLedger.service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import com.javawork.SmartLedger.entity.AiChatMessageCard;
import com.javawork.SmartLedger.mapper.AiChatMessageCardMapper;
import com.javawork.SmartLedger.vo.BillDraftResponse;
import com.javawork.SmartLedger.vo.BillResponse;

/**
 * 持久化每条助手消息关联的草稿/入账卡片，用于历史记录刷新后恢复卡片。
 */
@Service
public class ChatCardMetaService {

	private final AiChatMessageCardMapper cardMapper;

	private final ObjectMapper objectMapper;

	public ChatCardMetaService(AiChatMessageCardMapper cardMapper, ObjectMapper objectMapper) {
		this.cardMapper = cardMapper;
		this.objectMapper = objectMapper;
	}

	public void save(Long userId, Long messageId, List<BillDraftResponse> pendingBills,
			List<BillResponse> savedBills) {
		if (messageId == null || ((pendingBills == null || pendingBills.isEmpty())
				&& (savedBills == null || savedBills.isEmpty()))) {
			return;
		}
		AiChatMessageCard card = new AiChatMessageCard();
		card.setUserId(userId);
		card.setMessageId(messageId);
		card.setPendingBillsJson(writeJson(pendingBills == null ? List.of() : pendingBills));
		card.setSavedBillsJson(writeJson(savedBills == null ? List.of() : savedBills));
		this.cardMapper.insert(card);
	}

	public Map<Long, ChatCardMeta> load(Long userId, List<Long> messageIds) {
		Map<Long, ChatCardMeta> result = new HashMap<>();
		if (messageIds == null || messageIds.isEmpty()) {
			return result;
		}
		List<AiChatMessageCard> cards = this.cardMapper.selectList(new LambdaQueryWrapper<AiChatMessageCard>()
			.eq(AiChatMessageCard::getUserId, userId)
			.in(AiChatMessageCard::getMessageId, messageIds));
		for (AiChatMessageCard card : cards) {
			List<BillDraftResponse> pending = readJson(card.getPendingBillsJson(),
					new TypeReference<List<BillDraftResponse>>() {
					});
			List<BillResponse> saved = readJson(card.getSavedBillsJson(), new TypeReference<List<BillResponse>>() {
			});
			result.put(card.getMessageId(), new ChatCardMeta(pending, saved));
		}
		return result;
	}

	private String writeJson(Object value) {
		try {
			return this.objectMapper.writeValueAsString(value);
		}
		catch (Exception ex) {
			return "[]";
		}
	}

	private <T> List<T> readJson(String json, TypeReference<List<T>> type) {
		if (!StringUtils.hasText(json)) {
			return List.of();
		}
		try {
			List<T> value = this.objectMapper.readValue(json, type);
			return value == null ? List.of() : value;
		}
		catch (Exception ex) {
			return List.of();
		}
	}

	public record ChatCardMeta(List<BillDraftResponse> pendingBills, List<BillResponse> savedBills) {
	}

}
