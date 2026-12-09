package com.capstone.claims;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/claims")
class ClaimController {
    record Decision(ClaimStatus status, String note) {}

    private final ClaimAnalyzer analyzer;
    private final ClaimService service;
    private final AiExplanation ai;

    ClaimController(ClaimAnalyzer analyzer, ClaimService service, AiExplanation ai) {
        this.analyzer = analyzer;
        this.service = service;
        this.ai = ai;
    }

    @GetMapping
    List<ClaimService.Summary> list() {
        return service.list();
    }

    @GetMapping("/{id}")
    ClaimService.Detail get(@PathVariable Long id) {
        return service.get(id);
    }

    @PostMapping("/submit")
    @ResponseStatus(HttpStatus.CREATED)
    ClaimService.Detail submit(@RequestParam String reference, @RequestParam String provider,
                               @RequestParam String amount, @RequestParam MultipartFile bill,
                               @RequestParam MultipartFile policy,
                               @RequestParam(defaultValue = "false") boolean useAi) {
        reference = required(reference, "Claim reference", 80);
        provider = required(provider, "Provider", 120);
        BigDecimal declared = ClaimAnalyzer.money(amount);
        var audit = analyzer.analyze(Documents.read(bill, "Bill"), Documents.read(policy, "Policy"), declared);
        String explanation = useAi ? ai.explain(audit.findings()) : "";
        return service.create(reference, provider, declared, new ClaimService.StoredAudit(audit, explanation));
    }

    @GetMapping("/configuration")
    Map<String, Boolean> configuration() {
        return Map.of("aiEnabled", ai.enabled());
    }

    @PostMapping("/{id}/decision")
    ClaimService.Detail decide(@PathVariable Long id, @RequestBody Decision decision) {
        return service.decide(id, decision.status(), required(decision.note(), "Decision note", 500));
    }

    private String required(String value, String label, int max) {
        if (value == null || value.isBlank() || value.strip().length() > max) {
            throw new IllegalArgumentException(label + " must contain 1 to " + max + " characters.");
        }
        return value.strip();
    }
}

@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, String> invalid(IllegalArgumentException ex) {
        return Map.of("message", ex.getMessage());
    }

    @ExceptionHandler(ResponseStatusException.class)
    org.springframework.http.ResponseEntity<Map<String, String>> status(ResponseStatusException ex) {
        return org.springframework.http.ResponseEntity.status(ex.getStatusCode())
                .body(Map.of("message", ex.getReason()));
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String, String> concurrentDecision() {
        return Map.of("message", "Someone else just updated this claim. Reopen it to see the decision.");
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    @ResponseStatus(HttpStatus.PAYLOAD_TOO_LARGE)
    Map<String, String> tooLarge() {
        return Map.of("message", "Each document must be 2 MB or smaller.");
    }
}
