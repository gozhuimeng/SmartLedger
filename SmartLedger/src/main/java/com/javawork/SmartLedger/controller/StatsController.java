package com.javawork.SmartLedger.controller;

import java.util.List;

import lombok.RequiredArgsConstructor;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.javawork.SmartLedger.common.Result;
import com.javawork.SmartLedger.security.SecurityUtils;
import com.javawork.SmartLedger.service.StatsService;
import com.javawork.SmartLedger.vo.CategoryStatItem;
import com.javawork.SmartLedger.vo.StatsOverview;
import com.javawork.SmartLedger.vo.TrendItem;

@RestController
@RequestMapping("/api/stats")
@RequiredArgsConstructor
public class StatsController {

	private final StatsService statsService;

	@GetMapping("/overview")
	public Result<StatsOverview> overview(@AuthenticationPrincipal Jwt jwt,
			@RequestParam(required = false) String month) {
		return Result.ok(this.statsService.overview(SecurityUtils.currentUserId(jwt), month));
	}

	@GetMapping("/category")
	public Result<List<CategoryStatItem>> category(@AuthenticationPrincipal Jwt jwt,
			@RequestParam(required = false) String month, @RequestParam(required = false) Integer type) {
		return Result.ok(this.statsService.categoryStats(SecurityUtils.currentUserId(jwt), month, type));
	}

	@GetMapping("/trend")
	public Result<List<TrendItem>> trend(@AuthenticationPrincipal Jwt jwt,
			@RequestParam(required = false) String start, @RequestParam(required = false) String end) {
		return Result.ok(this.statsService.trend(SecurityUtils.currentUserId(jwt), start, end));
	}

}
