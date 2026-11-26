package com.familyhome.ledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.familyhome.ledger.model.LedgerAggregateRow;
import com.familyhome.ledger.model.LedgerSplit;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface LedgerSplitMapper extends BaseMapper<LedgerSplit> {

    /** 月度支出的分摊汇总，按成员分组。SQL 位于 resources/mapper/LedgerSplitMapper.xml。 */
    List<LedgerAggregateRow> sumShareByMember(
            @Param("householdId") long householdId,
            @Param("start") LocalDate start,
            @Param("end") LocalDate end);
}
