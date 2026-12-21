package com.javawork.SmartLedger.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record BillRequest(@NotNull(message = "请选择分类") Long categoryId,
		@NotNull(message = "收支类型不能为空") @Min(value = 1, message = "收支类型只能为 1 或 2") @Max(value = 2,
				message = "收支类型只能为 1 或 2") Integer type,
		@NotNull(message = "金额不能为空") @DecimalMin(value = "0.01", message = "金额必须大于 0") @Digits(integer = 10,
				fraction = 2, message = "金额最多 10 位整数、2 位小数") BigDecimal amount,
		@NotNull(message = "请选择账单日期") LocalDate billTime,
		@Size(max = 200, message = "备注最多 200 个字符") String remark,
		@Min(value = 1, message = "来源类型只能为 1、2 或 3") @Max(value = 3,
				message = "来源类型只能为 1、2 或 3") Integer source) {
}
