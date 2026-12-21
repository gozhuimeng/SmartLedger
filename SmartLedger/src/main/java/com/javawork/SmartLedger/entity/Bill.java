package com.javawork.SmartLedger.entity;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("bill")
public class Bill {

	@TableId(type = IdType.AUTO)
	private Long id;

	private Long userId;

	private Long categoryId;

	/** 1 = 支出，2 = 收入 */
	private Integer type;

	private BigDecimal amount;

	private LocalDate billTime;

	private String remark;

	/** 1 = 手动，2 = AI 助手，3 = 语音 */
	private Integer source;

	@TableLogic
	private Integer deleted;

	@TableField(fill = FieldFill.INSERT)
	private LocalDateTime createdAt;

	@TableField(fill = FieldFill.INSERT_UPDATE)
	private LocalDateTime updatedAt;

}
