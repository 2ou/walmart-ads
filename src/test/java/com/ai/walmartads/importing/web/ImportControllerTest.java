package com.ai.walmartads.importing.web;

import com.ai.walmartads.importing.application.FileImportProcessor;
import com.ai.walmartads.importing.application.ImportSource;
import com.ai.walmartads.importing.application.ImportService;
import com.ai.walmartads.importing.application.SourceFileCandidate;
import com.ai.walmartads.importing.application.UploadCandidateFactory;
import com.ai.walmartads.importing.application.ProductImportPreviewService;
import com.ai.walmartads.importing.domain.ImportFileType;
import com.ai.walmartads.importing.repository.ImportBatchRepository;
import com.ai.walmartads.importing.repository.ImportFileRepository;
import com.ai.walmartads.shared.api.GlobalExceptionHandler;
import com.ai.walmartads.workspace.WorkspaceContext;
import com.ai.walmartads.workspace.WorkspacePrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ImportControllerTest {

    @Test
    void acceptsOctetStreamWorkbookUpload() throws Exception {
        ImportService importService = mock(ImportService.class);
        UploadCandidateFactory candidateFactory = mock(UploadCandidateFactory.class);
        SourceFileCandidate candidate = new SourceFileCandidate(
                Path.of("database-upload/products-upload.xlsx"), Path.of("database-upload/products-upload.xlsx"),
                ImportFileType.RETURN_ORDER, null, null, null);
        when(candidateFactory.create(eq("products-upload.xlsx"), eq(ImportSource.RETURN_ORDER),
                any(LocalDateTime.class))).thenReturn(candidate);
        when(importService.importUploaded(eq(candidate), eq(ImportSource.RETURN_ORDER), any(byte[].class))).thenReturn(
                new ImportService.ImportRunResult(1L, "SUCCESS", "ok", List.of()));
        MockMvc mvc = mvc(importService, candidateFactory);
        MockMultipartFile file = new MockMultipartFile(
                "file", "products-upload.xlsx", "application/octet-stream", new byte[]{1, 2, 3});

        WorkspaceContext.set(new WorkspacePrincipal(1L, "PINKSIR", "ACTIVE", "1", "PINKSIR", "PNK", false, 1L));
        try {
            mvc.perform(multipart("/api/imports/upload")
                            .file(file)
                            .param("source", "RETURN_ORDER"))
                    .andExpect(status().isOk());
        } finally {
            WorkspaceContext.clear();
        }
    }

    @Test
    void acceptsMultipleProductWorkbooksForPreview() throws Exception {
        ProductImportPreviewService previewService = mock(ProductImportPreviewService.class);
        ProductImportPreviewService.Summary summary = new ProductImportPreviewService.Summary(
                2, 2, 2, 2, 0, 0, 0, 0, 0, 0, 0, 0);
        when(previewService.preview(anyList())).thenReturn(new ProductImportPreviewService.Preview(
                "tok-1", "a.xlsx 等 2 个文件", LocalDateTime.now().plusMinutes(30), true,
                summary, List.of(), List.of(), List.of(), List.of()));
        ImportController controller = new ImportController(
                mock(ImportService.class),
                mock(FileImportProcessor.class),
                mock(ImportBatchRepository.class),
                mock(ImportFileRepository.class),
                mock(UploadCandidateFactory.class),
                previewService
        );
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        MockMultipartFile file1 = new MockMultipartFile(
                "file", "a.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", new byte[]{1, 2});
        MockMultipartFile file2 = new MockMultipartFile(
                "file", "b.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", new byte[]{3, 4});

        WorkspaceContext.set(new WorkspacePrincipal(1L, "PINKSIR", "ACTIVE", "1", "PINKSIR", "PNK", false, 1L));
        try {
            mvc.perform(multipart("/api/imports/products/preview")
                            .file(file1)
                            .file(file2))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.fileName").value("a.xlsx 等 2 个文件"));
            verify(previewService).preview(anyList());
        } finally {
            WorkspaceContext.clear();
        }
    }

    private static MockMvc mvc(
            ImportService importService,
            UploadCandidateFactory candidateFactory
    ) {
        ImportController controller = new ImportController(
                importService,
                mock(FileImportProcessor.class),
                mock(ImportBatchRepository.class),
                mock(ImportFileRepository.class),
                candidateFactory,
                mock(ProductImportPreviewService.class)
        );
        return MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }
}
