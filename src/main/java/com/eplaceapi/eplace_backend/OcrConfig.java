package com.eplaceapi.eplace_backend;

import net.sourceforge.tess4j.Tesseract;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.File;
import java.util.List;

@Configuration
public class OcrConfig {

    @Value("${eplace.ocr.tessdata-path:}")
    private String configuredTessdataPath;

    @Bean
    public Tesseract tesseract() {
        Tesseract tesseract = new Tesseract();
        tesseract.setLanguage("eng");

        String tessdataPath = resolveTessdataPath();
        if (tessdataPath != null) {
            tesseract.setDatapath(tessdataPath);
        }

        tesseract.setPageSegMode(6);
        return tesseract;
    }

    private String resolveTessdataPath() {
        if (configuredTessdataPath != null && !configuredTessdataPath.isBlank()) {
            return configuredTessdataPath;
        }

        List<String> candidates = List.of(
                "C:\\Program Files\\Tesseract-OCR\\tessdata",
                "C:\\Program Files (x86)\\Tesseract-OCR\\tessdata",
                "/usr/share/tesseract-ocr/5/tessdata",
                "/usr/share/tesseract-ocr/4.00/tessdata"
        );

        for (String path : candidates) {
            if (new File(path).exists()) {
                return path;
            }
        }
        return null;
    }
}
