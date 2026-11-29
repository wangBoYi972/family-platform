package com.familyhome.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.familyhome.user.model.PasswordResetCode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface PasswordResetCodeMapper extends BaseMapper<PasswordResetCode> {
    /** 行锁读取重置码，保证同一码的并发使用只会成功一次。 */
    PasswordResetCode lockByHash(@Param("codeHash") String codeHash);
}
