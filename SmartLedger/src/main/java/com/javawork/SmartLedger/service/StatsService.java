package com.javawork.SmartLedger.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.javawork.SmartLedger.common.BizException;
import com.javawork.SmartLedger.common.ErrorCode;
import com.javawork.SmartLedger.entity.Bill;
import com.javawork.SmartLedger.entity.Category;
import com.javawork.SmartLedger.mapper.BillMapper;
import com.javawork.SmartLedger.mapper.CategoryMapper;
import com.javawork.SmartLedger.vo.CategoryStatItem;
import com.javawork.SmartLedger.vo.StatsOverview;
import com.javawork.SmartLedger.vo.TrendItem;

@Service
@RequiredArgsConstructor
public class StatsService {

	private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private final BillMapper billMapper;

	private final CategoryMapper categoryMapper;

	public StatsOverview overview(Long userId, String month) {
		YearMonth target = parseMonth(month, YearMonth.now(ZONE));
		List<Bill> bills = listMonth(userId, target);
		BigDecimal income = zero();
		BigDecimal expense = zero();
		for (Bill bill : bills) {
			if (bill.getType() == 2) {
				income = income.add(bill.getAmount());
			}
			else {
				expense = expense.add(bill.getAmount());
			}
		}
		return new StatsOverview(normalize(income), normalize(expense), normalize(income.subtract(expense)),
				bills.size());
	}

	public List<CategoryStatItem> categoryStats(Long userId, String month, Integer type) {
		int targetType = type == null ? 1 : type;
		if (targetType != 1 && targetType != 2) {
			throw new BizException(ErrorCode.BAD_REQUEST, "收支类型只能为 1 或 2");
		}
		YearMonth target = parseMonth(month, YearMonth.now(ZONE));
		Map<Long, BigDecimal> totals = new HashMap<>();
		BigDecimal total = zero();
		for (Bill bill : listMonth(userId, target)) {
			if (bill.getType() != targetType) {
				continue;
			}
			totals.merge(bill.getCategoryId(), bill.getAmount(), BigDecimal::add);
			total = total.add(bill.getAmount());
		}
		if (total.signum() == 0 || totals.isEmpty()) {
			return List.of();
		}

		Map<Long, Category> categories = this.categoryMapper
			.selectByIds(totals.keySet())
			.stream()
			.collect(Collectors.toMap(Category::getId, Function.identity()));
		BigDecimal denominator = total;
		return totals.entrySet()
			.stream()
			.sorted(Map.Entry.<Long, BigDecimal>comparingByValue().reversed())
			.map((entry) -> {
				Category category = categories.get(entry.getKey());
				BigDecimal amount = normalize(entry.getValue());
				BigDecimal percent = entry.getValue()
					.multiply(HUNDRED)
					.divide(denominator, 2, RoundingMode.HALF_UP);
				return new CategoryStatItem(entry.getKey(), category == null ? "未分类" : category.getName(),
						category == null ? "📦" : category.getIcon(),
						category == null ? "#94a3b8" : category.getColor(), amount, percent);
			})
			.toList();
	}

	public List<TrendItem> trend(Long userId, String startMonth, String endMonth) {
		YearMonth now = YearMonth.now(ZONE);
		YearMonth start = parseMonth(startMonth, now.minusMonths(5));
		YearMonth end = parseMonth(endMonth, now);
		if (start.isAfter(end)) {
			throw new BizException(ErrorCode.BAD_REQUEST, "开始月份不能晚于结束月份");
		}
		if (ChronoUnit.MONTHS.between(start, end) > 23) {
			throw new BizException(ErrorCode.BAD_REQUEST, "趋势查询时间跨度不能超过 24 个月");
		}

		LocalDate from = start.atDay(1);
		LocalDate to = end.atEndOfMonth();
		List<Bill> bills = this.billMapper.selectList(new LambdaQueryWrapper<Bill>()
			.eq(Bill::getUserId, userId)
			.ge(Bill::getBillTime, from)
			.le(Bill::getBillTime, to));

		Map<YearMonth, BigDecimal[]> grouped = new LinkedHashMap<>();
		for (YearMonth cursor = start; !cursor.isAfter(end); cursor = cursor.plusMonths(1)) {
			grouped.put(cursor, new BigDecimal[] { zero(), zero() });
		}
		for (Bill bill : bills) {
			YearMonth month = YearMonth.from(bill.getBillTime());
			BigDecimal[] sums = grouped.get(month);
			if (sums == null) {
				continue;
			}
			int index = bill.getType() == 2 ? 0 : 1;
			sums[index] = sums[index].add(bill.getAmount());
		}

		List<TrendItem> result = new ArrayList<>();
		grouped.forEach((month, sums) -> result
			.add(new TrendItem(month.toString(), normalize(sums[0]), normalize(sums[1]))));
		return result;
	}

	private List<Bill> listMonth(Long userId, YearMonth month) {
		return this.billMapper.selectList(new LambdaQueryWrapper<Bill>().eq(Bill::getUserId, userId)
			.ge(Bill::getBillTime, month.atDay(1))
			.le(Bill::getBillTime, month.atEndOfMonth()));
	}

	private YearMonth parseMonth(String value, YearMonth defaultValue) {
		if (!StringUtils.hasText(value)) {
			return defaultValue;
		}
		try {
			return YearMonth.parse(value.trim());
		}
		catch (DateTimeParseException ex) {
			throw new BizException(ErrorCode.BAD_REQUEST, "月份格式应为 YYYY-MM");
		}
	}

	private BigDecimal zero() {
		return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
	}

	private BigDecimal normalize(BigDecimal value) {
		return value.setScale(2, RoundingMode.HALF_UP);
	}

}
