package com.javawork.SmartLedger.vo;

import java.util.List;

/**
 * 工具执行后立即推送的草稿快照，用于前端实时展示草稿新增、修改与入账转换。
 */
public record AiDraftUpdate(List<BillDraftResponse> pendingBills, List<BillResponse> savedBills) {
}
