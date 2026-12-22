package com.javawork.SmartLedger.service;

import java.util.List;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.javawork.SmartLedger.common.BizException;
import com.javawork.SmartLedger.common.ErrorCode;
import com.javawork.SmartLedger.dto.CategoryRequest;
import com.javawork.SmartLedger.entity.Bill;
import com.javawork.SmartLedger.entity.Category;
import com.javawork.SmartLedger.entity.SysUser;
import com.javawork.SmartLedger.mapper.BillMapper;
import com.javawork.SmartLedger.mapper.CategoryMapper;
import com.javawork.SmartLedger.mapper.SysUserMapper;
import com.javawork.SmartLedger.vo.CategoryResponse;

@Service
@RequiredArgsConstructor
public class CategoryService {

	private final CategoryMapper categoryMapper;

	private final BillMapper billMapper;

	private final SysUserMapper userMapper;

	private final CategoryCatalogService categoryCatalogService;

	public List<CategoryResponse> list(Long userId, Integer type) {
		if (type != null && type != 1 && type != 2) {
			throw new BizException(ErrorCode.BAD_REQUEST, "收支类型只能为 1 或 2");
		}
		LambdaQueryWrapper<Category> wrapper = ownedBy(userId);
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
		category.setPreset(0);
		this.categoryMapper.insert(category);
		this.categoryCatalogService.invalidate(userId);
		return toResponse(category, 0);
	}

	@Transactional
	public CategoryResponse update(Long userId, Long categoryId, CategoryRequest request) {
		Category category = requireOwned(userId, categoryId);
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
		this.categoryCatalogService.invalidate(userId);
		return toResponse(category, countBills(userId, categoryId));
	}

	@Transactional
	public void delete(Long userId, Long categoryId) {
		requireOwned(userId, categoryId);
		if (countBills(userId, categoryId) > 0) {
			throw new BizException(ErrorCode.CONFLICT, "该分类下已有账单，无法删除");
		}
		this.categoryMapper.deleteById(categoryId);
		this.categoryCatalogService.invalidate(userId);
	}

	/**
	 * 新用户注册时，把系统模板分类复制为归属于该用户的初始分类。
	 */
	@Transactional
	public void provisionPresetCategories(Long userId) {
		List<Category> templates = listTemplates();
		for (Category template : templates) {
			Category own = findOwnedByNameType(userId, template.getName(), template.getType());
			if (own == null) {
				this.categoryMapper.insert(copyFromTemplate(template, userId));
			}
		}
		this.categoryCatalogService.invalidate(userId);
	}

	/**
	 * 启动时迁移旧数据：为历史用户复制系统模板分类，并把旧账单从模板分类迁移到用户自己的分类。
	 * 可重复执行。
	 */
	@Transactional
	public void migratePresetCategories() {
		List<Category> templates = listTemplates();
		if (templates.isEmpty()) {
			return;
		}
		for (Category template : templates) {
			if (!Integer.valueOf(1).equals(template.getPreset())) {
				template.setPreset(1);
				this.categoryMapper.updateById(template);
			}
		}

		List<SysUser> users = this.userMapper.selectList(null);
		for (SysUser user : users) {
			for (Category template : templates) {
				Category own = findOwnedByNameType(user.getId(), template.getName(), template.getType());
				if (own == null) {
					own = copyFromTemplate(template, user.getId());
					this.categoryMapper.insert(own);
				}
				this.billMapper.update(null, new LambdaUpdateWrapper<Bill>()
					.eq(Bill::getUserId, user.getId())
					.eq(Bill::getCategoryId, template.getId())
					.set(Bill::getCategoryId, own.getId()));
			}
		}
		this.categoryCatalogService.invalidateAll();
	}

	private List<Category> listTemplates() {
		return this.categoryMapper.selectList(new LambdaQueryWrapper<Category>()
			.isNull(Category::getUserId)
			.orderByAsc(Category::getSort)
			.orderByAsc(Category::getId));
	}

	private Category findOwnedByNameType(Long userId, String name, Integer type) {
		return this.categoryMapper.selectOne(new LambdaQueryWrapper<Category>()
			.eq(Category::getUserId, userId)
			.eq(Category::getType, type)
			.eq(Category::getName, name)
			.last("LIMIT 1"));
	}

	private Category copyFromTemplate(Category template, Long userId) {
		Category copy = new Category();
		copy.setUserId(userId);
		copy.setName(template.getName());
		copy.setType(template.getType());
		copy.setIcon(template.getIcon());
		copy.setColor(template.getColor());
		copy.setSort(template.getSort());
		copy.setPreset(1);
		return copy;
	}

	private Category requireOwned(Long userId, Long categoryId) {
		Category category = this.categoryMapper.selectById(categoryId);
		if (category == null) {
			throw new BizException(ErrorCode.NOT_FOUND, "分类不存在");
		}
		if (category.getUserId() == null || !category.getUserId().equals(userId)) {
			throw new BizException(ErrorCode.FORBIDDEN, "无权操作该分类");
		}
		return category;
	}

	private void ensureNameAvailable(Long userId, String name, Integer type, Long excludeId) {
		LambdaQueryWrapper<Category> wrapper = ownedBy(userId);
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

	private LambdaQueryWrapper<Category> ownedBy(Long userId) {
		return new LambdaQueryWrapper<Category>().eq(Category::getUserId, userId);
	}

	private CategoryResponse toResponse(Category category, long billCount) {
		return new CategoryResponse(category.getId(), category.getName(), category.getType(), category.getIcon(),
				category.getColor(), Integer.valueOf(1).equals(category.getPreset()), billCount);
	}

}
