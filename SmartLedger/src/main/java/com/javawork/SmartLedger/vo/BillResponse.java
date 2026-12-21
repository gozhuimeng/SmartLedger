package com.javawork.SmartLedger.vo;

import java.math.BigDecimal;
import java.time.LocalDate;

public record BillResponse(Long id, Long categoryId, String categoryName, String categoryIcon, String categoryColor,
		Integer type, BigDecimal amount, LocalDate billTime, String remark, Integer source) {
}
