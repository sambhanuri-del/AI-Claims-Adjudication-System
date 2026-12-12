package com.capstone.claims;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.web.multipart.MultipartFile;

final class Documents {
    private Documents() {}

    static String read(MultipartFile file, String label) {
        if (file.isEmpty()) throw new IllegalArgumentException(label + " is required.");
        String name = String.valueOf(file.getOriginalFilename()).toLowerCase(Locale.ROOT);
        try {
            String content;
            if (name.endsWith(".txt")) {
                content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file.getBytes())).toString();
            } else if (name.endsWith(".pdf")) {
                try (var pdf = Loader.loadPDF(file.getBytes())) {
                    if (pdf.getNumberOfPages() > 30) {
                        throw new IllegalArgumentException(label + " must have 30 pages or fewer.");
                    }
                    var stripper = new PDFTextStripper();
                    stripper.setPageEnd("\n\f\n");
                    content = stripper.getText(pdf);
                }
            } else {
                throw new IllegalArgumentException(label + " must be a UTF-8 TXT or text-based PDF.");
            }
            content = content.replaceFirst("^\uFEFF", "").strip();
            if (content.isEmpty() || content.length() > 50_000 || content.contains("\u0000")) {
                throw new IllegalArgumentException(label + " must contain 1 to 50,000 readable characters.");
            }
            return content;
        } catch (IOException ex) {
            throw new IllegalArgumentException("Could not read " + label.toLowerCase(Locale.ROOT) + ".", ex);
        }
    }
}
