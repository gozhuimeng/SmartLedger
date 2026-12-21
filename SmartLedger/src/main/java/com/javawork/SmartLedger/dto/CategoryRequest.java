package com.javawork.SmartLedger.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CategoryRequest(
		@NotBlank(message = "分类名称不能为空") @Size(max = 20, message = "分类名称最多 20 个字符") String name,
		@NotNull(message = "收支类型不能为空") @Min(value = 1, message = "收支类型只能为 1 或 2") @Max(value = 2,
				message = "收支类型只能为 1 或 2") Integer type,
		@Size(max = 20, message = "图标标识过长") String icon,
		@Pattern(regexp = "^#[0-9a-fA-F]{6}$", message = "颜色格式应为 #RRGGBB") String color) {
}
