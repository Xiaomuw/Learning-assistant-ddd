package com.learningassistant.knowledge.application;

import java.util.List;

public interface PdfTextExtractor {
    List<PdfPageText> extract(byte[] content);

    record PdfPageText(int pageNumber, String text) {
    }
}
