package com.ai.walmartads.wfs;

import com.ai.walmartads.shared.api.ApiResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Map;

@RestController
@RequestMapping("/api/wfs/fee-diagnosis")
public class WfsFeeDiagnosisController {

    private static final MediaType XLSX_MEDIA_TYPE = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.BASIC_ISO_DATE;

    private final WfsFeeDiagnosisService service;

    public WfsFeeDiagnosisController(WfsFeeDiagnosisService service) {
        this.service = service;
    }

    @GetMapping("/overview")
    public ApiResponse<WfsFeeDiagnosisService.OverviewResponse> overview(
            @RequestParam(defaultValue = "90") int windowDays,
            @RequestParam(defaultValue = "7.0") double fxRate,
            @RequestParam(defaultValue = "false") boolean hideClearance) {
        return ApiResponse.ok(service.overview(windowDays, fxRate, hideClearance));
    }

    @GetMapping("/sku/history")
    public ApiResponse<WfsFeeDiagnosisService.SkuHistoryResponse> skuHistory(@RequestParam String sku) {
        return ApiResponse.ok(service.skuHistory(sku));
    }

    @PutMapping("/action")
    public ApiResponse<WfsFeeDiagnosisService.ActionRecord> upsertAction(
            @RequestBody WfsFeeDiagnosisService.ActionUpsertRequest request) {
        return ApiResponse.ok("处置记录已保存", service.upsertAction(request));
    }

    @PostMapping("/actions/batch")
    public ApiResponse<Map<String, Object>> batchUpdate(
            @RequestBody WfsFeeDiagnosisService.BatchActionRequest request) {
        int count = service.batchUpdateStatus(request);
        return ApiResponse.ok("已批量更新 " + count + " 个 SKU 状态", Map.of("updatedCount", count));
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export(
            @RequestParam(defaultValue = "90") int windowDays,
            @RequestParam(defaultValue = "7.0") double fxRate,
            @RequestParam(defaultValue = "false") boolean hideClearance,
            @RequestParam(required = false) String bucket,
            @RequestParam(required = false) String parentSku) throws IOException {
        byte[] bytes = service.exportWorkbook(windowDays, fxRate, hideClearance, bucket, parentSku);
        String filename = "WFS配送费诊断与申诉清单-" + LocalDate.now().format(FILE_DATE) + ".xlsx";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(XLSX_MEDIA_TYPE);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(filename, StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok().headers(headers).body(bytes);
    }
}
