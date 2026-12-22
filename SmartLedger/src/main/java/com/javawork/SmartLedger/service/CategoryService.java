package com.javawork.SmartLedger.service;

import java.util.List;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.javawork.SmartLedger.common.BizException;
import com.javawork.SmartLedger.common.ErrorCode;
import com.javawork.SmartLedger.dto.CategoryRequest;
import com.javawork.SmartLedger.entity.Bill;
import com.javawork.SmartLedger.entity.Category;
import com.javawork.SmartLedger.mapper.BillMapper;
import com.javawork.SmartLedger.mapper.CategoryMapper;
import com.javawork.SmartLedger.vo.CategoryResponse;

@Service
@RequiredArgsConstructor
public class CategoryService {

	private final CategoryMapper categoryMapper;

	private final BillMapper billMapper;

	public List<CategoryResponse> list(Long userId, Integer type) {
		if (type != null && type != 1 && type != 2) {
			throw new BizException(ErrorCode.BAD_REQUEST, "收支类型只能为 1 或 2");
		}
		LambdaQueryWrapper<Category> wrapper = visibleTo(userId);
		if (type != null) {
			wrapper.eq(Category::getType, type);
		}
		wrapper.orderByAsc(Category::getType).orderByAsc(Category::getSort).orderByAsc(Category::getId);
		return this.categoryMapper.selectList(wrapper)
			.stream()
			.map((category) -> toResponse(category, countBills(userId, category.getId())))
			.toList();
	}

	@Transactional
	public CategoryResponse create(Long userId, CategoryRequest request) {
		String name = request.name().trim();
		ensureNameAvailable(userId, name, request.type(), null);

		Category category = new Category();
		category.setUserId(userId);
		category.setName(name);
		category.setType(request.type());
		category.setIcon(StringUtils.hasText(request.icon()) ? request.icon().trim() : "📦");
		category.setColor(StringUtils.hasText(request.color()) ? request.color().trim() : "#94a3b8");
		category.setSort(100);
		this.categoryMapper.insert(category);
		return toResponse(category, 0);
	}

	@Transactional
	public CategoryResponse update(Long userId, Long categoryId, CategoryRequest request) {
		Category category = requireOwnedCustom(userId, categoryId);
		if (!category.getType().equals(request.type()) && countBills(userId, categoryId) > 0) {
			throw new BizException(ErrorCode.CONFLICT, "该分类下已有账单，不能修改收支类型");
		}

		String name = request.name().trim();
		ensureNameAvailable(userId, name, request.type(), categoryId);
		category.setName(name);
		category.setType(request.type());
		if (StringUtils.hasText(request.icon())) {
			category.setIcon(request.icon().trim());
		}
		if (StringUtils.hasText(request.color())) {
			category.setColor(request.color().trim());
		}
		this.categoryMapper.updateById(category);
		return toResponse(category, countBills(userId, categoryId));
	}

	@Transactional
	public void delete(Long userId, Long categoryId) {
		Category category = requireOwnedCustom(userId, categoryId);
		if (category.getUserId() == null) {
			throw new BizException(ErrorCode.FORBIDDEN, "系统预置分类不可删除");
		}
		if (countBills(userId, categoryId) > 0) {
			throw new BizException(ErrorCode.CONFLICT, "该分类下已有账单，无法删除");
		}
		this.categoryMapper.deleteById(categoryId);
	}

	private Category requireOwnedCustom(Long userId, Long categoryId) {
		Category category = this.categoryMapper.selectById(categoryId);
		if (category == null) {
			throw new BizException(ErrorCode.NOT_FOUND, "分类不存在");
		}
		if (category.getUserId() == null) {
			throw new BizException(ErrorCode.FORBIDDEN, "系统预置分类不可修改或删除");
		}
		if (!category.getUserId().equals(userId)) {
			throw new BizException(ErrorCode.FORBIDDEN, "无权操作该分类");
		}
		return category;
	}

	private void ensureNameAvailable(Long userId, String name, Integer type, Long excludeId) {
		LambdaQueryWrapper<Category> wrapper = visibleTo(userId);
		wrapper.eq(Category::getType, type).eq(Category::getName, name);
		if (excludeId != null) {
			wrapper.ne(Category::getId, excludeId);
		}
		if (this.categoryMapper.selectCount(wrapper) > 0) {
			throw new BizException(ErrorCode.CONFLICT, "同类型下已存在同名分类");
		}
	}

	private long countBills(Long userId, Long categoryId) {
		return this.billMapper.selectCount(new LambdaQueryWrapper<Bill>().eq(Bill::getUserId, userId)
			.eq(Bill::getCategoryId, categoryId));
	}

	private LambdaQueryWrapper<Category> visibleTo(Long userId) {
		return new LambdaQueryWrapper<Category>()
			.and((wrapper) -> wrapper.isNull(Category::getUserId).or().eq(Category::getUserId, userId));
	}

	private CategoryResponse toResponse(Category category, long billCount) {
		return new CategoryResponse(category.getId(), category.getName(), category.getType(), category.getIcon(),
				category.getColor(), category.getUserId() == null, billCount);
	}

}
