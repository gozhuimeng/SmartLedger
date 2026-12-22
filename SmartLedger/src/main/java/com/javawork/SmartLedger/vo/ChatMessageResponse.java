package com.javawork.SmartLedger.vo;

import java.time.LocalDateTime;
import java.util.List;

public record ChatMessageResponse(Long id, String role, String content, LocalDateTime createdAt,
		List<BillDraftResponse> pendingBills, List<BillResponse> savedBills) {
}
