package com.ai.rag.controller;

import com.ai.rag.generate.SqlQueryService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/rag/generate")
public class RagGenerateController {

    @Autowired
    private SqlQueryService sqlQueryService;

    @GetMapping("/text2sql")
    public String text2sql(@RequestParam("question") String question) {
        return sqlQueryService.text2sql(question);
    }
}
