package com.javawork.SmartLedger;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
class BackendApiIntegrationTest {

	@Autowired
	private WebApplicationContext context;

	private MockMvc mockMvc;

	private final LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));

	private final String currentMonth = this.today.toString().substring(0, 7);

	@BeforeEach
	void setUp() {
		this.mockMvc = MockMvcBuilders.webAppContextSetup(this.context)
			.apply(SecurityMockMvcConfigurers.springSecurity())
			.build();
	}

	@Test
	void healthAndUnauthorizedRequests() throws Exception {
		this.mockMvc.perform(get("/api/health"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value(0))
			.andExpect(jsonPath("$.data.status").value("UP"));

		this.mockMvc.perform(get("/api/bills"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value(401));

		this.mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer invalid-token"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value(401));

		this.mockMvc.perform(get("/api/ai/chat/history").param("sessionId", "any"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value(401));
	}

	@Test
	void fullLedgerFlowAndUserIsolation() throws Exception {
		String suffix = Long.toString(System.nanoTime(), 36);
		String aliceName = "alice_" + suffix;
		String bobName = "bob_" + suffix;

		// 注册、登录与当前用户
		String aliceToken = register(aliceName, "123456", "爱丽丝");
		this.mockMvc
			.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
				.content(registerBody(aliceName, "123456", "重复")))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value(409));

		this.mockMvc
			.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"username\":\"%s\",\"password\":\"wrong-password\"}".formatted(aliceName)))
			.andExpect(status().isUnauthorized());

		MvcResult loginResult = this.mockMvc
			.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"username\":\"%s\",\"password\":\"123456\"}".formatted(aliceName)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.user.username").value(aliceName))
			.andReturn();
		aliceToken = read(loginResult, "$.data.token");

		this.mockMvc.perform(get("/api/auth/me").header("Authorization", bearer(aliceToken)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.nickname").value("爱丽丝"));

		// AI 接口参数校验与空会话历史（不触发真实 LLM 请求）
		this.mockMvc
			.perform(post("/api/ai/chat").header("Authorization", bearer(aliceToken))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"sessionId\":\"empty-session\",\"message\":\"  \"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value(400));
		this.mockMvc
			.perform(get("/api/ai/chat/history").header("Authorization", bearer(aliceToken))
				.param("sessionId", "empty-session"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.length()").value(0));

		// 分类：系统预置 + 自定义分类权限
		MvcResult categoryResult = this.mockMvc.perform(get("/api/categories").header("Authorization", bearer(aliceToken)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.length()").value(12))
			.andReturn();
		long foodCategoryId = findCategoryId(categoryResult, "餐饮");
		long salaryCategoryId = findCategoryId(categoryResult, "工资");
		long otherCategoryId = findCategoryId(categoryResult, "其他");
		assertThat(foodCategoryId).isPositive();
		assertThat(salaryCategoryId).isPositive();
		assertThat(otherCategoryId).isPositive();

		// 初始分类归属于当前用户，支持编辑和删除
		this.mockMvc
			.perform(put("/api/categories/{id}", otherCategoryId).header("Authorization", bearer(aliceToken))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"杂项\",\"type\":1,\"icon\":\"📦\",\"color\":\"#94a3b8\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.name").value("杂项"))
			.andExpect(jsonPath("$.data.preset").value(true));
		this.mockMvc.perform(delete("/api/categories/{id}", otherCategoryId).header("Authorization", bearer(aliceToken)))
			.andExpect(status().isOk());

		MvcResult customCategory = this.mockMvc
			.perform(post("/api/categories").header("Authorization", bearer(aliceToken))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"宠物\",\"type\":1,\"icon\":\"🐱\",\"color\":\"#f43f5e\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.preset").value(false))
			.andReturn();
		long petCategoryId = ((Number) JsonPath.read(body(customCategory), "$.data.id")).longValue();
		this.mockMvc
			.perform(post("/api/categories").header("Authorization", bearer(aliceToken))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"宠物\",\"type\":1,\"icon\":\"🐱\",\"color\":\"#f43f5e\"}"))
			.andExpect(status().isConflict());

		// 账单：新增、校验、筛选、编辑、详情
		MvcResult createdExpense = this.mockMvc
			.perform(post("/api/bills").header("Authorization", bearer(aliceToken))
				.contentType(MediaType.APPLICATION_JSON)
				.content(billBody(foodCategoryId, 1, "36.5", "午饭", null)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.amount").value(36.50))
			.andExpect(jsonPath("$.data.source").value(1))
			.andExpect(jsonPath("$.data.categoryName").value("餐饮"))
			.andReturn();
		long expenseBillId = ((Number) JsonPath.read(body(createdExpense), "$.data.id")).longValue();

		this.mockMvc
			.perform(post("/api/bills").header("Authorization", bearer(aliceToken))
				.contentType(MediaType.APPLICATION_JSON)
				.content(billBody(salaryCategoryId, 2, "12000", "本月工资", 3)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.amount").value(12000.00))
			.andExpect(jsonPath("$.data.source").value(3));

		this.mockMvc
			.perform(post("/api/bills").header("Authorization", bearer(aliceToken))
				.contentType(MediaType.APPLICATION_JSON)
				.content(billBody(foodCategoryId, 1, "0", "非法金额", null)))
			.andExpect(status().isBadRequest());
		this.mockMvc
			.perform(post("/api/bills").header("Authorization", bearer(aliceToken))
				.contentType(MediaType.APPLICATION_JSON)
				.content(billBody(salaryCategoryId, 1, "10", "类型不匹配", null)))
			.andExpect(status().isBadRequest());

		this.mockMvc
			.perform(get("/api/bills").header("Authorization", bearer(aliceToken))
				.param("type", "1")
				.param("keyword", "午饭"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.total").value(1))
			.andExpect(jsonPath("$.data.income").value(0))
			.andExpect(jsonPath("$.data.expense").value(36.50))
			.andExpect(jsonPath("$.data.records[0].remark").value("午饭"));

		this.mockMvc
			.perform(get("/api/bills").header("Authorization", bearer(aliceToken))
				.param("startDate", this.today.toString())
				.param("endDate", this.today.toString())
				.param("page", "1")
				.param("size", "10"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.total").value(2))
			.andExpect(jsonPath("$.data.income").value(12000.00))
			.andExpect(jsonPath("$.data.expense").value(36.50));

		this.mockMvc
			.perform(put("/api/bills/{id}", expenseBillId).header("Authorization", bearer(aliceToken))
				.contentType(MediaType.APPLICATION_JSON)
				.content(billBody(foodCategoryId, 1, "40", "午饭和咖啡", 3)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.amount").value(40.00))
			.andExpect(jsonPath("$.data.source").value(1));

		this.mockMvc
			.perform(get("/api/bills").header("Authorization", bearer(aliceToken))
				.param("type", "1"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.total").value(1))
			.andExpect(jsonPath("$.data.income").value(0))
			.andExpect(jsonPath("$.data.expense").value(40.00));

		MvcResult categoriesAfterBills = this.mockMvc
			.perform(get("/api/categories").header("Authorization", bearer(aliceToken)))
			.andExpect(status().isOk())
			.andReturn();
		List<?> foodCounts = JsonPath.read(body(categoriesAfterBills),
				"$.data[?(@.id == " + foodCategoryId + ")].billCount");
		assertThat(foodCounts).hasSize(1);
		assertThat(((Number) foodCounts.get(0)).longValue()).isEqualTo(1L);

		this.mockMvc.perform(get("/api/bills/{id}", expenseBillId).header("Authorization", bearer(aliceToken)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.remark").value("午饭和咖啡"));

		// 统计
		this.mockMvc
			.perform(get("/api/stats/overview").header("Authorization", bearer(aliceToken))
				.param("month", this.currentMonth))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.income").value(12000.00))
			.andExpect(jsonPath("$.data.expense").value(40.00))
			.andExpect(jsonPath("$.data.balance").value(11960.00))
			.andExpect(jsonPath("$.data.count").value(2));

		this.mockMvc
			.perform(get("/api/stats/category").header("Authorization", bearer(aliceToken))
				.param("month", this.currentMonth)
				.param("type", "1"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data[0].categoryId").value(foodCategoryId))
			.andExpect(jsonPath("$.data[0].amount").value(40.00))
			.andExpect(jsonPath("$.data[0].percent").value(100.00));

		this.mockMvc
			.perform(get("/api/stats/trend").header("Authorization", bearer(aliceToken))
				.param("start", this.currentMonth)
				.param("end", this.currentMonth))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.length()").value(1))
			.andExpect(jsonPath("$.data[0].month").value(this.currentMonth))
			.andExpect(jsonPath("$.data[0].income").value(12000.00))
			.andExpect(jsonPath("$.data[0].expense").value(40.00));

		// 多用户数据隔离
		String bobToken = register(bobName, "123456", "鲍勃");
		this.mockMvc.perform(get("/api/bills").header("Authorization", bearer(bobToken)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.total").value(0));
		this.mockMvc.perform(get("/api/bills/{id}", expenseBillId).header("Authorization", bearer(bobToken)))
			.andExpect(status().isNotFound());
		this.mockMvc
			.perform(put("/api/categories/{id}", petCategoryId).header("Authorization", bearer(bobToken))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"被篡改\",\"type\":1,\"icon\":\"🐱\",\"color\":\"#f43f5e\"}"))
			.andExpect(status().isForbidden());
		this.mockMvc.perform(get("/api/categories").header("Authorization", bearer(bobToken)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.length()").value(12))
			.andExpect(jsonPath("$.data[?(@.name == '宠物')]").isEmpty());

		// 删除：有账单的分类不可删除；账单逻辑删除后分类可删除
		this.mockMvc
			.perform(delete("/api/categories/{id}", petCategoryId).header("Authorization", bearer(aliceToken)))
			.andExpect(status().isOk());
		this.mockMvc
			.perform(delete("/api/categories/{id}", foodCategoryId).header("Authorization", bearer(aliceToken)))
			.andExpect(status().isConflict());

		this.mockMvc
			.perform(delete("/api/bills/{id}", expenseBillId).header("Authorization", bearer(aliceToken)))
			.andExpect(status().isOk());
		this.mockMvc
			.perform(delete("/api/categories/{id}", foodCategoryId).header("Authorization", bearer(aliceToken)))
			.andExpect(status().isOk());
		this.mockMvc.perform(get("/api/bills/{id}", expenseBillId).header("Authorization", bearer(aliceToken)))
			.andExpect(status().isNotFound());
		this.mockMvc.perform(get("/api/bills").header("Authorization", bearer(aliceToken)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.total").value(1));
	}

	private String register(String username, String password, String nickname) throws Exception {
		MvcResult result = this.mockMvc
			.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
				.content(registerBody(username, password, nickname)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.code").value(0))
			.andExpect(jsonPath("$.data.tokenType").value("Bearer"))
			.andReturn();
		return read(result, "$.data.token");
	}

	private String registerBody(String username, String password, String nickname) {
		return "{\"username\":\"%s\",\"password\":\"%s\",\"nickname\":\"%s\"}".formatted(username, password, nickname);
	}

	private String billBody(long categoryId, int type, String amount, String remark, Integer source) {
		String sourcePart = source == null ? "" : ",\"source\":" + source;
		return "{\"categoryId\":%d,\"type\":%d,\"amount\":%s,\"billTime\":\"%s\",\"remark\":\"%s\"%s}".formatted(
				categoryId, type, amount, this.today, remark, sourcePart);
	}

	private long findCategoryId(MvcResult result, String name) throws Exception {
		List<?> ids = JsonPath.read(body(result), "$.data[?(@.name == '" + name + "')].id");
		assertThat(ids).isNotEmpty();
		return ((Number) ids.get(0)).longValue();
	}

	private String body(MvcResult result) throws Exception {
		MockHttpServletResponse response = result.getResponse();
		return response.getContentAsString(StandardCharsets.UTF_8);
	}

	private String read(MvcResult result, String path) throws Exception {
		return JsonPath.read(body(result), path);
	}

	private String bearer(String token) {
		return "Bearer " + token;
	}

}
