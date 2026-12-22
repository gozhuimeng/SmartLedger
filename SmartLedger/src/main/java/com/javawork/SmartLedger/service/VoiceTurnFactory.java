package com.javawork.SmartLedger.service;

import java.util.List;

import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import com.javawork.SmartLedger.ai.tool.LedgerTools;
import com.javawork.SmartLedger.config.VoiceProperties;
import com.javawork.SmartLedger.mapper.AiChatMessageMapper;
import com.javawork.SmartLedger.mapper.CategoryMapper;
import com.javawork.SmartLedger.voice.TtsClient;
import com.javawork.SmartLedger.voice.VoiceTurnPort;
import com.javawork.SmartLedger.vo.BillDraftResponse;

@Service
public class VoiceTurnFactory {

	private final AiContextService contextService;

	private final AiChatMessageMapper messageMapper;

	private final StatsService statsService;

	private final BillService billService;

	private final CategoryMapper categoryMapper;

	private final ObjectMapper objectMapper;

	private final TtsClient ttsClient;

	private final VoiceProperties properties;

	private final CategoryCatalogService categoryCatalogService;

	private final ChatCardMetaService chatCardMetaService;

	public VoiceTurnFactory(AiContextService contextService, AiChatMessageMapper messageMapper,
			StatsService statsService, BillService billService, CategoryMapper categoryMapper,
			ObjectMapper objectMapper, TtsClient ttsClient, VoiceProperties properties,
			CategoryCatalogService categoryCatalogService, ChatCardMetaService chatCardMetaService) {
		this.contextService = contextService;
		this.messageMapper = messageMapper;
		this.statsService = statsService;
		this.billService = billService;
		this.categoryMapper = categoryMapper;
		this.objectMapper = objectMapper;
		this.ttsClient = ttsClient;
		this.properties = properties;
		this.categoryCatalogService = categoryCatalogService;
		this.chatCardMetaService = chatCardMetaService;
	}

	public VoiceTurn create(Long userId, String sessionId, String userText, VoiceTurnPort port) {
		VoiceTurn.LedgerToolsFactory toolsFactory = (uid, initialDrafts, progressListener) -> new LedgerTools(uid,
				this.statsService, this.billService, this.categoryMapper, this.objectMapper,
				(List<BillDraftResponse>) initialDrafts, progressListener);
		return new VoiceTurn(userId, sessionId, userText, port, this.contextService, this.messageMapper, toolsFactory,
				this.ttsClient, this.properties, this.properties.contextWaitSeconds(),
				this.categoryCatalogService, this.chatCardMetaService);
	}

}
