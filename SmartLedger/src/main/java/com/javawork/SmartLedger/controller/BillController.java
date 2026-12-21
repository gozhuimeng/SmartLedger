package com.javawork.SmartLedger.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.javawork.SmartLedger.common.PageResult;
import com.javawork.SmartLedger.common.Result;
import com.javawork.SmartLedger.dto.BillQuery;
import com.javawork.SmartLedger.dto.BillRequest;
import com.javawork.SmartLedger.security.SecurityUtils;
import com.javawork.SmartLedger.service.BillService;
import com.javawork.SmartLedger.vo.BillResponse;

@RestController
@RequestMapping("/api/bills")
@RequiredArgsConstructor
public class BillController {

	private final BillService billService;

	@GetMapping
	public Result<PageResult<BillResponse>> page(@AuthenticationPrincipal Jwt jwt,
			@Valid @ModelAttribute BillQuery query) {
		return Result.ok(this.billService.page(SecurityUtils.currentUserId(jwt), query));
	}

	@GetMapping("/{id}")
	public Result<BillResponse> detail(@AuthenticationPrincipal Jwt jwt, @PathVariable Long id) {
		return Result.ok(this.billService.detail(SecurityUtils.currentUserId(jwt), id));
	}

	@PostMapping
	public Result<BillResponse> create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody BillRequest request) {
		return Result.ok(this.billService.create(SecurityUtils.currentUserId(jwt), request));
	}

	@PutMapping("/{id}")
	public Result<BillResponse> update(@AuthenticationPrincipal Jwt jwt, @PathVariable Long id,
			@Valid @RequestBody BillRequest request) {
		return Result.ok(this.billService.update(SecurityUtils.currentUserId(jwt), id, request));
	}

	@DeleteMapping("/{id}")
	public Result<Void> delete(@AuthenticationPrincipal Jwt jwt, @PathVariable Long id) {
		this.billService.delete(SecurityUtils.currentUserId(jwt), id);
		return Result.ok();
	}

}
