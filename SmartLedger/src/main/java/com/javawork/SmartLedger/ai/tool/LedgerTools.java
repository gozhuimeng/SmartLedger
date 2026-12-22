package com.javawork.SmartLedger.ai.tool;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import tools.jackson.databind.ObjectMapper;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.util.StringUtils;

import com.javawork.SmartLedger.common.BizException;
import com.javawork.SmartLedger.dto.BillQuery;
import com.javawork.SmartLedger.dto.BillRequest;
import com.javawork.SmartLedger.entity.Category;
import com.javawork.SmartLedger.mapper.CategoryMapper;
import com.javawork.SmartLedger.service.BillService;
import com.javawork.SmartLedger.service.StatsService;
import com.javawork.SmartLedger.vo.BillDraftResponse;
import com.javawork.SmartLedger.vo.BillPageResponse;
import com.javawork.SmartLedger.vo.BillResponse;
import com.javawork.SmartLedger.vo.AiProgressEvent;
import com.javawork.SmartLedger.vo.CategoryStatItem;
import com.javawork.SmartLedger.vo.StatsOverview;

/**
 * 每次 AI 请求创建一个实例，userId 由后端登录态注入，模型无法通过参数访问其他用户数据。
 */
public class LedgerTools {

	private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

	private static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999.99");

	private final Long userId;

	private final StatsService statsService;

	private final BillService billService;

	private final CategoryMapper categoryMapper;

	private final ObjectMapper objectMapper;

	private final Consumer<AiProgressEvent> progressListener;

	private final List<BillDraftResponse> pendingBills = new ArrayList<>();

	private final List<BillResponse> savedBills = new ArrayList<>();

	private Runnable draftChangeListener;

	public LedgerTools(Long userId, StatsService statsService, BillService billService,
			CategoryMapper categoryMapper, ObjectMapper objectMapper, BillDraftResponse initialDraft) {
		this(userId, statsService, billService, categoryMapper, objectMapper,
				initialDraft == null ? List.of() : List.of(initialDraft), null);
	}

	public LedgerTools(Long userId, StatsService statsService, BillService billService,
			CategoryMapper categoryMapper, ObjectMapper objectMapper, List<BillDraftResponse> initialDrafts,
			Consumer<AiProgressEvent> progressListener) {
		this.userId = userId;
		this.statsService = statsService;
		this.billService = billService;
		this.categoryMapper = categoryMapper;
		this.objectMapper = objectMapper;
		this.progressListener = progressListener;
		if (initialDrafts != null) {
			for (BillDraftResponse draft : initialDrafts) {
				if (validDraft(draft) && this.pendingBills.stream().noneMatch((existing) -> sameDraft(existing, draft))) {
					this.pendingBills.add(draft);
				}
			}
		}
	}

	public void setDraftChangeListener(Runnable listener) {
		this.draftChangeListener = listener;
	}

	private void notifyDraftChanged() {
		if (this.draftChangeListener == null) {
			return;
		}
		try {
			this.draftChangeListener.run();
		}
		catch (RuntimeException ignored) {
			// 前端同步失败不能影响工具调用结果
		}
	}

	private boolean validDraft(BillDraftResponse draft) {
		return draft != null && draft.categoryId() != null && draft.type() != null && draft.amount() != null
				&& draft.billTime() != null;
	}

	private boolean sameDraft(BillDraftResponse a, BillDraftResponse b) {
		return java.util.Objects.equals(a.categoryId(), b.categoryId())
				&& java.util.Objects.equals(a.type(), b.type())
				&& a.amount().compareTo(b.amount()) == 0
				&& java.util.Objects.equals(a.billTime(), b.billTime())
				&& java.util.Objects.equals(a.remark() == null ? "" : a.remark(), b.remark() == null ? "" : b.remark());
	}

	private void reportProgress(String message) {
		if (this.progressListener == null) {
			return;
		}
		try {
			this.progressListener.accept(new AiProgressEvent("tool", message));
		}
		catch (RuntimeException ignored) {
			// 进度推送失败不能影响正常工具调用
		}
	}

	public BillDraftResponse getPendingBill() {
		return this.pendingBills.isEmpty() ? null : this.pendingBills.get(this.pendingBills.size() - 1);
	}

	public List<BillDraftResponse> getPendingBills() {
		return List.copyOf(this.pendingBills);
	}

	public BillResponse getSavedBill() {
		return this.savedBills.isEmpty() ? null : this.savedBills.get(this.savedBills.size() - 1);
	}

	public List<BillResponse> getSavedBills() {
		return List.copyOf(this.savedBills);
	}

	@Tool(name = "listCategories",
			description = "查询当前用户可用的收支分类列表（包含系统预置分类和用户自定义分类），只返回 id、name、type（1=支出，2=收入）。")
	public String listCategories() {
		reportProgress("正在查询分类信息…");
		List<Category> categories = this.categoryMapper.selectList(new LambdaQueryWrapper<Category>()
			.eq(Category::getUserId, this.userId)
			.orderByAsc(Category::getType)
			.orderByAsc(Category::getSort)
			.orderByAsc(Category::getId));
		List<Map<String, Object>> result = categories.stream()
			.map((c) -> Map.<String, Object>of("id", c.getId(), "name", c.getName(), "type", c.getType()))
			.toList();
		return toJson(Map.of("categories", result));
	}

	@Tool(name = "getMonthlySummary",
			description = "查询当前用户指定月份的收入、支出、结余和记账笔数。month 格式 yyyy-MM，不传时默认当前月。")
	public String getMonthlySummary(
			@ToolParam(description = "月份，格式 yyyy-MM，例如 2026-12；不传默认当前月", required = false) String month) {
		reportProgress("正在查询月度收支…");
		try {
			StatsOverview overview = this.statsService.overview(this.userId, month);
			String targetMonth = StringUtils.hasText(month) ? month.trim() : YearMonth.now(ZONE).toString();
			return toJson(Map.of("month", targetMonth, "income", overview.income(), "expense", overview.expense(),
					"balance", overview.balance(), "count", overview.count()));
		}
		catch (RuntimeException ex) {
			return error(ex);
		}
	}

	@Tool(name = "getCategoryStats",
			description = "查询当前用户指定月份的分类收支占比。month 格式 yyyy-MM；type 为 1=支出、2=收入，不传默认支出。")
	public String getCategoryStats(
			@ToolParam(description = "月份，格式 yyyy-MM，例如 2026-12；不传默认当前月", required = false) String month,
			@ToolParam(description = "收支类型：1=支出，2=收入；不传默认 1", required = false) Integer type) {
		reportProgress("正在统计分类消费…");
		try {
			List<CategoryStatItem> items = this.statsService.categoryStats(this.userId, month, type);
			String targetMonth = StringUtils.hasText(month) ? month.trim() : YearMonth.now(ZONE).toString();
			int targetType = type == null ? 1 : type;
			List<Map<String, Object>> modelItems = items.stream()
				.map((item) -> Map.<String, Object>of("categoryId", item.categoryId(), "name", item.name(), "amount",
						item.amount(), "percent", item.percent()))
				.toList();
			return toJson(Map.of("month", targetMonth, "type", targetType, "items", modelItems));
		}
		catch (RuntimeException ex) {
			return error(ex);
		}
	}

	@Tool(name = "queryBills",
			description = "分页查询当前用户的账单明细，可按日期范围、收支类型、分类或备注关键字筛选。limit 默认 5，最大 20。")
	public String queryBills(
			@ToolParam(description = "开始日期 yyyy-MM-dd，可为空", required = false) String startDate,
			@ToolParam(description = "结束日期 yyyy-MM-dd，可为空", required = false) String endDate,
			@ToolParam(description = "收支类型：1=支出，2=收入，可为空", required = false) Integer type,
			@ToolParam(description = "分类 id，可为空", required = false) Long categoryId,
			@ToolParam(description = "备注或分类关键字，可为空", required = false) String keyword,
			@ToolParam(description = "最多返回条数，默认 5，最大 20", required = false) Integer limit) {
		reportProgress("正在查询账单明细…");
		try {
			BillQuery query = new BillQuery();
			query.setType(type);
			query.setCategoryId(categoryId);
			query.setStartDate(parseDate(startDate, "开始日期"));
			query.setEndDate(parseDate(endDate, "结束日期"));
			query.setKeyword(keyword);
			int size = limit == null ? 5 : Math.max(1, Math.min(20, limit));
			query.setPage(1);
			query.setSize(size);
			BillPageResponse result = this.billService.page(this.userId, query);
			List<Map<String, Object>> records = result.records()
				.stream()
				.map((bill) -> Map.<String, Object>of("id", bill.id(), "categoryId", bill.categoryId(), "categoryName",
						bill.categoryName(), "type", bill.type(), "amount", bill.amount(), "billTime",
						bill.billTime().toString(), "remark", bill.remark() == null ? "" : bill.remark()))
				.toList();
			return toJson(Map.of("total", result.total(), "records", records));
		}
		catch (RuntimeException ex) {
			return error(ex);
		}
	}

	@Tool(name = "createBillDraft",
			description = "根据用户的自然语言记账意图生成一笔待确认账单草稿。只生成草稿，不写入数据库。用户一次描述多笔账单时，可多次调用本工具同时生成多笔草稿，不要只生成一笔后让用户先确认再生成下一笔。用户表达记账/收入/支出意图时必须调用本工具，然后提示用户确认后再由用户确认入账。已有草稿需要修改时，请使用 updateBillDraft。")
	public String createBillDraft(
			@ToolParam(description = "分类 id，可从 listCategories 的返回中选取", required = true) Long categoryId,
			@ToolParam(description = "收支类型：1=支出，2=收入", required = true) Integer type,
			@ToolParam(description = "金额，大于 0，最多两位小数", required = true) BigDecimal amount,
			@ToolParam(description = "账单日期 yyyy-MM-dd，不传默认今天", required = false) String billTime,
			@ToolParam(description = "备注，可为空", required = false) String remark) {
		reportProgress("正在记录账单草稿…");
		try {
			if (categoryId == null) {
				return error("请选择分类");
			}
			if (type == null || (type != 1 && type != 2)) {
				return error("收支类型只能为 1 或 2");
			}
			if (amount == null || amount.compareTo(new BigDecimal("0.01")) < 0) {
				return error("金额必须大于 0");
			}
			if (amount.stripTrailingZeros().scale() > 2) {
				return error("金额最多保留两位小数");
			}
			if (amount.compareTo(MAX_AMOUNT) > 0) {
				return error("金额超出允许范围");
			}
			LocalDate date = StringUtils.hasText(billTime) ? LocalDate.parse(billTime.trim())
					: LocalDate.now(ZONE);
			String normalizedRemark = remark == null ? "" : remark.trim();
			if (normalizedRemark.length() > 200) {
				return error("备注最多 200 个字符");
			}

			Category category = this.categoryMapper.selectById(categoryId);
			if (category == null || category.getUserId() == null || !category.getUserId().equals(this.userId)) {
				return error("分类不存在或无权使用");
			}
			if (!category.getType().equals(type)) {
				return error("分类类型与收支类型不一致");
			}

			BillDraftResponse draft = new BillDraftResponse(category.getId(), category.getName(), type,
					amount.setScale(2, RoundingMode.HALF_UP), date, normalizedRemark, 2);
			if (this.pendingBills.stream().noneMatch((existing) -> sameDraft(existing, draft))) {
				this.pendingBills.add(draft);
				notifyDraftChanged();
			}
			return toJson(Map.of("success", true, "draft", draftForModel(draft), "pendingCount",
					this.pendingBills.size()));
		}
		catch (DateTimeParseException ex) {
			return error("日期格式应为 yyyy-MM-dd");
		}
		catch (RuntimeException ex) {
			return error(ex);
		}
	}

	@Tool(name = "updateBillDraft",
			description = "修改最近一笔待确认账单草稿的指定字段，未传入的字段保持不变。仅修改草稿，不写入数据库。已有草稿时用户要求改金额、分类、日期、备注或收支类型，必须调用本工具。")
	public String updateBillDraft(
			@ToolParam(description = "新的分类 id；不传则保持当前分类不变", required = false) Long categoryId,
			@ToolParam(description = "新的收支类型：1=支出，2=收入；不传则保持不变，若仅修改分类会自动匹配分类类型",
					required = false) Integer type,
			@ToolParam(description = "新的金额，大于 0，最多两位小数；不传则保持不变", required = false) BigDecimal amount,
			@ToolParam(description = "新的账单日期 yyyy-MM-dd；不传则保持不变", required = false) String billTime,
			@ToolParam(description = "新的备注；不传则保持不变，可传空字符串清空备注", required = false) String remark) {
		reportProgress("正在修改账单草稿…");
		BillDraftResponse current = getPendingBill();
		if (current == null) {
			return error("当前没有待确认的账单草稿，请先调用 createBillDraft 生成草稿");
		}
		try {
			Long nextCategoryId = categoryId != null ? categoryId : current.categoryId();
			Category category = this.categoryMapper.selectById(nextCategoryId);
			if (category == null || category.getUserId() == null || !category.getUserId().equals(this.userId)) {
				return error("分类不存在或无权使用");
			}

			Integer nextType;
			if (type != null) {
				if (type != 1 && type != 2) {
					return error("收支类型只能为 1 或 2");
				}
				if (categoryId == null && !category.getType().equals(type)) {
					return error("修改收支类型时请同时指定对应分类");
				}
				if (!category.getType().equals(type)) {
					return error("分类类型与收支类型不一致");
				}
				nextType = type;
			}
			else if (categoryId != null) {
				nextType = category.getType();
			}
			else {
				nextType = current.type();
			}

			BigDecimal nextAmount = amount != null ? amount : current.amount();
			if (nextAmount.compareTo(new BigDecimal("0.01")) < 0) {
				return error("金额必须大于 0");
			}
			if (nextAmount.stripTrailingZeros().scale() > 2) {
				return error("金额最多保留两位小数");
			}
			if (nextAmount.compareTo(MAX_AMOUNT) > 0) {
				return error("金额超出允许范围");
			}

			LocalDate nextDate = StringUtils.hasText(billTime) ? LocalDate.parse(billTime.trim()) : current.billTime();
			String nextRemark = remark == null ? current.remark() : remark.trim();
			if (nextRemark == null) {
				nextRemark = "";
			}
			if (nextRemark.length() > 200) {
				return error("备注最多 200 个字符");
			}

			BillDraftResponse updated = new BillDraftResponse(category.getId(), category.getName(), nextType,
					nextAmount.setScale(2, RoundingMode.HALF_UP), nextDate, nextRemark, 2);
			this.pendingBills.set(this.pendingBills.size() - 1, updated);
			notifyDraftChanged();
			return toJson(Map.of("success", true, "draft", draftForModel(updated), "pendingCount",
					this.pendingBills.size()));
		}
		catch (DateTimeParseException ex) {
			return error("日期格式应为 yyyy-MM-dd");
		}
		catch (RuntimeException ex) {
			return error(ex);
		}
	}

	@Tool(name = "confirmBillDraft",
			description = "将待确认账单草稿保存为真实账单并写入数据库。用户明确确认草稿（如“确认”“没问题”“就按这个记”）后才能调用。不传 categoryId 和 amount 时保存全部待确认草稿；传入时只保存匹配的草稿。保存成功后移除已保存的草稿。没有草稿或用户未确认时不得调用。")
	public String confirmBillDraft(
			@ToolParam(description = "只确认该分类 id 的草稿；不传表示不限制分类", required = false) Long categoryId,
			@ToolParam(description = "只确认该金额的草稿；不传表示不限制金额", required = false) BigDecimal amount) {
		reportProgress("正在保存账单…");
		if (this.pendingBills.isEmpty()) {
			return error("当前没有待确认的账单草稿");
		}
		List<BillDraftResponse> targets = this.pendingBills.stream()
			.filter((draft) -> (categoryId == null || categoryId.equals(draft.categoryId()))
					&& (amount == null || amount.compareTo(draft.amount()) == 0))
			.sorted(Comparator.comparing(BillDraftResponse::billTime))
			.toList();
		if (targets.isEmpty()) {
			return error("没有匹配的待确认账单草稿");
		}
		try {
			List<Map<String, Object>> savedForModel = new ArrayList<>();
			for (BillDraftResponse draft : targets) {
				BillRequest request = new BillRequest(draft.categoryId(), draft.type(), draft.amount(), draft.billTime(),
						draft.remark(), 2);
				BillResponse saved = this.billService.create(this.userId, request);
				this.savedBills.add(saved);
				this.pendingBills.removeIf((existing) -> sameDraft(existing, draft));
				savedForModel.add(billForModel(saved));
			}
			notifyDraftChanged();
			return toJson(Map.of("success", true, "message", "草稿已保存为账单", "bills", savedForModel, "bill",
					savedForModel.get(0), "pendingCount", this.pendingBills.size()));
		}
		catch (RuntimeException ex) {
			return error(ex);
		}
	}

	private Map<String, Object> draftForModel(BillDraftResponse draft) {
		return Map.<String, Object>of("categoryId", draft.categoryId(), "categoryName", draft.categoryName(), "type",
				draft.type(), "amount", draft.amount(), "billTime", draft.billTime().toString(), "remark",
				draft.remark() == null ? "" : draft.remark());
	}

	private Map<String, Object> billForModel(BillResponse bill) {
		return Map.<String, Object>of("id", bill.id(), "categoryId", bill.categoryId(), "categoryName",
				bill.categoryName(), "type", bill.type(), "amount", bill.amount(), "billTime",
				bill.billTime().toString(), "remark", bill.remark() == null ? "" : bill.remark());
	}

	private LocalDate parseDate(String value, String label) {
		if (!StringUtils.hasText(value)) {
			return null;
		}
		try {
			return LocalDate.parse(value.trim());
		}
		catch (DateTimeParseException ex) {
			throw new BizException(com.javawork.SmartLedger.common.ErrorCode.BAD_REQUEST,
					label + "格式应为 yyyy-MM-dd");
		}
	}

	private String error(RuntimeException ex) {
		String message = ex instanceof BizException || ex instanceof DateTimeParseException ? ex.getMessage()
				: "工具调用失败";
		return toJson(Map.of("success", false, "error", message == null ? "请求参数错误" : message));
	}

	private String error(String message) {
		return toJson(Map.of("success", false, "error", message));
	}

	private String toJson(Object value) {
		return this.objectMapper.writeValueAsString(value);
	}

}
