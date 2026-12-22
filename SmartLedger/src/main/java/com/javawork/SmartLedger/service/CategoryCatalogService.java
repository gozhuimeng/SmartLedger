package com.javawork.SmartLedger.service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;

import com.javawork.SmartLedger.entity.Category;
import com.javawork.SmartLedger.mapper.CategoryMapper;

/**
 * 把当前用户的分类清单直接拼进系统提示词，避免模型每次记账都调用 listCategories。
 * 分类增删改时主动失效缓存，下一次对话重新拼接最新分类。
 */
@Service
public class CategoryCatalogService {

	private final CategoryMapper categoryMapper;

	private final Map<Long, String> cache = new ConcurrentHashMap<>();

	public CategoryCatalogService(CategoryMapper categoryMapper) {
		this.categoryMapper = categoryMapper;
	}

	public String getCategoryPrompt(Long userId) {
		return this.cache.computeIfAbsent(userId, this::buildCategoryPrompt);
	}

	public void invalidate(Long userId) {
		if (userId != null) {
			this.cache.remove(userId);
		}
	}

	public void invalidateAll() {
		this.cache.clear();
	}

	private String buildCategoryPrompt(Long userId) {
		List<Category> categories = this.categoryMapper.selectList(new LambdaQueryWrapper<Category>()
			.eq(Category::getUserId, userId)
			.orderByAsc(Category::getType)
			.orderByAsc(Category::getSort)
			.orderByAsc(Category::getId));
		StringBuilder sb = new StringBuilder();
		sb.append("\n\n[当前用户分类列表（实时提供，直接使用）]\n");
		List<Category> expenses = categories.stream().filter((c) -> Integer.valueOf(1).equals(c.getType())).toList();
		List<Category> incomes = categories.stream().filter((c) -> Integer.valueOf(2).equals(c.getType())).toList();
		sb.append("支出分类：");
		appendCategories(sb, expenses);
		sb.append("\n收入分类：");
		appendCategories(sb, incomes);
		sb.append("\n调用 createBillDraft、updateBillDraft 或查询账单时，直接使用上面清单中的真实 categoryId；")
			.append("不要每次记账都调用 listCategories。只有用户明确要求查看或核对分类、或者清单中找不到合适分类时，才调用 listCategories。\n");
		return sb.toString();
	}

	private void appendCategories(StringBuilder sb, List<Category> categories) {
		if (categories.isEmpty()) {
			sb.append("（无）");
			return;
		}
		for (int i = 0; i < categories.size(); i++) {
			Category category = categories.get(i);
			if (i > 0) {
				sb.append("；");
			}
			sb.append("id=").append(category.getId()).append(" 名称=").append(category.getName());
		}
	}

}
