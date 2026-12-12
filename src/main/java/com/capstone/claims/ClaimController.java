package com.capstone.claims;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/claims")
class ClaimController {
    record Decision(ClaimStatus status, String note) {}

    private final ReviewService reviews;
    private final ClaimService service;
    private final AiExplanation ai;

    ClaimController(ReviewService reviews, ClaimService service, AiExplanation ai) {
        this.reviews = reviews;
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

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable long id) {
        reviews.delete(id);
    }

    @PostMapping("/bill-hospital")
    Map<String, String> billHospital(@RequestParam MultipartFile bill) {
        return Map.of("hospital", ClaimText.hospitalName(Documents.read(bill, "Bill")));
    }

    @PostMapping("/submit")
    @ResponseStatus(HttpStatus.CREATED)
    ClaimService.Detail submit(@RequestParam(required = false) String reference,
                               @RequestParam(required = false) String provider,
                               @RequestParam(required = false) String amount, @RequestParam MultipartFile bill,
                               @RequestParam MultipartFile policy,
                               @RequestParam(defaultValue = "false") boolean useAi) {
        reference = reference == null ? "CLM-" + UUID.randomUUID().toString().substring(0, 8)
                : required(reference, "Claim reference", 80);
        String billText = Documents.read(bill, "Bill");
        if (provider == null || provider.isBlank()) provider = ClaimText.hospitalName(billText);
        provider = provider.isBlank() ? "Uploaded bill" : required(provider, "Hospital name", 120);
        var declared = amount == null ? null : ClaimAnalyzer.money(amount);
        return reviews.submit(reference, provider, declared, billText, Documents.read(policy, "Policy"));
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
    @ExceptionHandler(MissingServletRequestPartException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, String> missingDocument() {
        return Map.of("message", "Upload both a medical bill and an insurance policy before analyzing.");
    }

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
