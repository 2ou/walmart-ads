package com.ai.walmartads.importing.web;

import com.ai.walmartads.importing.application.FileImportProcessor;
import com.ai.walmartads.importing.application.ImportSource;
import com.ai.walmartads.importing.application.ImportService;
import com.ai.walmartads.importing.application.SourceFileCandidate;
import com.ai.walmartads.importing.application.UploadCandidateFactory;
import com.ai.walmartads.importing.application.ProductImportPreviewService;
import com.ai.walmartads.importing.domain.ImportBatch;
import com.ai.walmartads.importing.domain.ImportFile;
import com.ai.walmartads.importing.repository.ImportBatchRepository;
import com.ai.walmartads.importing.repository.ImportFileRepository;
import com.ai.walmartads.shared.api.ApiResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.multipart.MultipartFile;
import com.ai.walmartads.workspace.WorkspaceOwnershipService;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@RestController
@RequestMapping("/api/imports")
public class ImportController {

    private static final Logger log = LoggerFactory.getLogger(ImportController.class);

    private final ImportService importService;
    private final FileImportProcessor fileImportProcessor;
    private final ImportBatchRepository batchRepository;
    private final ImportFileRepository fileRepository;
    private final UploadCandidateFactory uploadCandidateFactory;
    private final ProductImportPreviewService productImportPreviewService;
    @Autowired(required = false)
    private WorkspaceOwnershipService ownershipService;

    @Autowired
    public ImportController(
            ImportService importService,
            FileImportProcessor fileImportProcessor,
            ImportBatchRepository batchRepository,
            ImportFileRepository fileRepository,
            UploadCandidateFactory uploadCandidateFactory,
            ProductImportPreviewService productImportPreviewService
    ) {
        this.importService = importService;
        this.fileImportProcessor = fileImportProcessor;
        this.batchRepository = batchRepository;
        this.fileRepository = fileRepository;
        this.uploadCandidateFactory = uploadCandidateFactory;
        this.productImportPreviewService = productImportPreviewService;
    }

    @PostMapping(value = "/products/preview", consumes = "multipart/form-data")
    public ApiResponse<ProductImportPreviewService.Preview> previewProducts(
            @RequestParam("file") List<MultipartFile> files
    ) throws IOException {
        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException("请选择产品上传表");
        }
        List<ProductImportPreviewService.UploadWorkbook> uploads = new ArrayList<>(files.size());
        for (MultipartFile file : files) {
            UploadData upload = productUpload(file);
            if (ownershipService != null) {
                ownershipService.verifyUploadedWorkbook(upload.content(), ImportSource.PRODUCT, upload.fileName());
            }
            uploads.add(new ProductImportPreviewService.UploadWorkbook(upload.fileName(), upload.content()));
        }
        ProductImportPreviewService.Preview preview = productImportPreviewService.preview(uploads);
        String message = preview.canConfirm()
                ? "产品差异已生成，请核对后确认导入"
                : "产品表存在冲突，修正后才能导入";
        return ApiResponse.ok(message, preview);
    }

    @PostMapping("/products/previews/{token}/confirm")
    public ApiResponse<ProductImportPreviewService.ConfirmResult> confirmProducts(@PathVariable String token)
            throws IOException {
        ProductImportPreviewService.ConfirmResult result = productImportPreviewService.confirm(token);
        return ApiResponse.ok("产品库导入完成", result);
    }

    @DeleteMapping("/products/previews/{token}")
    public ApiResponse<Void> discardProductPreview(@PathVariable String token) {
        productImportPreviewService.discard(token);
        return ApiResponse.ok("产品导入预览已取消", null);
    }

    @PostMapping(value = "/upload", consumes = "multipart/form-data")
    public ApiResponse<ImportService.ImportRunResult> upload(
            @RequestParam("source") List<String> sourceValues,
            @RequestParam("file") List<MultipartFile> files
    ) throws IOException {
        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException("请选择要上传的工作簿");
        }
        if (sourceValues == null || (sourceValues.size() != files.size() && sourceValues.size() != 1)) {
            throw new IllegalArgumentException("导入类型数量与文件数量不匹配");
        }
        List<ImportService.FileResult> allFiles = new ArrayList<>();
        int ok = 0;
        int failed = 0;
        Long firstBatchId = null;
        StringBuilder detail = new StringBuilder();
        for (int i = 0; i < files.size(); i++) {
            String sourceValue = sourceValues.size() == 1 ? sourceValues.getFirst() : sourceValues.get(i);
            try {
                ImportService.ImportRunResult one = importOne(sourceValue, files.get(i));
                if (firstBatchId == null) firstBatchId = one.batchId();
                allFiles.addAll(one.files());
                ok++;
            } catch (Exception exception) {
                failed++;
                String name = files.get(i).getOriginalFilename();
                String safeName = name == null || name.isBlank() ? "未命名文件" : name;
                log.warn("Workspace upload failed for file={} source={}: {}", safeName, sourceValue, exception.getMessage(), exception);
                allFiles.add(ImportService.FileResult.failed(Path.of(safeName), sourceValue, exception.getMessage()));
                detail.append(String.format("「%s」失败：%s；", safeName, exception.getMessage()));
            }
        }
        String summaryHint = summarizeReturnBatch(allFiles);
        String message = String.format("批量导入完成：成功 %d 个文件，失败 %d 个。%s%s", ok, failed, summaryHint, detail);
        return ApiResponse.ok(message, new ImportService.ImportRunResult(firstBatchId, "OK", message, allFiles));
    }

    private static String summarizeReturnBatch(List<ImportService.FileResult> files) {
        List<com.ai.walmartads.importing.application.ReturnImportSummary> summaries = files.stream()
                .map(ImportService.FileResult::returnSummary)
                .filter(s -> s != null)
                .toList();
        if (summaries.isEmpty()) {
            return "";
        }
        long newMonths = summaries.stream()
                .filter(s -> com.ai.walmartads.importing.application.ReturnImportSummary.MODE_NEW.equals(s.mode()))
                .count();
        long updatedMonths = summaries.stream()
                .filter(s -> com.ai.walmartads.importing.application.ReturnImportSummary.MODE_UPDATED.equals(s.mode()))
                .count();
        long unchangedMonths = summaries.stream()
                .filter(s -> com.ai.walmartads.importing.application.ReturnImportSummary.MODE_UNCHANGED.equals(s.mode()))
                .count();
        int totalQtyDelta = summaries.stream()
                .mapToInt(com.ai.walmartads.importing.application.ReturnImportSummary::invoicedQtyDelta)
                .sum();
        List<String> parts = new ArrayList<>();
        if (newMonths > 0) parts.add("新增 " + newMonths + " 个月");
        if (updatedMonths > 0) parts.add("覆盖更新 " + updatedMonths + " 个月");
        if (unchangedMonths > 0) parts.add("无变化跳过 " + unchangedMonths + " 个月");
        String deltaText = totalQtyDelta == 0 ? "实退件数无变化"
                : ("实退件数合计 " + (totalQtyDelta > 0 ? "+" : "") + totalQtyDelta + " 件");
        parts.add(deltaText);
        return "月度退款：" + String.join("，", parts) + "。";
    }

    private ImportService.ImportRunResult importOne(String sourceValue, MultipartFile file) throws IOException {
        ImportSource source;
        try {
            source = ImportSource.valueOf(sourceValue == null ? "" : sourceValue.trim().toUpperCase());
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("未知导入类型：" + sourceValue);
        }
        if (source == ImportSource.PRODUCT) {
            throw new IllegalArgumentException("产品资料必须先生成差异预览并确认后导入");
        }
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("存在空文件，请重新选择");
        }
        String original = file.getOriginalFilename();
        String safeName = original == null ? "upload.xlsx" : Path.of(original).getFileName().toString();
        if (!safeName.toLowerCase().endsWith(".xlsx")) {
            throw new IllegalArgumentException("仅支持 .xlsx 工作簿：" + safeName);
        }
        byte[] content = file.getBytes();
        if (ownershipService != null) {
            ownershipService.verifyUploadedWorkbook(content, source, safeName);
        }
        SourceFileCandidate candidate = uploadCandidateFactory.create(safeName, source, LocalDateTime.now());
        return importService.importUploaded(candidate, source, content);
    }

    private static UploadData productUpload(MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择产品上传表");
        }
        String original = file.getOriginalFilename();
        String safeName = original == null ? "products-upload.xlsx" : Path.of(original).getFileName().toString();
        if (!safeName.toLowerCase().endsWith(".xlsx")) {
            throw new IllegalArgumentException("产品资料仅支持 .xlsx 工作簿");
        }
        byte[] content = file.getBytes();
        if (content.length > 30 * 1024 * 1024) {
            throw new IllegalArgumentException("产品上传表不能超过 30MB");
        }
        return new UploadData(safeName, content);
    }

    private record UploadData(String fileName, byte[] content) { }

    @GetMapping("/tools")
    public ApiResponse<List<CodeToolView>> tools() {
        List<CodeToolView> result = fileImportProcessor.supportedTypes().stream()
                .sorted(Comparator.comparing(Enum::name))
                .map(type -> new CodeToolView(
                        type.name(),
                        fileImportProcessor.toolVersion(type),
                        "LOCAL_JAVA",
                        false,
                        type.name().equals("RETURN_ORDER") || type.fullReplace()
                                ? "FULL_DATASET_REPLACE"
                                : "VERSIONED_IMPORT"
                ))
                .toList();
        return ApiResponse.ok(result);
    }

    @GetMapping("/batches")
    public ApiResponse<List<BatchView>> batches(@RequestParam(defaultValue = "20") int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<BatchView> result = batchRepository.findAllByOrderByStartedAtDesc(PageRequest.of(0, safeLimit))
                .stream()
                .map(BatchView::from)
                .toList();
        return ApiResponse.ok(result);
    }

    @GetMapping("/batches/{batchId}/files")
    public ApiResponse<List<FileView>> files(@PathVariable Long batchId) {
        List<FileView> result = fileRepository.findByBatchIdOrderById(batchId)
                .stream()
                .map(FileView::from)
                .toList();
        return ApiResponse.ok(result);
    }

    public record CodeToolView(
            String fileType,
            String version,
            String engine,
            boolean usesAi,
            String updatePolicy
    ) {
    }

    public record BatchView(
            Long id,
            String status,
            Object startedAt,
            Object completedAt,
            int discovered,
            int imported,
            int skipped,
            int failed,
            String message
    ) {
        static BatchView from(ImportBatch batch) {
            return new BatchView(
                    batch.getId(),
                    batch.getStatus().name(),
                    batch.getStartedAt(),
                    batch.getCompletedAt(),
                    batch.getDiscoveredFileCount(),
                    batch.getImportedFileCount(),
                    batch.getSkippedFileCount(),
                    batch.getFailedFileCount(),
                    batch.getMessage()
            );
        }
    }

    public record FileView(
            Long id,
            String name,
            String type,
            String reportKind,
            String status,
            Object reportDate,
            Object snapshotAt,
            int sourceRows,
            int importedRows,
            String error
    ) {
        static FileView from(ImportFile file) {
            return new FileView(
                    file.getId(),
                    file.getFileName(),
                    file.getFileType().name(),
                    file.getReportKind() == null ? null : file.getReportKind().name(),
                    file.getStatus().name(),
                    file.getReportDate(),
                    file.getSnapshotAt(),
                    file.getSourceRowCount(),
                    file.getImportedRowCount(),
                    file.getErrorMessage()
            );
        }
    }

}
