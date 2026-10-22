package com.john3.ocr.parser.impl;

import com.john3.ocr.model.PageResult;
import com.john3.ocr.model.RawOcrResult;
import com.john3.ocr.model.TableResult;
import com.john3.ocr.parser.DocTypes;
import com.john3.ocr.parser.ParseOptions;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 表格：返回单元格矩阵与 Markdown 两种形态，调用方可按需消费。
 */
@Component
public class TableParser extends AbstractParser {

    @Override
    public String docType() {
        return DocTypes.TABLE;
    }

    @Override
    public List<String> aliases() {
        return List.of("表格", "table_recognition");
    }

    @Override
    public Map<String, Object> parse(RawOcrResult raw, ParseOptions options) {
        Map<String, Object> fields = fields();
        List<Map<String, Object>> tables = new ArrayList<>();
        String firstMarkdown = null;

        for (PageResult page : raw.getPages()) {
            for (TableResult table : page.getTables()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("pageNo", page.getPageNo());
                item.put("rows", table.getRows());
                item.put("cols", table.getCols());
                item.put("cells", table.getCells());
                item.put("confidence", table.getConfidence());
                String markdown = table.toMarkdown();
                item.put("markdown", markdown);
                tables.add(item);
                if (firstMarkdown == null) {
                    firstMarkdown = markdown;
                }
            }
        }

        fields.put("tableCount", tables.size());
        fields.put("tables", tables);
        put(fields, "markdown", firstMarkdown);
        return fields;
    }
}
