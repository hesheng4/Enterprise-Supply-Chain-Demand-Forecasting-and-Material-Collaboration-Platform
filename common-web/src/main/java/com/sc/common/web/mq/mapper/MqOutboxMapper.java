package com.sc.common.web.mq.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.sc.common.web.mq.entity.MqOutbox;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface MqOutboxMapper extends BaseMapper<MqOutbox> {
}
