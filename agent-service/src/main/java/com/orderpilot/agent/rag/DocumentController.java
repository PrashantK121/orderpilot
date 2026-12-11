package com.orderpilot.agent.rag;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.orderpilot.agent.chat.ChatDtos;

import jakarta.validation.constraints.Pattern;

@Validated
@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    private final IngestionService ingestionService;
    private final EmbeddingModel embeddingModel;

   
    public DocumentController(IngestionService ingestionService, EmbeddingModel embeddingModel) {
        this.ingestionService = ingestionService;
        this.embeddingModel = embeddingModel;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public DocumentRecord upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam("category") @Pattern(regexp = ChatDtos.CATEGORY_REGEX) String category) throws IOException {
        return ingestionService.ingest(file, category);
    }

    @GetMapping
    public List<DocumentRecord> list() {
        return ingestionService.list();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        ingestionService.delete(id);
        return ResponseEntity.noContent().build();
    }


    @GetMapping("/ai/embedding")
    public Map embed(@RequestParam(value = "message", defaultValue = "Tell me a joke") String message) {
        EmbeddingResponse embeddingResponse = this.embeddingModel.embedForResponse(List.of(message));
        return Map.of("embedding", embeddingResponse);
    }

}
