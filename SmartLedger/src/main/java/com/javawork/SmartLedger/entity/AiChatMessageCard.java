package com.javawork.SmartLedger.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("ai_chat_message_cards")
public class AiChatMessageCard {

	@TableId(type = IdType.AUTO)
	private Long id;

	private Long userId;

	private Long messageId;

	private String savedBillsJson;

	private String pendingBillsJson;

	@TableField(fill = FieldFill.INSERT)
	private LocalDateTime createdAt;

}
