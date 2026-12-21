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

	/** null 表示系统预置分类，非 null 表示所属用户的自定义分类 */
	private Long userId;

	private String name;

	/** 1 = 支出，2 = 收入 */
	private Integer type;

	private String icon;

	private String color;

	private Integer sort;

	@TableField(fill = FieldFill.INSERT)
	private LocalDateTime createdAt;

}
