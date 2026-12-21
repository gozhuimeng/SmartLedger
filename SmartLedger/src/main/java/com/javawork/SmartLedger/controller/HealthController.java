package com.javawork.SmartLedger.controller;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.javawork.SmartLedger.common.Result;

@RestController
@RequestMapping("/api/health")
public class HealthController {

	@GetMapping
	public Result<Map<String, String>> health() {
		return Result.ok(Map.of("status", "UP", "service", "SmartLedger"));
	}

}
