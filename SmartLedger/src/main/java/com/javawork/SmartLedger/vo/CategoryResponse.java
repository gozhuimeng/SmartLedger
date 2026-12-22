package com.javawork.SmartLedger.vo;

public record CategoryResponse(Long id, String name, Integer type, String icon, String color, boolean preset,
		long billCount) {
}
