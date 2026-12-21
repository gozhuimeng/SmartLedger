package com.javawork.SmartLedger.vo;

public record AiChatResponse(String sessionId, String reply, BillDraftResponse pendingBill, BillResponse savedBill) {
}
