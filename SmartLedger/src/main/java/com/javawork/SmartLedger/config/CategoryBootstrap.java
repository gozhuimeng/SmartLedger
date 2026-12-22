package com.javawork.SmartLedger.config;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import com.javawork.SmartLedger.service.CategoryService;

@Component
@RequiredArgsConstructor
public class CategoryBootstrap implements ApplicationRunner {

	private final CategoryService categoryService;

	@Override
	public void run(ApplicationArguments args) {
		this.categoryService.migratePresetCategories();
	}

}
