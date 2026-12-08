package com.familyhome.iot.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.familyhome.iot.model.IotScene;
import org.apache.ibatis.annotations.Mapper;

/**
 * 场景 Mapper。查询条件走 QueryWrapper，不另写 XML。
 */
@Mapper
public interface IotSceneMapper extends BaseMapper<IotScene> {
}
