package com.javawork.SmartLedger.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.javawork.SmartLedger.common.BizException;
import com.javawork.SmartLedger.common.ErrorCode;
import com.javawork.SmartLedger.dto.BillQuery;
import com.javawork.SmartLedger.dto.BillRequest;
import com.javawork.SmartLedger.entity.Bill;
import com.javawork.SmartLedger.entity.Category;
import com.javawork.SmartLedger.mapper.BillMapper;
import com.javawork.SmartLedger.mapper.CategoryMapper;
import com.javawork.SmartLedger.vo.BillPageResponse;
import com.javawork.SmartLedger.vo.BillResponse;

@Service
@RequiredArgsConstructor
public class BillService {

	private final BillMapper billMapper;

	private final CategoryMapper categoryMapper;

	@Transactional
	public BillResponse create(Long userId, BillRequest request) {
		Category category = validateCategory(userId, request.categoryId(), request.type());
		Bill bill = new Bill();
		bill.setUserId(userId);
		bill.setCategoryId(category.getId());
		bill.setType(request.type());
		bill.setAmount(normalizeAmount(request.amount()));
		bill.setBillTime(request.billTime());
		bill.setRemark(request.remark() == null ? "" : request.remark().trim());
		bill.setSource(request.source() == null ? 1 : request.source());
		this.billMapper.insert(bill);
		return toResponse(bill, category);
	}

	@Transactional
	public BillResponse update(Long userId, Long billId, BillRequest request) {
		Bill bill = requireOwned(userId, billId);
		Category category = validateCategory(userId, request.categoryId(), request.type());
		bill.setCategoryId(category.getId());
		bill.setType(request.type());
		bill.setAmount(normalizeAmount(request.amount()));
		bill.setBillTime(request.billTime());
		bill.setRemark(request.remark() == null ? "" : request.remark().trim());
		// 创建来源保持不变，编辑账单不覆盖 source
		bill.setUpdatedAt(LocalDateTime.now());
		this.billMapper.updateById(bill);
		return toResponse(bill, category);
	}

	@Transactional
	public void delete(Long userId, Long billId) {
		requireOwned(userId, billId);
		this.billMapper.deleteById(billId);
	}

	public BillResponse detail(Long userId, Long billId) {
		Bill bill = requireOwned(userId, billId);
		Category category = this.categoryMapper.selectById(bill.getCategoryId());
		return toResponse(bill, category);
	}

	public BillPageResponse page(Long userId, BillQuery query) {
		if (query.getType() != null && query.getType() != 1 && query.getType() != 2) {
			throw new BizException(ErrorCode.BAD_REQUEST, "收支类型只能为 1 或 2");
		}
		if (query.getStartDate() != null && query.getEndDate() != null
				&& query.getStartDate().isAfter(query.getEndDate())) {
			throw new BizException(ErrorCode.BAD_REQUEST, "开始日期不能晚于结束日期");
		}

		List<Long> matchedCategoryIds = StringUtils.hasText(query.getKeyword())
				? findMatchedCategoryIds(userId, query.getKeyword().trim())
				: List.of();
		LambdaQueryWrapper<Bill> wrapper = buildQueryWrapper(userId, query, matchedCategoryIds);
		wrapper.orderByDesc(Bill::getBillTime).orderByDesc(Bill::getId);

		Page<Bill> page = this.billMapper.selectPage(new Page<>(query.getPage(), query.getSize()), wrapper);
		List<Long> categoryIds = page.getRecords().stream().map(Bill::getCategoryId).distinct().toList();
		Map<Long, Category> categoryMap = categoryIds.isEmpty() ? Map.of()
				: this.categoryMapper.selectByIds(categoryIds)
					.stream()
					.collect(Collectors.toMap(Category::getId, Function.identity()));
		List<BillResponse> records = page.getRecords()
			.stream()
			.map((bill) -> toResponse(bill, categoryMap.get(bill.getCategoryId())))
			.toList();

		// 筛选条件覆盖全部匹配账单的收支合计，而不仅是当前页
		List<Bill> matchingBills = this.billMapper
			.selectList(buildQueryWrapper(userId, query, matchedCategoryIds).select(Bill::getType, Bill::getAmount));
		BigDecimal income = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
		BigDecimal expense = income;
		for (Bill bill : matchingBills) {
			if (bill.getType() == 2) {
				income = income.add(bill.getAmount());
			}
			else {
				expense = expense.add(bill.getAmount());
			}
		}
		return new BillPageResponse(records, page.getTotal(), page.getCurrent(), page.getSize(), normalizeAmount(income),
				normalizeAmount(expense));
	}

	private List<Long> findMatchedCategoryIds(Long userId, String keyword) {
		// 分类名匹配需要单独查询可见分类，避免把其他用户的分类暴露出来
		return this.categoryMapper.selectList(new LambdaQueryWrapper<Category>()
			.select(Category::getId)
			.like(Category::getName, keyword)
			.and((w) -> w.isNull(Category::getUserId).or().eq(Category::getUserId, userId)))
			.stream()
			.map(Category::getId)
			.toList();
	}

	private LambdaQueryWrapper<Bill> buildQueryWrapper(Long userId, BillQuery query, List<Long> matchedCategoryIds) {
		LambdaQueryWrapper<Bill> wrapper = new LambdaQueryWrapper<Bill>().eq(Bill::getUserId, userId);
		if (query.getType() != null) {
			wrapper.eq(Bill::getType, query.getType());
		}
		if (query.getCategoryId() != null) {
			wrapper.eq(Bill::getCategoryId, query.getCategoryId());
		}
		if (query.getStartDate() != null) {
			wrapper.ge(Bill::getBillTime, query.getStartDate());
		}
		if (query.getEndDate() != null) {
			wrapper.le(Bill::getBillTime, query.getEndDate());
		}
		if (StringUtils.hasText(query.getKeyword())) {
			String keyword = query.getKeyword().trim();
			wrapper.and((w) -> {
				w.like(Bill::getRemark, keyword);
				if (!matchedCategoryIds.isEmpty()) {
					w.or().in(Bill::getCategoryId, matchedCategoryIds);
				}
			});
		}
		return wrapper;
	}

	private Bill requireOwned(Long userId, Long billId) {
		Bill bill = this.billMapper.selectById(billId);
		if (bill == null || !bill.getUserId().equals(userId)) {
			throw new BizException(ErrorCode.NOT_FOUND, "账单不存在");
		}
		return bill;
	}

	private Category validateCategory(Long userId, Long categoryId, Integer type) {
		Category category = this.categoryMapper.selectById(categoryId);
		if (category == null || (category.getUserId() != null && !category.getUserId().equals(userId))) {
			throw new BizException(ErrorCode.BAD_REQUEST, "分类不存在或无权使用");
		}
		if (!category.getType().equals(type)) {
			throw new BizException(ErrorCode.BAD_REQUEST, "分类类型与账单收支类型不一致");
		}
		return category;
	}

	private BigDecimal normalizeAmount(BigDecimal amount) {
		return amount.setScale(2, RoundingMode.HALF_UP);
	}

	private BillResponse toResponse(Bill bill, Category category) {
		return new BillResponse(bill.getId(), bill.getCategoryId(), category == null ? "未分类" : category.getName(),
				category == null ? "📦" : category.getIcon(), category == null ? "#94a3b8" : category.getColor(),
				bill.getType(), normalizeAmount(bill.getAmount()), bill.getBillTime(), bill.getRemark(), bill.getSource());
	}

}
