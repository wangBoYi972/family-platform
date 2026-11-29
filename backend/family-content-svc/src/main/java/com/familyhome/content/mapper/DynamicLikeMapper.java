package com.familyhome.content.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface DynamicLikeMapper {
    /** 锁定动态行：FAMILY 任意成员可点赞；PRIVATE 仅创建人本人可点赞（与可见性一致）。 */
    Long lock(@Param("id") long id, @Param("household") long household, @Param("user") long user);

    int count(@Param("id") long id, @Param("user") long user);

    void insert(@Param("id") long id, @Param("user") long user);

    void increment(@Param("id") long id, @Param("household") long household);

    void delete(@Param("id") long id);
}
