package com.javawork.SmartLedger.vo;

import java.math.BigDecimal;
import java.util.List;

public record BillPageResponse(List<BillResponse> records, long total, long page, long size, BigDecimal income,
		BigDecimal expense) {
}
