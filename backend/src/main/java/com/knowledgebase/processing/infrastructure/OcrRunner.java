package com.knowledgebase.processing.infrastructure;

import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** Runs Tesseract as a one-shot CLI subprocess per page image — no in-JVM OCR library, no idle memory. */
@Component
public class OcrRunner {

    public String ocrImage(BufferedImage image) throws IOException, InterruptedException {
        Path tempImage = Files.createTempFile("documind-ocr-", ".png");
        Path outputBase = Files.createTempFile("documind-ocr-out-", "");
        Files.deleteIfExists(outputBase); // tesseract appends .txt itself
        try {
            ImageIO.write(image, "png", tempImage.toFile());

            ProcessBuilder pb = new ProcessBuilder(
                    "tesseract", tempImage.toString(), outputBase.toString()
            );
            pb.redirectErrorStream(true);
            Process process = pb.start();
            // drain output to avoid the process blocking on a full pipe
            process.getInputStream().readAllBytes();
            boolean finished = process.waitFor(60, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new IOException("tesseract timed out");
            }
            if (process.exitValue() != 0) {
                throw new IOException("tesseract exited with code " + process.exitValue());
            }

            Path outputFile = Path.of(outputBase + ".txt");
            if (!Files.exists(outputFile)) {
                return "";
            }
            String text = Files.readString(outputFile);
            Files.deleteIfExists(outputFile);
            return text;
        } finally {
            Files.deleteIfExists(tempImage);
        }
    }
}
