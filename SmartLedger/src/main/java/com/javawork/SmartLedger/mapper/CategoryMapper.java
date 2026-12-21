package com.javawork.SmartLedger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

import com.javawork.SmartLedger.entity.Category;

@Mapper
public interface CategoryMapper extends BaseMapper<Category> {
}
