package com.javawork.SmartLedger.vo;

import java.util.List;

public record ChatHistoryPageResponse(String sessionId, List<ChatMessageResponse> messages, boolean hasMore,
		Long nextBeforeId) {
}
