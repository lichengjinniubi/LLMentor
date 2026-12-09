package com.ai.agent.model;

import java.math.BigDecimal;
import java.util.Date;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 单日股价：日期 + 收盘价
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class Stock {

    /** 日期 */
    private Date date;

    /** 价格 */
    private BigDecimal price;

}
