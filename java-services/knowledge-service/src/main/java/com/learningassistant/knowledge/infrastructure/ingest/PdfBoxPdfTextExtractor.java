package com.learningassistant.knowledge.infrastructure.ingest;

import com.learningassistant.knowledge.application.KnowledgeApplicationException;
import com.learningassistant.knowledge.application.PdfTextExtractor;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

@Component
public class PdfBoxPdfTextExtractor implements PdfTextExtractor {
    @Override
    public List<PdfPageText> extract(byte[] content) {
        try (PDDocument document = Loader.loadPDF(content)) {
            PDFTextStripper stripper = new PDFTextStripper();
            List<PdfPageText> pages = new ArrayList<>();
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                pages.add(new PdfPageText(page, stripper.getText(document)));
            }
            return pages;
        } catch (Exception exc) {
            throw KnowledgeApplicationException.validation("PDF 解析失败或文件格式不正确");
        }
    }
}
