package com.familyhome.ledger.model;

import java.math.BigDecimal;
import lombok.Data;

/**
 * 账本汇总查询的投影行，只承载 GROUP BY 结果，不对应任何表。
 * SUM(BIGINT) 由 JDBC 返回 BigDecimal，保留原始精度，服务层再判定是否溢出 long。
 */
@Data
public class LedgerAggregateRow {
    private String type;
    private Long payerId;
    private Long memberId;
    private BigDecimal amountCents;
}
