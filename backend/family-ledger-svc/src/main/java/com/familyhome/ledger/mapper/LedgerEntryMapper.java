package com.familyhome.ledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.familyhome.ledger.model.LedgerAggregateRow;
import com.familyhome.ledger.model.LedgerEntry;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface LedgerEntryMapper extends BaseMapper<LedgerEntry> {

    /** 月度收支总额与按垫付/收款人的分组汇总。SQL 位于 resources/mapper/LedgerEntryMapper.xml。 */
    List<LedgerAggregateRow> sumByTypeAndPayer(
            @Param("householdId") long householdId,
            @Param("start") LocalDate start,
            @Param("end") LocalDate end);

    /** 没有任何分摊行的支出（历史脏数据兜底），按垫付人汇总。 */
    List<LedgerAggregateRow> sumUnallocatedByPayer(
            @Param("householdId") long householdId,
            @Param("start") LocalDate start,
            @Param("end") LocalDate end);
}
