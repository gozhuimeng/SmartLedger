package com.javawork.SmartLedger.ai.tool;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import com.javawork.SmartLedger.entity.Category;
import com.javawork.SmartLedger.mapper.CategoryMapper;
import com.javawork.SmartLedger.service.BillService;
import com.javawork.SmartLedger.service.CategoryService;
import com.javawork.SmartLedger.service.StatsService;
import com.javawork.SmartLedger.vo.AiProgressEvent;
import com.javawork.SmartLedger.vo.BillDraftResponse;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class LedgerToolsTest {

	@Autowired
	private StatsService statsService;

	@Autowired
	private BillService billService;

	@Autowired
	private CategoryMapper categoryMapper;

	@Autowired
	private CategoryService categoryService;

	@Autowired
	private ObjectMapper objectMapper;

	@Test
	void createAndUpdateBillDraft() {
		this.categoryService.provisionPresetCategories(999L);
		Category food = preset("餐饮", 1);
		Category transport = preset("交通", 1);
		Category salary = preset("工资", 2);
		List<AiProgressEvent> progressEvents = new ArrayList<>();
		LedgerTools tools = new LedgerTools(999L, this.statsService, this.billService, this.categoryMapper,
				this.objectMapper, List.<BillDraftResponse>of(), progressEvents::add);

		// 没有草稿时不能修改
		assertThat(tools.updateBillDraft(null, null, new BigDecimal("30"), null, null))
			.contains("\"success\":false");
		assertThat(tools.getPendingBill()).isNull();

		// 创建草稿
		assertThat(tools.createBillDraft(food.getId(), 1, new BigDecimal("28.00"), "2026-12-21", "午饭"))
			.contains("\"success\":true");
		assertThat(tools.getPendingBill()).isNotNull();
		assertThat(tools.getPendingBill().categoryId()).isEqualTo(food.getId());
		assertThat(tools.getPendingBill().amount()).isEqualByComparingTo("28.00");
		assertThat(tools.getPendingBill().billTime()).isEqualTo(LocalDate.of(2026, 12, 21));

		// 只修改金额、分类、备注，日期保持不变
		assertThat(tools.updateBillDraft(transport.getId(), null, new BigDecimal("30"), null, "通勤打车"))
			.contains("\"success\":true");
		assertThat(tools.getPendingBill().categoryId()).isEqualTo(transport.getId());
		assertThat(tools.getPendingBill().type()).isEqualTo(1);
		assertThat(tools.getPendingBill().amount()).isEqualByComparingTo("30.00");
		assertThat(tools.getPendingBill().billTime()).isEqualTo(LocalDate.of(2026, 12, 21));
		assertThat(tools.getPendingBill().remark()).isEqualTo("通勤打车");

		// 分类变为收入分类时，未显式传 type 自动跟随分类类型
		assertThat(tools.updateBillDraft(salary.getId(), null, null, null, null)).contains("\"success\":true");
		assertThat(tools.getPendingBill().categoryId()).isEqualTo(salary.getId());
		assertThat(tools.getPendingBill().type()).isEqualTo(2);
		assertThat(tools.getPendingBill().amount()).isEqualByComparingTo("30.00");

		// 类型与分类不一致时拒绝修改，原草稿保持不变
		assertThat(tools.updateBillDraft(null, 1, new BigDecimal("50"), null, null))
			.contains("\"success\":false");
		assertThat(tools.getPendingBill().type()).isEqualTo(2);
		assertThat(tools.getPendingBill().amount()).isEqualByComparingTo("30.00");

		// 空字符串可以清空备注
		assertThat(tools.updateBillDraft(null, null, null, "2026-12-20", "")).contains("\"success\":true");
		assertThat(tools.getPendingBill().remark()).isEmpty();
		assertThat(tools.getPendingBill().billTime()).isEqualTo(LocalDate.of(2026, 12, 20));

		// 模型工具输出不含图标、颜色等仅用于前端展示的字段
		assertThat(tools.listCategories()).doesNotContain("icon").doesNotContain("color").doesNotContain("preset");

		// 用户确认后保存为真实账单，草稿清空，且不能重复保存
		assertThat(tools.confirmBillDraft(null, null)).contains("\"success\":true");
		assertThat(tools.getPendingBill()).isNull();
		assertThat(tools.getSavedBill()).isNotNull();
		assertThat(tools.getSavedBill().categoryName()).isEqualTo("工资");
		assertThat(tools.getSavedBill().type()).isEqualTo(2);
		assertThat(tools.getSavedBill().amount()).isEqualByComparingTo("30.00");
		assertThat(tools.getSavedBill().source()).isEqualTo(2);
		assertThat(tools.getSavedBill().remark()).isEmpty();
		assertThat(tools.confirmBillDraft(null, null)).contains("\"success\":false");
		assertThat(progressEvents).extracting(AiProgressEvent::message)
			.contains("正在记录账单草稿…", "正在修改账单草稿…", "正在保存账单…");
	}

	@Test
	void multipleBillDraftsCanBeConfirmedTogetherOrSelectively() {
		this.categoryService.provisionPresetCategories(998L);
		Category food = this.categoryMapper.selectOne(new LambdaQueryWrapper<Category>()
			.eq(Category::getUserId, 998L)
			.eq(Category::getName, "餐饮")
			.eq(Category::getType, 1));
		Category transport = this.categoryMapper.selectOne(new LambdaQueryWrapper<Category>()
			.eq(Category::getUserId, 998L)
			.eq(Category::getName, "交通")
			.eq(Category::getType, 1));
		LedgerTools tools = new LedgerTools(998L, this.statsService, this.billService, this.categoryMapper,
				this.objectMapper, List.<BillDraftResponse>of(), null);
		List<Integer> draftEvents = new ArrayList<>();
		tools.setDraftChangeListener(() -> draftEvents.add(tools.getPendingBills().size()));

		assertThat(tools.createBillDraft(food.getId(), 1, new BigDecimal("12.50"), "2026-12-22", "早餐"))
			.contains("\"success\":true");
		assertThat(tools.createBillDraft(transport.getId(), 1, new BigDecimal("8.00"), "2026-12-22", "地铁"))
			.contains("\"success\":true");
		assertThat(tools.getPendingBills()).hasSize(2);
		assertThat(tools.createBillDraft(food.getId(), 1, new BigDecimal("12.50"), "2026-12-22", "早餐"))
			.contains("\"success\":true");
		assertThat(tools.getPendingBills()).hasSize(2);

		// 只确认其中一笔，另一笔保持待确认
		assertThat(tools.confirmBillDraft(transport.getId(), null)).contains("\"success\":true");
		assertThat(tools.getPendingBills()).hasSize(1);
		assertThat(tools.getPendingBills().get(0).categoryId()).isEqualTo(food.getId());
		assertThat(tools.getSavedBills()).hasSize(1);
		assertThat(tools.getSavedBills().get(0).categoryName()).isEqualTo("交通");

		// 不传筛选条件时一次性保存剩余全部草稿
		assertThat(tools.confirmBillDraft(null, null)).contains("\"success\":true");
		assertThat(tools.getPendingBills()).isEmpty();
		assertThat(tools.getSavedBills()).hasSize(2);
		assertThat(draftEvents).containsExactly(1, 2, 1, 0);
	}

	private Category preset(String name, int type) {
		Category category = this.categoryMapper
			.selectOne(new LambdaQueryWrapper<Category>().eq(Category::getUserId, 999L)
				.eq(Category::getName, name)
				.eq(Category::getType, type));
		assertThat(category).isNotNull();
		return category;
	}

}
