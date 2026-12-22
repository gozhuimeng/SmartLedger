package com.javawork.SmartLedger.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("category")
public class Category {

	@TableId(type = IdType.AUTO)
	private Long id;

	/** null 表示系统模板分类，非 null 表示已归属于具体用户的分类 */
	private Long userId;

	private String name;

	/** 1 = 支出，2 = 收入 */
	private Integer type;

	private String icon;

	private String color;

	private Integer sort;

	/** 1 = 由系统初始分类复制而来，0 = 用户自定义创建 */
	private Integer preset;

	@TableField(fill = FieldFill.INSERT)
	private LocalDateTime createdAt;

}
