package com.javawork.SmartLedger.service;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;

import com.javawork.SmartLedger.config.AiContextProperties;
import com.javawork.SmartLedger.entity.AiChatMessage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AiContextServiceTest {

	private AiContextService service(AiContextProperties properties) {
		ChatClient.Builder builder = mock(ChatClient.Builder.class);
		when(builder.build()).thenReturn(mock(ChatClient.class));
		return new AiContextService(null, null, builder, properties, null);
	}

	@Test
	void promptMessagesKeepRolesAndDoNotConcatenateConversation() {
		AiContextService service = service(new AiContextProperties(40, 16000, 8, 1200));
		List<AiChatMessage> history = List.of(message(1L, "user", "u1"), message(2L, "assistant", "a1"),
				message(3L, "user", "u2"), message(4L, "assistant", "a2"));

		List<Message> prompt = service.buildPromptMessages("SYSTEM", history, "current");

		assertThat(prompt).hasSize(6);
		assertThat(prompt.get(0)).isInstanceOf(SystemMessage.class);
		assertThat(prompt.get(0).getText()).isEqualTo("SYSTEM");
		assertThat(prompt.get(1)).isInstanceOf(UserMessage.class);
		assertThat(prompt.get(1).getText()).isEqualTo("u1");
		assertThat(prompt.get(2)).isInstanceOf(AssistantMessage.class);
		assertThat(prompt.get(2).getText()).isEqualTo("a1");
		assertThat(prompt.get(3)).isInstanceOf(UserMessage.class);
		assertThat(prompt.get(4)).isInstanceOf(AssistantMessage.class);
		assertThat(prompt.get(5)).isInstanceOf(UserMessage.class);
		assertThat(prompt.get(5).getText()).isEqualTo("current");
	}

	@Test
	void compactionMessagesReuseSystemPromptAndAppendOneUserInstruction() {
		AiContextService service = service(new AiContextProperties(40, 16000, 8, 1200));
		List<AiChatMessage> history = List.of(message(1L, "user", "u1"), message(2L, "assistant", "a1"));

		List<Message> compaction = service.buildCompactionMessages("SYSTEM", history);

		assertThat(compaction).hasSize(4);
		assertThat(compaction.get(0)).isInstanceOf(SystemMessage.class);
		assertThat(compaction.get(0).getText()).isEqualTo("SYSTEM");
		assertThat(compaction.get(1).getText()).isEqualTo("u1");
		assertThat(compaction.get(2).getText()).isEqualTo("a1");
		assertThat(compaction.get(3)).isInstanceOf(UserMessage.class);
		assertThat(compaction.get(3).getText()).contains("系统内部压缩指令");
		assertThat(compaction).filteredOn((m) -> m instanceof SystemMessage).hasSize(1);
	}

	@Test
	void thresholdUsesConfigurableMessageAndCharLimits() {
		AiContextService byMessages = service(new AiContextProperties(4, 16000, 2, 1200));
		assertThat(byMessages.shouldCompact(messagesWithContent(3, "1234567890"))).isFalse();
		assertThat(byMessages.shouldCompact(messagesWithContent(4, "1234567890"))).isTrue();

		AiContextService byChars = service(new AiContextProperties(40, 12, 2, 1200));
		assertThat(byChars.shouldCompact(messagesWithContent(2, "12345"))).isFalse();
		assertThat(byChars.shouldCompact(messagesWithContent(2, "123456"))).isTrue();
	}

	@Test
	void systemPromptIncludesSummaryMetadataAndFreshnessPriority() {
		AiContextService service = service(new AiContextProperties(40, 16000, 8, 1200));
		String withoutSummary = service.buildSystemPrompt(null, null);
		assertThat(withoutSummary).doesNotContain("[历史对话摘要");
		assertThat(withoutSummary).contains("语音识别（ASR）");
		assertThat(withoutSummary).contains("向用户确认或询问");
		assertThat(withoutSummary).contains("（用户打断）");

		String withSummary = service.buildSystemPrompt("每日咖啡预算 25 元",
				LocalDateTime.of(2026, 12, 22, 2, 30, 0));
		assertThat(withSummary).contains("[历史对话摘要｜生成时间：2026-12-22 02:30:00]");
		assertThat(withSummary).contains("每日咖啡预算 25 元");
		assertThat(withSummary).contains("工具实时查询结果 > 之后出现的原始对话或本轮最新用户消息 > 历史摘要");
		assertThat(withSummary).contains("不得沿用摘要中的旧值");
	}

	private AiChatMessage message(Long id, String role, String content) {
		AiChatMessage message = new AiChatMessage();
		message.setId(id);
		message.setRole(role);
		message.setContent(content);
		return message;
	}

	private List<AiChatMessage> messagesWithContent(int count, String content) {
		return java.util.stream.IntStream.rangeClosed(1, count)
			.mapToObj((index) -> message((long) index, index % 2 == 1 ? "user" : "assistant", content))
			.toList();
	}

}
