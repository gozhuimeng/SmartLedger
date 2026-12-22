package com.javawork.SmartLedger.vo;

import java.util.List;

public record AiChatResponse(String sessionId, String reply, List<BillDraftResponse> pendingBills,
		List<BillResponse> savedBills) {
}
