package com.javawork.SmartLedger.vo;

import java.math.BigDecimal;
import java.time.LocalDate;

public record BillDraftResponse(Long categoryId, String categoryName, Integer type, BigDecimal amount,
		LocalDate billTime, String remark, Integer source) {
}
