package com.orderpilot.agent.rag;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.Pattern;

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

@Validated
@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    private final IngestionService ingestionService;
    private final com.orderpilot.agent.cache.SemanticCache semanticCache;

    public DocumentController(IngestionService ingestionService,
                              com.orderpilot.agent.cache.SemanticCache semanticCache) {
        this.ingestionService = ingestionService;
        this.semanticCache = semanticCache;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public DocumentRecord upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam("category") @Pattern(regexp = ChatDtos.CATEGORY_REGEX) String category,
            @org.springframework.security.core.annotation.AuthenticationPrincipal
            org.springframework.security.oauth2.jwt.Jwt jwt) throws IOException {
        DocumentRecord saved = ingestionService.ingest(file, category, jwt.getSubject());
        semanticCache.clear();   // cached policy answers may be outdated now
        return saved;
    }

    @GetMapping
    public List<DocumentRecord> list() {
        return ingestionService.list();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        ingestionService.delete(id);
        semanticCache.clear();
        return ResponseEntity.noContent().build();
    }
}
