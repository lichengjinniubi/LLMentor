package com.ai.agent.model;

import java.util.List;

import lombok.Data;

/**
 * 股价查询结果：成功标记、错误信息、按日期的股价列表
 */
@Data
public class StockPriceResponse {

    /** 是否查询成功 */
    private boolean success;

    /** 失败时的错误提示 */
    private String errorMessage;

    /** 股价列表 */
    private List<Stock> stockList;

}
