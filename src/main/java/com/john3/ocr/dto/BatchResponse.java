package com.john3.ocr.dto;

import java.util.ArrayList;
import java.util.List;

/**
 * 批量识别响应：单个文件失败不影响整批，失败原因逐项返回。
 */
public class BatchResponse {

    private String code = "200";
    private String msg = "success";
    private String requestId;
    private int total;
    private int success;
    private int failed;
    private List<BatchItem> items = new ArrayList<>();

    public static class BatchItem {
        private String fileName;
        private String code;
        private String msg;
        private RecognizeResponse result;

        public BatchItem() {
        }

        public BatchItem(String fileName, String code, String msg, RecognizeResponse result) {
            this.fileName = fileName;
            this.code = code;
            this.msg = msg;
            this.result = result;
        }

        public String getFileName() {
            return fileName;
        }

        public void setFileName(String fileName) {
            this.fileName = fileName;
        }

        public String getCode() {
            return code;
        }

        public void setCode(String code) {
            this.code = code;
        }

        public String getMsg() {
            return msg;
        }

        public void setMsg(String msg) {
            this.msg = msg;
        }

        public RecognizeResponse getResult() {
            return result;
        }

        public void setResult(RecognizeResponse result) {
            this.result = result;
        }
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getMsg() {
        return msg;
    }

    public void setMsg(String msg) {
        this.msg = msg;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }

    public int getTotal() {
        return total;
    }

    public void setTotal(int total) {
        this.total = total;
    }

    public int getSuccess() {
        return success;
    }

    public void setSuccess(int success) {
        this.success = success;
    }

    public int getFailed() {
        return failed;
    }

    public void setFailed(int failed) {
        this.failed = failed;
    }

    public List<BatchItem> getItems() {
        return items;
    }

    public void setItems(List<BatchItem> items) {
        this.items = items == null ? new ArrayList<>() : items;
    }
}
