package com.vibestream.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.vibestream.user.entity.AppUser;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AppUserMapper extends BaseMapper<AppUser> {
}