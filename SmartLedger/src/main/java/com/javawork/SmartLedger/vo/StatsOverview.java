package com.javawork.SmartLedger.vo;

import java.math.BigDecimal;

public record StatsOverview(BigDecimal income, BigDecimal expense, BigDecimal balance, long count) {
}
