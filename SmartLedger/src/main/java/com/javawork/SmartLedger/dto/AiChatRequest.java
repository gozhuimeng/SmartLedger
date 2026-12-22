package com.javawork.SmartLedger.dto;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import com.javawork.SmartLedger.vo.BillDraftResponse;

public record AiChatRequest(@Size(max = 64, message = "会话标识最多 64 个字符") String sessionId,
		@NotBlank(message = "消息内容不能为空") @Size(max = 1000, message = "消息内容最多 1000 个字符") String message,
		BillDraftResponse pendingBill, List<BillDraftResponse> pendingBills) {

	public List<BillDraftResponse> effectivePendingBills() {
		if (this.pendingBills != null) {
			return this.pendingBills;
		}
		if (this.pendingBill != null) {
			return List.of(this.pendingBill);
		}
		return List.of();
	}

}
