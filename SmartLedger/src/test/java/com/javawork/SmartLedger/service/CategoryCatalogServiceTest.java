package com.javawork.SmartLedger.service;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import com.javawork.SmartLedger.dto.CategoryRequest;
import com.javawork.SmartLedger.vo.CategoryResponse;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class CategoryCatalogServiceTest {

	@Autowired
	private CategoryCatalogService categoryCatalogService;

	@Autowired
	private CategoryService categoryService;

	@Test
	void categoryPromptRefreshesAfterCreateUpdateAndDelete() {
		Long userId = 997L;
		this.categoryService.provisionPresetCategories(userId);
		String initial = this.categoryCatalogService.getCategoryPrompt(userId);
		assertThat(initial).contains("[当前用户分类列表").contains("餐饮").contains("工资").contains("id=");

		CategoryResponse created = this.categoryService.create(userId,
				new CategoryRequest("宠物测试", 1, "🐱", "#f43f5e"));
		String afterCreate = this.categoryCatalogService.getCategoryPrompt(userId);
		assertThat(afterCreate).contains("id=" + created.id() + " 名称=宠物测试");

		this.categoryService.update(userId, created.id(), new CategoryRequest("萌宠测试", 1, "🐱", "#f43f5e"));
		String afterUpdate = this.categoryCatalogService.getCategoryPrompt(userId);
		assertThat(afterUpdate).contains("名称=萌宠测试").doesNotContain("宠物测试");

		this.categoryService.delete(userId, created.id());
		String afterDelete = this.categoryCatalogService.getCategoryPrompt(userId);
		assertThat(afterDelete).doesNotContain("萌宠测试");
	}

}
