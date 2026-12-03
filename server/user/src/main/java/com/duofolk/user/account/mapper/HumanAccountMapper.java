package com.duofolk.user.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.account.entity.HumanAccountDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface HumanAccountMapper extends BaseMapper<HumanAccountDO> {
    long countByEmail(String email);

    String selectEmail(long id);

    int insertAccount(HumanAccountDO account);

    int updatePassword(@Param("id") long id, @Param("hash") String hash);

    int bumpAuthVersion(@Param("id") long id, @Param("version") long version);

    int deactivate(long id);

    long selectAuthVersion(long id);

    long selectAuthVersionPlusOne(long id);
}
