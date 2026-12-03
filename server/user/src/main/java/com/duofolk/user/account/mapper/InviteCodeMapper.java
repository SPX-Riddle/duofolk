package com.duofolk.user.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.account.entity.InviteCodeDO;
import com.duofolk.user.account.entity.InviteRow;
import com.duofolk.user.account.model.InviteStatus;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface InviteCodeMapper extends BaseMapper<InviteCodeDO> {
    long countUnused(String code);

    int claim(@Param("code") String code, @Param("userId") long userId, @Param("email") String email);

    int insertCodes(@Param("codes") List<String> codes, @Param("batchId") String batchId);

    long countByBatch(String batchId);

    List<InviteCodeDO> listByBatch(String batchId);

    List<InviteCodeDO> lockStatuses(@Param("codes") List<String> codes);

    int updateStatuses(@Param("codes") List<String> codes, @Param("status") InviteStatus status);

    int revokeUnusedByBatch(String batchId);

    List<InviteRow> list(
            @Param("batchId") String batchId,
            @Param("status") InviteStatus status,
            @Param("after") String after,
            @Param("limit") int limit);
}
