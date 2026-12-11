package com.eplaceapi.eplace_backend;

import lombok.extern.slf4j.Slf4j;
import net.sourceforge.tess4j.Tesseract;
import net.sourceforge.tess4j.TesseractException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Service
public class OcrVerificationService {

    private static final Pattern FULL_TIMESTAMP_PATTERN =
            Pattern.compile("\\b\\d{1,2}/\\d{1,2}/\\d{4}\\s+\\d{1,2}:\\d{2}\\b");
    private static final Pattern TIME_ONLY_PATTERN =
            Pattern.compile("\\b\\d{1,2}:\\d{2}\\b");
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("png", "jpg", "jpeg");
    private static final Pattern TIMESTAMP_PATTERN =
            Pattern.compile("(\\d{1,2}/\\d{1,2}/\\d{4}\\s+\\d{2}:\\d{2})");
    private static final Pattern SCORE_PAIR_PATTERN =
            Pattern.compile("([0-9OoQqIl|SsBbZzGg]{1,2})\\s*[-–—:~]\\s*([0-9OoQqIl|SsBbZzGg]{1,2})");
    private static final List<DateTimeFormatter> HISTORY_DATE_FORMATS = List.of(
            DateTimeFormatter.ofPattern("MM/dd/yyyy HH:mm"),
            DateTimeFormatter.ofPattern("M/d/yyyy HH:mm"),
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"),
            DateTimeFormatter.ofPattern("d/M/yyyy HH:mm")
    );

    private final Tesseract tesseract;

    public OcrVerificationService(Tesseract tesseract) {
        this.tesseract = tesseract;
    }

    public record ParsedHistoryRow(
            LocalDateTime playedAt,
            String leftHandle,
            String rightHandle,
            int leftScore,
            int rightScore,
            String rawBlock
    ) {}

    public record VerificationResult(
            boolean valid,
            String rejectionReason,
            Integer historyWidth,
            Integer historyHeight,
            String historySha256,
            String fullTimeSha256,
            Integer fullTimeWidth,
            Integer fullTimeHeight,
            Integer resolvedHomeScore,
            Integer resolvedAwayScore,
            LocalDateTime matchedPlayedAt,
            boolean fullTimeLabelConfirmed
    ) {}

    public String normalizeScoreDigits(String rawToken) {
        if (rawToken == null) return "";
        StringBuilder sb = new StringBuilder(rawToken.length());
        for (int i = 0; i < rawToken.length(); i++) {
            char c = rawToken.charAt(i);
            switch (c) {
                case 'O', 'o', 'Q', 'q' -> sb.append('0');
                case 'I', 'l', '|' -> sb.append('1');
                case 'S', 's' -> sb.append('5');
                case 'B' -> sb.append('8');
                case 'Z', 'z' -> sb.append('2');
                case 'G', 'g' -> sb.append('6');
                default -> {
                    if (Character.isDigit(c)) {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    public Integer parseStrictIntegerScore(String rawToken) {
        String digitsOnly = normalizeScoreDigits(rawToken);
        if (digitsOnly.isEmpty() || digitsOnly.length() > 2) {
            return null;
        }
        try {
            int val = Integer.parseInt(digitsOnly);
            return (val >= 0 && val <= 99) ? val : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public VerificationResult verifyMatchProof(
            MultipartFile historyFile,
            MultipartFile fullTimeFile,
            String homeHandle,
            String awayHandle,
            LocalDateTime matchStartTime
    ) {
        if (historyFile == null || historyFile.isEmpty()) {
            return invalid(null, null, "Match History screenshot is required.");
        }

        String historyExt = extractExtension(historyFile.getOriginalFilename());
        if (!ALLOWED_EXTENSIONS.contains(historyExt)) {
            return invalid(null, null, "Match History file must be a PNG or JPG/JPEG screenshot.");
        }

        byte[] historyBytes;
        BufferedImage historyImage;
        String historyHash;
        try {
            historyBytes = historyFile.getBytes();
            historyHash = sha256(historyBytes);
            historyImage = ImageIO.read(new ByteArrayInputStream(historyBytes));
        } catch (IOException e) {
            return invalid(null, null, "Unable to read Match History image.");
        }

        if (historyImage == null || !hasValidScreenshotDimensions(historyImage)) {
            return invalid(historyHash, null, "Match History image failed dimension or format checks.");
        }

        String fullTimeHash = null;
        Integer fullTimeWidth = null;
        Integer fullTimeHeight = null;
        boolean fullTimeConfirmed = false;
        if (fullTimeFile != null && !fullTimeFile.isEmpty()) {
            String ftExt = extractExtension(fullTimeFile.getOriginalFilename());
            if (!ALLOWED_EXTENSIONS.contains(ftExt)) {
                return invalid(historyHash, null, "Full Time screenshot must be a PNG or JPG/JPEG image.");
            }
            try {
                byte[] ftBytes = fullTimeFile.getBytes();
                fullTimeHash = sha256(ftBytes);
                BufferedImage ftImage = ImageIO.read(new ByteArrayInputStream(ftBytes));
                if (ftImage == null || !hasValidScreenshotDimensions(ftImage)) {
                    return invalid(historyHash, fullTimeHash, "Full Time screenshot failed dimension or format checks.");
                }
                fullTimeWidth = ftImage.getWidth();
                fullTimeHeight = ftImage.getHeight();
                BufferedImage topBanner = ftImage.getSubimage(
                        0,
                        0,
                        ftImage.getWidth(),
                        Math.max(1, (int) (ftImage.getHeight() * 0.28))
                );
                String ftText = runOcr(preprocessDarkCardForOcr(topBanner, 2));
                fullTimeConfirmed = ftText.toLowerCase(Locale.ROOT).contains("full time");
                if (!fullTimeConfirmed) {
                    return invalid(historyHash, fullTimeHash, "Full Time label was not detected on the score screenshot.");
                }
            } catch (IOException | TesseractException e) {
                return invalid(historyHash, fullTimeHash, "Failed to verify Full Time screenshot via OCR.");
            }
        }

        String historyOcrText;
        try {
            BufferedImage preparedHistory = preprocessDarkCardForOcr(historyImage, 2);
            historyOcrText = runOcr(preparedHistory);
            log.info(
                    "OCR raw Match History text for home='{}', away='{}', matchStartTime={}:\n{}",
                    homeHandle,
                    awayHandle,
                    matchStartTime,
                    historyOcrText
            );
        } catch (TesseractException e) {
            return invalid(historyHash, fullTimeHash, "OCR engine failed while reading Match History.");
        }

        List<ParsedHistoryRow> rows = extractHistoryRows(historyOcrText);
        log.info("OCR extracted {} history rows: {}", rows.size(), rows);
        if (rows.isEmpty()) {
            return invalid(historyHash, fullTimeHash, "Could not parse any valid match rows from Match History.");
        }

        Optional<ParsedHistoryRow> bestMatch = selectBestMatchingRow(rows, homeHandle, awayHandle, matchStartTime);
        if (bestMatch.isEmpty()) {
            return invalid(
                    historyHash,
                    fullTimeHash,
                    "No Match History entry matched both players and the 30-minute match timeframe."
            );
        }

        ParsedHistoryRow chosen = bestMatch.get();
        int homeScore;
        int awayScore;

        boolean leftIsHome = matchesHandle(chosen.leftHandle(), homeHandle)
                || (chosen.leftHandle().isBlank() && matchesHandle(chosen.rawBlock(), homeHandle));
        boolean rightIsAway = matchesHandle(chosen.rightHandle(), awayHandle)
                || (chosen.rightHandle().isBlank() && matchesHandle(chosen.rawBlock(), awayHandle));
        boolean leftIsAway = matchesHandle(chosen.leftHandle(), awayHandle)
                || (chosen.leftHandle().isBlank() && matchesHandle(chosen.rawBlock(), awayHandle));
        boolean rightIsHome = matchesHandle(chosen.rightHandle(), homeHandle)
                || (chosen.rightHandle().isBlank() && matchesHandle(chosen.rawBlock(), homeHandle));

        if (leftIsHome && rightIsAway) {
            homeScore = chosen.leftScore();
            awayScore = chosen.rightScore();
        } else if (leftIsAway && rightIsHome) {
            homeScore = chosen.rightScore();
            awayScore = chosen.leftScore();
        } else {
            return invalid(historyHash, fullTimeHash, "Player handles on the matched row do not align with fixture.");
        }

        return new VerificationResult(
                true,
                null,
                historyImage.getWidth(),
                historyImage.getHeight(),
                historyHash,
                fullTimeHash,
                fullTimeWidth,
                fullTimeHeight,
                homeScore,
                awayScore,
                chosen.playedAt(),
                fullTimeConfirmed
        );
    }

    private List<ParsedHistoryRow> extractHistoryRows(String ocrText) {
        if (ocrText == null || ocrText.isBlank()) {
            return List.of();
        }

        String[] lines = ocrText.split("\\R+");
        List<ParsedHistoryRow> parsed = new ArrayList<>();

        LocalDateTime currentTimestamp = null;
        StringBuilder currentBlock = new StringBuilder();

        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;

            Matcher tsMatcher = TIMESTAMP_PATTERN.matcher(line);
            if (tsMatcher.find()) {
                if (currentBlock.length() > 0) {
                    tryParseBlock(currentTimestamp, currentBlock.toString()).ifPresent(parsed::add);
                    currentBlock.setLength(0);
                }
                currentTimestamp = parseTimestampSafe(tsMatcher.group(1));
            }
            currentBlock.append(line).append('\n');
        }

        if (currentBlock.length() > 0) {
            tryParseBlock(currentTimestamp, currentBlock.toString()).ifPresent(parsed::add);
        }

        return parsed;
    }

    private Optional<ParsedHistoryRow> tryParseBlock(LocalDateTime timestamp, String block) {
        String withoutTimestamps = FULL_TIMESTAMP_PATTERN.matcher(block).replaceAll(" ");
        withoutTimestamps = TIME_ONLY_PATTERN.matcher(withoutTimestamps).replaceAll(" ");

        Matcher scoreMatcher = SCORE_PAIR_PATTERN.matcher(withoutTimestamps);
        if (!scoreMatcher.find()) {
            return Optional.empty();
        }

        Integer leftScore = parseStrictIntegerScore(scoreMatcher.group(1));
        Integer rightScore = parseStrictIntegerScore(scoreMatcher.group(2));
        if (leftScore == null || rightScore == null) {
            return Optional.empty();
        }

        List<String> tokens = new ArrayList<>();
        for (String part : block.split("[\\s|]+")) {
            String cleaned = part.replaceAll("^[^A-Za-z0-9_]+|[^A-Za-z0-9_]+$", "");
            if (cleaned.length() >= 3 && !cleaned.matches("\\d+")) {
                tokens.add(cleaned);
            }
        }

        String leftHandle = tokens.size() >= 2 ? tokens.get(tokens.size() - 2) : "";
        String rightHandle = tokens.size() >= 1 ? tokens.get(tokens.size() - 1) : "";

        return Optional.of(new ParsedHistoryRow(
                timestamp,
                leftHandle,
                rightHandle,
                leftScore,
                rightScore,
                block
        ));
    }

    private Optional<ParsedHistoryRow> selectBestMatchingRow(
            List<ParsedHistoryRow> rows,
            String homeHandle,
            String awayHandle,
            LocalDateTime matchStartTime
    ) {
        return rows.stream()
                .filter(r -> {
                    String block = r.rawBlock() != null ? r.rawBlock() : "";
                    boolean homePresent = matchesHandle(r.leftHandle(), homeHandle)
                            || matchesHandle(r.rightHandle(), homeHandle)
                            || matchesHandle(block, homeHandle);
                    boolean awayPresent = matchesHandle(r.leftHandle(), awayHandle)
                            || matchesHandle(r.rightHandle(), awayHandle)
                            || matchesHandle(block, awayHandle);

                    if (!homePresent || !awayPresent) {
                        log.debug("Row rejected (handles missing): home={}, away={}, block={}",
                                homePresent, awayPresent, block.replace('\n', ' '));
                        return false;
                    }
                    if (matchStartTime == null || r.playedAt() == null) return true;

                    long minutesDiff = Duration.between(matchStartTime.minusMinutes(15), r.playedAt()).toMinutes();
                    boolean inWindow = minutesDiff >= 0 && minutesDiff <= 60;
                    log.info("Evaluating row playedAt={}, left={}, right={}, scores={}-{}, homePresent={}, awayPresent={}, minutesDiff={}, inWindow={}",
                            r.playedAt(), r.leftHandle(), r.rightHandle(), r.leftScore(), r.rightScore(),
                            homePresent, awayPresent, minutesDiff, inWindow);

                    if (!inWindow) {
                        log.info("Row outside window: playedAt={}, matchStartTime={}, minutesDiffFromWindowStart={}",
                                r.playedAt(), matchStartTime, minutesDiff);
                    }
                    return inWindow;
                })
                .max(Comparator.comparing(
                        ParsedHistoryRow::playedAt,
                        Comparator.nullsFirst(Comparator.naturalOrder())
                ));
    }

    private boolean matchesHandle(String candidate, String expected) {
        if (candidate == null || expected == null || candidate.isBlank() || expected.isBlank()) {
            return false;
        }
        String a = candidate.toLowerCase(Locale.ROOT);
        String b = expected.toLowerCase(Locale.ROOT);
        return a.equals(b) || a.contains(b) || b.contains(a);
    }

    private LocalDateTime parseTimestampSafe(String value) {
        if (value == null || value.isBlank()) return null;
        String normalized = value.trim().replaceAll("\\s+", " ");
        for (DateTimeFormatter fmt : HISTORY_DATE_FORMATS) {
            try {
                return LocalDateTime.parse(normalized, fmt);
            } catch (DateTimeParseException ignored) {
            }
        }
        return null;
    }

    private BufferedImage preprocessDarkCardForOcr(BufferedImage source, int scale) {
        int newW = source.getWidth() * scale;
        int newH = source.getHeight() * scale;

        BufferedImage scaled = new BufferedImage(newW, newH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2d = scaled.createGraphics();
        g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g2d.drawImage(source, 0, 0, newW, newH, null);
        g2d.dispose();

        BufferedImage processed = new BufferedImage(newW, newH, BufferedImage.TYPE_BYTE_GRAY);
        for (int y = 0; y < newH; y++) {
            for (int x = 0; x < newW; x++) {
                int rgb = scaled.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                int lum = (r + g + b) / 3;
                int out = lum > 110 ? 20 : 240;
                int grayRgb = (out << 16) | (out << 8) | out;
                processed.setRGB(x, y, grayRgb);
            }
        }
        return processed;
    }

    private String runOcr(BufferedImage image) throws TesseractException {
        return tesseract.doOCR(image);
    }

    private boolean hasValidScreenshotDimensions(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        if (w < 480 || h < 480) return false;
        double ratio = (double) Math.max(w, h) / (double) Math.min(w, h);
        return ratio >= 1.2 && ratio <= 2.8;
    }

    private String extractExtension(String filename) {
        if (filename == null) return "";
        int idx = filename.lastIndexOf('.');
        if (idx < 0 || idx == filename.length() - 1) return "";
        return filename.substring(idx + 1).toLowerCase(Locale.ROOT);
    }

    private String sha256(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(bytes);
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to compute SHA-256 hash", e);
        }
    }

    private VerificationResult invalid(String historyHash, String fullTimeHash, String reason) {
        return new VerificationResult(
                false,
                reason,
                null,
                null,
                historyHash,
                fullTimeHash,
                null,
                null,
                null,
                null,
                null,
                false
        );
    }
}