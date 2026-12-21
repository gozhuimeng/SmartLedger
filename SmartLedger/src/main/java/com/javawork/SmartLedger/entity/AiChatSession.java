package com.javawork.SmartLedger.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("ai_chat_session")
public class AiChatSession {

	public static final String STATUS_IDLE = "IDLE";

	public static final String STATUS_RUNNING = "RUNNING";

	public static final String STATUS_READY = "READY";

	public static final String STATUS_FAILED = "FAILED";

	@TableId(type = IdType.AUTO)
	private Long id;

	private Long userId;

	private String sessionId;

	private String summary;

	private Long summarizedUntilId;

	private Long contextStartId;

	private Integer epoch;

	private String compressionStatus;

	private LocalDateTime summaryUpdatedAt;

	@TableField(fill = FieldFill.INSERT)
	private LocalDateTime createdAt;

	@TableField(fill = FieldFill.INSERT_UPDATE)
	private LocalDateTime updatedAt;

}
