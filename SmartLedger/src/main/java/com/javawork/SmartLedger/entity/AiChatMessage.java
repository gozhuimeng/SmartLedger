package com.javawork.SmartLedger.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("ai_chat_message")
public class AiChatMessage {

	@TableId(type = IdType.AUTO)
	private Long id;

	private Long userId;

	private String sessionId;

	/** user / assistant */
	private String role;

	private String content;

	@TableField(fill = FieldFill.INSERT)
	private LocalDateTime createdAt;

}
