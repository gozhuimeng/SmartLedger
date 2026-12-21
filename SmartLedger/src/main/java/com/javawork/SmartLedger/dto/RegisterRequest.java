package com.javawork.SmartLedger.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
		@NotBlank(message = "用户名不能为空") @Size(min = 3, max = 30, message = "用户名长度应为 3~30 个字符") @Pattern(
				regexp = "^[a-zA-Z0-9_-]+$", message = "用户名仅支持字母、数字、下划线和短横线") String username,
		@NotBlank(message = "密码不能为空") @Size(min = 6, max = 72, message = "密码长度应为 6~72 个字符") String password,
		@Size(max = 30, message = "昵称最多 30 个字符") String nickname) {
}
