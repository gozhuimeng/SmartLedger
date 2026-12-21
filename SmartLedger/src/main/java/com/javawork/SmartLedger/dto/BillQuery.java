package com.javawork.SmartLedger.dto;

import java.time.LocalDate;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;

import org.springframework.format.annotation.DateTimeFormat;

@Data
public class BillQuery {

	private Integer type;

	private Long categoryId;

	@DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
	private LocalDate startDate;

	@DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
	private LocalDate endDate;

	private String keyword;

	@Min(value = 1, message = "页码必须大于 0")
	private long page = 1;

	@Min(value = 1, message = "每页条数必须大于 0")
	@Max(value = 100, message = "每页最多 100 条")
	private long size = 10;

}
