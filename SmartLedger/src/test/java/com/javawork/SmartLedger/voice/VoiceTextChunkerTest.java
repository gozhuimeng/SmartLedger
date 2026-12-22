package com.javawork.SmartLedger.voice;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class VoiceTextChunkerTest {

	@Test
	void splitsAtSentenceAndPunctuationWithMinimumSizes() {
		VoiceTextChunker chunker = new VoiceTextChunker();
		List<String> first = chunker.feed("你好，我是智能记账助手。可以帮你记录收支，");
		assertThat(first).containsExactly("你好，我是智能记账助手。");

		List<String> second = chunker.feed("平时也能查账单统计消费并按月分析收支趋势，");
		assertThat(second).containsExactly("可以帮你记录收支，平时也能查账单统计消费并按月分析收支趋势，");

		assertThat(chunker.flush()).isEmpty();
	}

	@Test
	void hardSplitsLongTextWithoutBreakingAsciiWords() {
		VoiceTextChunker chunker = new VoiceTextChunker(8, 24, 20);
		String text = "这是一段没有任何标点而且非常非常长的中文文本 with a longEnglishWordThatShouldNotBeSplit";
		List<String> chunks = chunker.feed(text);
		chunks = new java.util.ArrayList<>(chunks);
		chunks.addAll(chunker.flush());
		assertThat(chunks).isNotEmpty();
		assertThat(String.join("", chunks).replace(" ", "")).isEqualTo(text.replace(" ", ""));
	}

	@Test
	void cleansMarkdownArtifactsBeforeSpeech() {
		assertThat(VoiceTextChunker.cleanTtsText("**你好** `世界`\n- 第二行")).isEqualTo("你好 世界 第二行");
	}

}
