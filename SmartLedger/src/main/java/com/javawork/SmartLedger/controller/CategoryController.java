package com.javawork.SmartLedger.controller;

import java.util.List;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.javawork.SmartLedger.common.Result;
import com.javawork.SmartLedger.dto.CategoryRequest;
import com.javawork.SmartLedger.security.SecurityUtils;
import com.javawork.SmartLedger.service.CategoryService;
import com.javawork.SmartLedger.vo.CategoryResponse;

@RestController
@RequestMapping("/api/categories")
@RequiredArgsConstructor
public class CategoryController {

	private final CategoryService categoryService;

	@GetMapping
	public Result<List<CategoryResponse>> list(@AuthenticationPrincipal Jwt jwt,
			@RequestParam(required = false) Integer type) {
		return Result.ok(this.categoryService.list(SecurityUtils.currentUserId(jwt), type));
	}

	@PostMapping
	public Result<CategoryResponse> create(@AuthenticationPrincipal Jwt jwt,
			@Valid @RequestBody CategoryRequest request) {
		return Result.ok(this.categoryService.create(SecurityUtils.currentUserId(jwt), request));
	}

	@PutMapping("/{id}")
	public Result<CategoryResponse> update(@AuthenticationPrincipal Jwt jwt, @PathVariable Long id,
			@Valid @RequestBody CategoryRequest request) {
		return Result.ok(this.categoryService.update(SecurityUtils.currentUserId(jwt), id, request));
	}

	@DeleteMapping("/{id}")
	public Result<Void> delete(@AuthenticationPrincipal Jwt jwt, @PathVariable Long id) {
		this.categoryService.delete(SecurityUtils.currentUserId(jwt), id);
		return Result.ok();
	}

}
