package com.javawork.SmartLedger.vo;

import java.math.BigDecimal;

public record CategoryStatItem(Long categoryId, String name, String icon, String color, BigDecimal amount,
		BigDecimal percent) {
}
