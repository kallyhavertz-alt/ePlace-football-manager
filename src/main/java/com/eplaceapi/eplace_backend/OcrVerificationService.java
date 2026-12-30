package com.eplaceapi.eplace_backend;

import lombok.extern.slf4j.Slf4j;
import net.sourceforge.tess4j.ITessAPI;
import net.sourceforge.tess4j.Tesseract;
import net.sourceforge.tess4j.TesseractException;
import net.sourceforge.tess4j.Word;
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
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Service
public class OcrVerificationService {

    private static final int MIN_DIMENSION_PX = 480;
    private static final int WINDOW_BEFORE_MINUTES = 15;
    private static final int WINDOW_AFTER_MINUTES = 60;
    private static final int MIN_HANDLE_LEN = 3;
    private static final float LOW_CONFIDENCE_THRESHOLD = 45f;

    private static final int NORMAL_SCALE = 2;
    private static final int INVERTED_SCALE = 3;
    private static final int SCORE_BOX_MAX_GOALS = 30;
    private static final int SCORE_BOX_PAD_PX = 24;

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("png", "jpg", "jpeg");
    private static final Set<String> AUTO_DISQUALIFY_KEYWORDS = Set.of(
            "download", "gemini", "chatgpt", "gpt", "openai", "midjourney",
            "dalle", "dall-e", "firefly", "aigen", "ai_gen", "generated",
            "photoshop", "canva", "picsart", "snapseed", "remini", "facetune", "gimp"
    );
    // Kept as warning-only (remove from here and add above if you want WhatsApp auto-penalized too)
    private static final Set<String> WARN_ONLY_KEYWORDS = Set.of("whatsapp");
    private static final Set<String> UI_NOISE_TOKENS = Set.of(
            "back", "switch", "info", "match", "history", "full", "time", "pk"
    );

    private static final Pattern FLEX_TIMESTAMP_PATTERN =
            Pattern.compile("\\b(\\d{1,2})[/.,\\-lI|](\\d{1,2})[/.,\\-lI|](\\d{4})\\s+(\\d{1,2})[:.;](\\d{2})\\b");

    private static final Pattern STRICT_SCORE_PAIR =
            Pattern.compile("(?<!\\d)(\\d{1,2})\\s*-\\s*(\\d{1,2})(?!\\d)");

    private static final Pattern FLEX_SCORE_PAIR =
            Pattern.compile("([0-9OoQqDdIiLl|SsBbZzGgTt]{1,2})\\s*[-–—:~_]+\\s*([0-9OoQqDdIiLl|SsBbZzGgTt]{1,2})");

    private static final DateTimeFormatter DMY_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final DateTimeFormatter MDY_FORMAT = DateTimeFormatter.ofPattern("MM/dd/yyyy HH:mm");
    private static final DateTimeFormatter LOG_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final Tesseract tesseract;
    private final Object ocrLock = new Object();

    public OcrVerificationService(Tesseract tesseract) {
        this.tesseract = tesseract;
    }


    public enum ResultDot {
        GREEN, RED, WHITE_GREY, UNKNOWN
    }

    public record CardDots(
            ResultDot leftDot,
            ResultDot rightDot,
            String expectedSummary,
            boolean matchesScore,
            String summary
    ) {}

    // ---- In-memory TSV structures ----

    public record TsvWord(
            String text,
            int x,
            int y,
            int width,
            int height,
            float confidence,
            String pass
    ) {
        int centerX() { return x + width / 2; }
        int centerY() { return y + height / 2; }
        int bottom() { return y + height; }
    }

    public record TsvLine(
            int top,
            int bottom,
            int centerY,
            List<TsvWord> words
    ) {
        String joinedText() {
            StringBuilder sb = new StringBuilder();
            for (TsvWord w : words) {
                if (!sb.isEmpty()) sb.append(' ');
                sb.append(w.text());
            }
            return sb.toString();
        }
    }

    public record NormalizedCard(
            LocalDateTime playedAt,
            String leftHandle,
            String rightHandle,
            String leftTeam,
            String rightTeam,
            Integer leftScore,
            Integer rightScore,
            String scoreSource,
            float avgConfidence,
            ResultDot leftDot,
            ResultDot rightDot
    ) {
        String toTsvRow() {
            return String.format(
                    Locale.ROOT,
                    "%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%.1f\t%s\t%s",
                    playedAt != null ? playedAt : "UNKNOWN",
                    leftTeam != null && !leftTeam.isBlank() ? leftTeam : "-",
                    rightTeam != null && !rightTeam.isBlank() ? rightTeam : "-",
                    leftHandle != null && !leftHandle.isBlank() ? leftHandle : "-",
                    rightHandle != null && !rightHandle.isBlank() ? rightHandle : "-",
                    leftScore != null ? leftScore : "?",
                    rightScore != null ? rightScore : "?",
                    scoreSource,
                    avgConfidence,
                    leftDot != null ? leftDot.name() : "UNKNOWN",
                    rightDot != null ? rightDot.name() : "UNKNOWN"
            );
        }
    }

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
            boolean fullTimeLabelConfirmed,
            String failureCode,
            String historyFilename,
            String historyExtension,
            String fullTimeFilename,
            String fullTimeExtension,
            String warningFlags,
            String tsvExtract,
            String matchedTeams,
            String matchedDots
    ) {}

    // ---- Internal diagnostic context ----

    private static class ProofContext {
        String historyFilename;
        String historyExt = "";
        Integer histW;
        Integer histH;
        String historyHash;

        String ftFilename;
        String ftExt = "";
        Integer ftW;
        Integer ftH;
        String ftHash;

        String tsvExtract = "";
        final Set<String> warningFlags = new LinkedHashSet<>();
        LocalDateTime matchedPlayedAt;
        String matchedTeams = "";
        String matchedDots = "";

        String joinedWarnings() {
            return String.join(",", warningFlags);
        }
    }

    // ---- Public score helpers (kept compatible with callers/tests) ----

    public String normalizeScoreDigits(String rawToken) {
        if (rawToken == null) return "";
        StringBuilder sb = new StringBuilder(rawToken.length());
        for (int i = 0; i < rawToken.length(); i++) {
            char c = rawToken.charAt(i);
            switch (c) {
                case 'O', 'o', 'Q', 'q', 'D' -> sb.append('0');
                case 'I', 'i', 'l', 'L', '|', '!', ']', '[' -> sb.append('1');
                case 'Z', 'z' -> sb.append('2');
                case 'S', 's', '$' -> sb.append('5');
                case 'G', 'g', 'b' -> sb.append('6');
                case 'T' -> sb.append('7');
                case 'B' -> sb.append('8');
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
        if (rawToken == null || rawToken.isBlank()) return null;
        String trimmed = rawToken.trim().replaceAll("^[_\\]\\[!.,]+|[_\\]\\[!.,]+$", "");
        if (trimmed.isEmpty()) return null;

        if (trimmed.length() == 2) {
            char c0 = trimmed.charAt(0);
            char c1 = trimmed.charAt(1);
            boolean d0 = Character.isDigit(c0);
            boolean d1 = Character.isDigit(c1);
            if (d0 && (c1 == '|' || ((c1 == 'I' || c1 == 'i' || c1 == 'l' || c1 == 'L') && c0 != '1'))) {
                return c0 - '0';
            }
            if (d1 && c0 == '|') {
                return c1 - '0';
            }
        }

        String digitsOnly = normalizeScoreDigits(trimmed);
        if (digitsOnly.isEmpty() || digitsOnly.length() > 2) return null;
        try {
            int val = Integer.parseInt(digitsOnly);
            return (val >= 0 && val <= 99) ? val : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    // ---- Main verification entry point ----

    public VerificationResult verifyMatchProof(
            MultipartFile historyFile,
            MultipartFile fullTimeFile,
            String homeHandle,
            String awayHandle,
            LocalDateTime matchStartTime
    ) {
        ProofContext ctx = new ProofContext();

        String deferredFailCode = null;
        String deferredFailReason = null;

        // Pre-read Full Time file metadata + magic bytes so admin evidence is complete even if History fails
        byte[] ftBytes = null;
        String ftClaimedExt = "";
        String ftRealExt = "";
        if (fullTimeFile != null && !fullTimeFile.isEmpty()) {
            ctx.ftFilename = sanitizeFilename(fullTimeFile.getOriginalFilename());
            ftClaimedExt = extractExtension(ctx.ftFilename);
            addFilenameWarnings(ctx.ftFilename, "FT_", ctx.warningFlags);
            try {
                ftBytes = fullTimeFile.getBytes();
                ctx.ftHash = sha256(ftBytes);
                ftRealExt = detectRealExtension(ftBytes);
                ctx.ftExt = formatExtensionDiagnostic(ftClaimedExt, ftRealExt, "FT_", ctx.warningFlags);
            } catch (IOException e) {
                ctx.ftExt = ftClaimedExt;
                logAudit("FT_READ_ERROR", ctx, homeHandle, awayHandle, e.getMessage());
            }
        }

        if (historyFile == null || historyFile.isEmpty()) {
            logAudit("INPUT_MISSING", ctx, homeHandle, awayHandle, "historyFile empty");
            return invalid(ctx, "INPUT_MISSING", "Match History screenshot is required.");
        }

        ctx.historyFilename = sanitizeFilename(historyFile.getOriginalFilename());
        String histClaimedExt = extractExtension(ctx.historyFilename);
        addFilenameWarnings(ctx.historyFilename, "", ctx.warningFlags);

        byte[] historyBytes;
        try {
            historyBytes = historyFile.getBytes();
            ctx.historyHash = sha256(historyBytes);
        } catch (IOException e) {
            ctx.historyExt = histClaimedExt;
            logAudit("READ_ERROR", ctx, homeHandle, awayHandle, e.getMessage());
            return invalid(ctx, "READ_ERROR", "Unable to read Match History image.");
        }

        String histRealExt = detectRealExtension(historyBytes);
        ctx.historyExt = formatExtensionDiagnostic(histClaimedExt, histRealExt, "", ctx.warningFlags);
        String effectiveHistExt = !histRealExt.isEmpty() ? histRealExt : histClaimedExt;

        if (!ALLOWED_EXTENSIONS.contains(effectiveHistExt)) {
            logAudit("EXT_INVALID", ctx, homeHandle, awayHandle,
                    "claimed=" + histClaimedExt + " real=" + histRealExt);
            return invalid(ctx, "EXT_INVALID",
                    "Match History file must be a genuine PNG or JPG/JPEG screenshot (detected: '"
                            + ctx.historyExt + "').");
        }

        if (containsAutoDisqualifyKeyword(ctx.historyFilename)) {
            deferredFailCode = "SUSPICIOUS_FILENAME";
            deferredFailReason = "Match History filename indicates downloaded/AI/edited image: '" + ctx.historyFilename + "'.";
            logAudit("SUSPICIOUS_FILENAME", ctx, homeHandle, awayHandle, "filename=" + ctx.historyFilename);
        }

        BufferedImage historyImage;
        try {
            historyImage = ImageIO.read(new ByteArrayInputStream(historyBytes));
        } catch (IOException e) {
            logAudit("READ_ERROR", ctx, homeHandle, awayHandle, e.getMessage());
            return invalid(ctx, "READ_ERROR", "Unable to decode Match History image.");
        }

        ctx.histW = historyImage != null ? historyImage.getWidth() : null;
        ctx.histH = historyImage != null ? historyImage.getHeight() : null;

        if (historyImage == null || !hasValidScreenshotDimensions(historyImage)) {
            logAudit("DIM_INVALID", ctx, homeHandle, awayHandle, "dims=" + ctx.histW + "x" + ctx.histH);
            return invalid(ctx, "DIM_INVALID",
                    "Match History image failed dimension or format checks (" + ctx.histW + "x" + ctx.histH + ").");
        }

        // Optional Full Time screenshot check
        boolean fullTimeConfirmed = false;
        if (fullTimeFile != null && !fullTimeFile.isEmpty()) {
            if (ftBytes == null) {
                return invalid(ctx, "FT_OCR_ERROR", "Unable to read Full Time screenshot.");
            }

            String effectiveFtExt = !ftRealExt.isEmpty() ? ftRealExt : ftClaimedExt;
            if (!ALLOWED_EXTENSIONS.contains(effectiveFtExt)) {
                logAudit("FT_EXT_INVALID", ctx, homeHandle, awayHandle,
                        "claimed=" + ftClaimedExt + " real=" + ftRealExt);
                return invalid(ctx, "FT_EXT_INVALID",
                        "Full Time screenshot must be a genuine PNG or JPG/JPEG image (detected: '"
                                + ctx.ftExt + "').");
            }

            if (containsAutoDisqualifyKeyword(ctx.ftFilename)) {
                if (deferredFailCode == null) {
                    deferredFailCode = "SUSPICIOUS_FILENAME";
                    deferredFailReason = "Full Time filename indicates downloaded/AI/edited image: '" + ctx.ftFilename + "'.";
                }
                logAudit("SUSPICIOUS_FILENAME", ctx, homeHandle, awayHandle, "ftFilename=" + ctx.ftFilename);
            }

            try {
                BufferedImage ftImage = ImageIO.read(new ByteArrayInputStream(ftBytes));
                ctx.ftW = ftImage != null ? ftImage.getWidth() : null;
                ctx.ftH = ftImage != null ? ftImage.getHeight() : null;
                if (ftImage == null || !hasValidScreenshotDimensions(ftImage)) {
                    logAudit("FT_DIM_INVALID", ctx, homeHandle, awayHandle, "ftDims=" + ctx.ftW + "x" + ctx.ftH);
                    return invalid(ctx, "FT_DIM_INVALID",
                            "Full Time screenshot failed dimension or format checks (" + ctx.ftW + "x" + ctx.ftH + ").");
                }
                BufferedImage topBanner = ftImage.getSubimage(
                        0, 0, ftImage.getWidth(), Math.max(1, (int) (ftImage.getHeight() * 0.28))
                );
                String ftText = runOcr(preprocessContrast(topBanner, 2, false));
                fullTimeConfirmed = ftText.toLowerCase(Locale.ROOT).contains("full time");
                if (!fullTimeConfirmed) {
                    logAudit("FT_LABEL_MISSING", ctx, homeHandle, awayHandle, "no full time label");
                    return invalid(ctx, "FT_LABEL_MISSING",
                            "Full Time label was not detected on the score screenshot.");
                }
            } catch (IOException | TesseractException e) {
                logAudit("FT_OCR_ERROR", ctx, homeHandle, awayHandle, e.getMessage());
                return invalid(ctx, "FT_OCR_ERROR", "Failed to verify Full Time screenshot via OCR.");
            }
        }

        // ---- Step 1: Extract structured TSV word boxes into shared cardsRegion coordinates ----
        BufferedImage cardsRegion = cropHistoryCardsRegion(historyImage);
        BufferedImage normalImg = preprocessContrast(cardsRegion, NORMAL_SCALE, false);
        BufferedImage invertedImg = preprocessContrast(cardsRegion, INVERTED_SCALE, true);

        List<TsvWord> normalWords;
        List<TsvWord> invertedWords;
        try {
            normalWords = extractWordsAsTsv(normalImg, NORMAL_SCALE, "NORMAL");
            invertedWords = extractWordsAsTsv(invertedImg, INVERTED_SCALE, "INVERTED");
        } catch (Exception e) {
            logAudit("TSV_EXTRACT_ERROR", ctx, homeHandle, awayHandle, e.getMessage());
            return invalid(ctx, "TSV_EXTRACT_ERROR", "OCR engine failed while extracting Match History data.");
        }

        // ---- Step 2: Cluster words into horizontal rows & build normalized TSV cards ----
        List<NormalizedCard> cards = buildNormalizedCards(
                cardsRegion,
                normalWords,
                invertedWords,
                matchStartTime,
                ctx.historyHash
        );

        ctx.tsvExtract = formatTsvTable(cards);
        logTsvTable(ctx.historyHash, homeHandle, awayHandle, matchStartTime, ctx.tsvExtract, cards.size());

        // Flag blurry / low-confidence screenshots
        float bestCardConf = cards.stream()
                .map(NormalizedCard::avgConfidence)
                .max(Float::compare)
                .orElse(0f);
        if (cards.isEmpty() || bestCardConf < LOW_CONFIDENCE_THRESHOLD) {
            ctx.warningFlags.add("LOW_OCR_CONFIDENCE");
        }

        if (cards.isEmpty()) {
            logAudit("NO_CARDS", ctx, homeHandle, awayHandle, "0 TSV cards extracted");
            return invalid(ctx, "NO_CARDS",
                    "Could not parse any valid match cards from Match History (image may be blurry or cropped).");
        }

        // ---- Step 3: Direct normalized comparison (handles + timestamp + left/right side) ----
        MatchSearchResult search = searchMatchingCard(cards, homeHandle, awayHandle, matchStartTime, ctx.historyHash);
        if (search.match().isEmpty()) {
            if (search.sawNegativePlayTime()) {
                ctx.matchedPlayedAt = search.negativePlayedAt();
                ctx.matchedTeams = search.negativeTeams();
                String playedStr = ctx.matchedPlayedAt != null
                        ? ctx.matchedPlayedAt.format(LOG_TIME_FORMAT) : "unknown";
                String joinedStr = matchStartTime != null
                        ? matchStartTime.format(LOG_TIME_FORMAT) : "unknown";
                String reason = "Negative play time: TSV match time (" + playedStr
                        + ") is BEFORE players joined (" + joinedStr + ").";
                logAudit("NEGATIVE_PLAY_TIME", ctx, homeHandle, awayHandle, reason);
                return invalid(ctx, "NEGATIVE_PLAY_TIME", reason);
            }

            if (search.sawHandleMatchOutOfWindow()) {
                ctx.matchedPlayedAt = search.outOfWindowPlayedAt();
                ctx.matchedTeams = search.outOfWindowTeams();
                String windowMsg = matchStartTime != null
                        ? String.format("allowed %s to %s",
                        matchStartTime.format(LOG_TIME_FORMAT),
                        matchStartTime.plusMinutes(WINDOW_AFTER_MINUTES).format(LOG_TIME_FORMAT))
                        : "outside allowed match window";
                String playedStr = ctx.matchedPlayedAt != null
                        ? ctx.matchedPlayedAt.format(LOG_TIME_FORMAT) : "unknown";
                String reason = "Time mismatch: matched players' card played at " + playedStr + " (" + windowMsg + ").";
                logAudit("TIME_MISMATCH", ctx, homeHandle, awayHandle, reason);
                return invalid(ctx, "TIME_MISMATCH", reason);
            }

            String reason = "Player handle mismatch: no Match History entry matched '"
                    + homeHandle + "' vs '" + awayHandle + "'.";
            logAudit("HANDLE_MISMATCH", ctx, homeHandle, awayHandle, reason);
            return invalid(ctx, "HANDLE_MISMATCH", reason);
        }

        MatchCandidate matched = search.match().get();
        NormalizedCard card = matched.card();
        ctx.matchedPlayedAt = card.playedAt();
        ctx.matchedTeams = formatTeams(card.leftTeam(), card.rightTeam());



        if (card.avgConfidence() < LOW_CONFIDENCE_THRESHOLD) {
            ctx.warningFlags.add("LOW_OCR_CONFIDENCE");
        }

        if (card.leftScore() == null || card.rightScore() == null) {
            ctx.warningFlags.add("BLURRED_OR_UNREADABLE_SCORE");
            logAudit("SCORE_UNREADABLE", ctx, homeHandle, awayHandle, "tsv=" + card.toTsvRow());
            return invalid(ctx, "SCORE_UNREADABLE",
                    "Matched the match card, but could not clearly read the score. Please upload a clearer screenshot.");
        }

        int homeScore = matched.homeOnLeft() ? card.leftScore() : card.rightScore();
        int awayScore = matched.homeOnLeft() ? card.rightScore() : card.leftScore();
        String orderUsed = matched.homeOnLeft() ? "TSV_HOME_LEFT_AWAY_RIGHT" : "TSV_AWAY_LEFT_HOME_RIGHT";

        CardDots dotCheck = evaluateCardDots(card.leftDot(), card.rightDot(), card.leftScore(), card.rightScore(), matched.homeOnLeft());
        ctx.matchedDots = dotCheck.summary();

        if (!dotCheck.matchesScore()) {
            ctx.warningFlags.add("DOT_SCORE_MISMATCH");
        }

        log.info("[OCR_AUDIT] stage=VERIFIED hash={} order={} scoreSource={} home={} away={} tsvRow=[{}] resolvedScore={}-{} dots=[{}] warnings={}",
                shortHash(ctx.historyHash), orderUsed, card.scoreSource(), homeHandle, awayHandle,
                card.toTsvRow().replace('\t', '|'), homeScore, awayScore, ctx.matchedDots, ctx.joinedWarnings());

        if (deferredFailCode != null) {
            return invalidWithExtractedData(ctx, deferredFailCode, deferredFailReason, homeScore, awayScore, fullTimeConfirmed);
        }

        return new VerificationResult(
                true,
                null,
                ctx.histW,
                ctx.histH,
                ctx.historyHash,
                ctx.ftHash,
                ctx.ftW,
                ctx.ftH,
                homeScore,
                awayScore,
                card.playedAt(),
                fullTimeConfirmed,
                null,
                ctx.historyFilename,
                ctx.historyExt,
                ctx.ftFilename,
                ctx.ftExt,
                ctx.joinedWarnings(),
                ctx.tsvExtract,
                ctx.matchedTeams,
                ctx.matchedDots
        );
    }

    // ---- Step 1: Tess4J in-memory TSV word extraction ----

    private List<TsvWord> extractWordsAsTsv(BufferedImage scaledImage, int scale, String pass) {
        List<Word> raw;
        synchronized (ocrLock) {
            tesseract.setPageSegMode(3); // PSM_AUTO
            raw = tesseract.getWords(scaledImage, ITessAPI.TessPageIteratorLevel.RIL_WORD);
        }
        if (raw == null || raw.isEmpty()) return List.of();

        List<TsvWord> words = new ArrayList<>(raw.size());
        for (Word w : raw) {
            String text = w.getText() == null ? "" : w.getText().trim();
            Rectangle box = w.getBoundingBox();
            if (text.isEmpty() || box == null || box.width <= 0 || box.height <= 0) continue;

            int x = Math.max(0, Math.round(box.x / (float) scale));
            int y = Math.max(0, Math.round(box.y / (float) scale));
            int width = Math.max(1, Math.round(box.width / (float) scale));
            int height = Math.max(1, Math.round(box.height / (float) scale));

            words.add(new TsvWord(text, x, y, width, height, w.getConfidence(), pass));
        }
        return words;
    }

    // ---- Step 2: Row clustering by Y & zone extraction by X ----

    private List<TsvLine> clusterIntoLines(List<TsvWord> words, int yTolerancePx) {
        if (words == null || words.isEmpty()) return List.of();

        List<TsvWord> sorted = new ArrayList<>(words);
        sorted.sort(Comparator.comparingInt(TsvWord::centerY).thenComparingInt(TsvWord::x));

        List<TsvLine> lines = new ArrayList<>();
        List<TsvWord> bucket = new ArrayList<>();
        int sumY = 0;

        for (TsvWord w : sorted) {
            if (bucket.isEmpty()) {
                bucket.add(w);
                sumY = w.centerY();
                continue;
            }
            int avgY = sumY / bucket.size();
            if (Math.abs(w.centerY() - avgY) <= yTolerancePx) {
                bucket.add(w);
                sumY += w.centerY();
            } else {
                lines.add(finalizeLine(bucket));
                bucket = new ArrayList<>();
                bucket.add(w);
                sumY = w.centerY();
            }
        }
        if (!bucket.isEmpty()) {
            lines.add(finalizeLine(bucket));
        }
        return lines;
    }

    private TsvLine finalizeLine(List<TsvWord> bucket) {
        bucket.sort(Comparator.comparingInt(TsvWord::x));
        int top = Integer.MAX_VALUE;
        int bottom = Integer.MIN_VALUE;
        int sumY = 0;
        for (TsvWord w : bucket) {
            top = Math.min(top, w.y());
            bottom = Math.max(bottom, w.bottom());
            sumY += w.centerY();
        }
        return new TsvLine(top, bottom, sumY / bucket.size(), new ArrayList<>(bucket));
    }

    private List<NormalizedCard> buildNormalizedCards(
            BufferedImage cardsRegion,
            List<TsvWord> normalWords,
            List<TsvWord> invertedWords,
            LocalDateTime matchStartTime,
            String historyHash
    ) {
        int W = cardsRegion.getWidth();
        int H = cardsRegion.getHeight();
        int yTol = Math.max(10, (int) (H * 0.032));

        List<TsvLine> invLines = clusterIntoLines(invertedWords, yTol);

        List<Integer> tsIndices = new ArrayList<>();
        List<LocalDateTime> tsValues = new ArrayList<>();
        for (int i = 0; i < invLines.size(); i++) {
            LocalDateTime parsedTs = extractTimestampFromText(invLines.get(i).joinedText(), matchStartTime);
            if (parsedTs != null) {
                tsIndices.add(i);
                tsValues.add(parsedTs);
            }
        }

        List<NormalizedCard> cards = new ArrayList<>();
        for (int k = 0; k < tsIndices.size(); k++) {
            int tsIdx = tsIndices.get(k);
            LocalDateTime playedAt = tsValues.get(k);

            int nextCardTop = (k + 1 < tsIndices.size())
                    ? invLines.get(tsIndices.get(k + 1)).top() - 2
                    : H;

            List<TsvLine> cardBody = new ArrayList<>();
            for (int j = tsIdx + 1; j < invLines.size(); j++) {
                TsvLine candidate = invLines.get(j);
                if (candidate.centerY() >= nextCardTop) break;
                if (hasUsefulContent(candidate)) {
                    cardBody.add(candidate);
                }
            }
            if (cardBody.isEmpty()) continue;

            TsvLine scoreLine = cardBody.get(0);
            TsvLine handleLine = cardBody.size() >= 2 ? cardBody.get(1) : null;

            String leftTeam = joinZoneText(scoreLine.words(), (int) (W * 0.18), (int) (W * 0.44), false);
            String rightTeam = joinZoneText(scoreLine.words(), (int) (W * 0.56), (int) (W * 0.82), false);

            String leftHandle = "";
            String rightHandle = "";
            float confSum = 0f;
            int confCount = 0;
            if (handleLine != null) {
                leftHandle = joinZoneText(handleLine.words(), (int) (W * 0.18), (int) (W * 0.50), true);
                rightHandle = joinZoneText(handleLine.words(), (int) (W * 0.50), (int) (W * 0.82), true);
                for (TsvWord w : handleLine.words()) {
                    if (w.centerX() >= W * 0.18 && w.centerX() <= W * 0.82) {
                        confSum += w.confidence();
                        confCount++;
                    }
                }
            }

            ScoreExtract score = extractCenterScore(
                    cardsRegion,
                    scoreLine,
                    normalWords,
                    invertedWords,
                    W,
                    H,
                    historyHash,
                    playedAt
            );

            TsvLine tsLine = invLines.get(tsIdx);
            ResultDot[] dots = detectCardDots(cardsRegion, tsLine, W, H);


            float avgConf = confCount > 0 ? (confSum / confCount) : 0f;
            cards.add(new NormalizedCard(
                    playedAt,
                    leftHandle,
                    rightHandle,
                    leftTeam,
                    rightTeam,
                    score.leftScore(),
                    score.rightScore(),
                    score.source(),
                    avgConf,
                    dots[0],
                    dots[1]
            ));
        }
        return cards;
    }

    private boolean hasUsefulContent(TsvLine line) {
        for (TsvWord w : line.words()) {
            String cleaned = w.text().replaceAll("[^A-Za-z0-9]", "");
            if (!cleaned.isEmpty()) return true;
        }
        return false;
    }

    private String joinZoneText(List<TsvWord> words, int minX, int maxX, boolean compactHandle) {
        List<String> parts = new ArrayList<>();
        for (TsvWord w : words) {
            int cx = w.centerX();
            if (cx < minX || cx >= maxX) continue;
            if (w.confidence() < 20f) continue;

            String cleaned = w.text().replaceAll("^[^A-Za-z0-9_]+|[^A-Za-z0-9_]+$", "");
            if (cleaned.isEmpty()) continue;
            String lower = cleaned.toLowerCase(Locale.ROOT);
            if (UI_NOISE_TOKENS.contains(lower)) continue;
            if (compactHandle && cleaned.matches("\\d+")) continue;
            parts.add(cleaned);
        }
        if (parts.isEmpty()) return "";
        return compactHandle ? String.join("", parts) : String.join(" ", parts);
    }

    // ---- Center-zone score extraction ----

    private record ScoreExtract(Integer leftScore, Integer rightScore, String source) {}

    private ScoreExtract extractCenterScore(
            BufferedImage cardsRegion,
            TsvLine scoreLine,
            List<TsvWord> normalWords,
            List<TsvWord> invertedWords,
            int W,
            int H,
            String historyHash,
            LocalDateTime playedAt
    ) {
        int cropX = (int) (W * 0.44);
        int cropW = Math.min(W - cropX, (int) (W * 0.12));
        int cropY = Math.max(0, scoreLine.top() - 8);
        int cropH = Math.min(H - cropY, (scoreLine.bottom() - scoreLine.top()) + 16);

        int[] fromNormalWords = parseScoreFromZoneWords(normalWords, W, scoreLine.top() - 10, scoreLine.bottom() + 10);
        int[] fromInvWords = parseScoreFromZoneWords(invertedWords, W, scoreLine.top() - 10, scoreLine.bottom() + 10);

        int[] fromDarkOnWhite = null;
        int[] fromOtsu = null;
        int[] fromContrast = null;
        String darkOnWhiteText = "";
        String otsuText = "";
        String contrastText = "";

        if (cropW > 4 && cropH > 4) {
            try {
                BufferedImage scoreCrop = cardsRegion.getSubimage(cropX, cropY, cropW, cropH);
                BufferedImage darkOnWhiteCrop = preprocessContrastPadded(scoreCrop, 3, true, SCORE_BOX_PAD_PX);
                BufferedImage otsuCrop = preprocessOtsuBinarized(scoreCrop, 4, SCORE_BOX_PAD_PX);
                BufferedImage contrastCrop = preprocessContrastPadded(scoreCrop, 3, false, SCORE_BOX_PAD_PX);

                synchronized (ocrLock) {
                    tesseract.setVariable("tessedit_char_whitelist", "0123456789-");
                    tesseract.setPageSegMode(7); // PSM_SINGLE_LINE
                    try {
                        darkOnWhiteText = normalizeInline(tesseract.doOCR(darkOnWhiteCrop));
                        otsuText = normalizeInline(tesseract.doOCR(otsuCrop));
                        contrastText = normalizeInline(tesseract.doOCR(contrastCrop));
                    } finally {
                        tesseract.setVariable("tessedit_char_whitelist", "");
                        tesseract.setPageSegMode(3); // PSM_AUTO
                    }
                }

                fromDarkOnWhite = parseBoxScorePair(darkOnWhiteText);
                fromOtsu = parseBoxScorePair(otsuText);
                fromContrast = parseBoxScorePair(contrastText);
            } catch (Exception e) {
                log.warn("[OCR_AUDIT] stage=TSV_SCORE_ERR hash={} playedAt={} err={}",
                        shortHash(historyHash), playedAt, e.getMessage());
            }
        }

        return pickConsensusScore(
                historyHash,
                playedAt,
                fromNormalWords,
                fromDarkOnWhite,
                fromOtsu,
                fromContrast,
                fromInvWords,
                darkOnWhiteText,
                otsuText,
                contrastText
        );
    }

    private ScoreExtract pickConsensusScore(
            String historyHash,
            LocalDateTime playedAt,
            int[] normalWordsScore,
            int[] darkOnWhiteScore,
            int[] otsuScore,
            int[] contrastScore,
            int[] invWordsScore,
            String darkOnWhiteText,
            String otsuText,
            String contrastText
    ) {
        Map<String, String> votes = new LinkedHashMap<>();
        if (normalWordsScore != null) votes.put("TSV_NORMAL_WORDS", formatPair(normalWordsScore));
        if (darkOnWhiteScore != null) votes.put("TSV_BOX_DARK_ON_WHITE", formatPair(darkOnWhiteScore));
        if (otsuScore != null) votes.put("TSV_BOX_OTSU", formatPair(otsuScore));
        if (contrastScore != null) votes.put("TSV_BOX_CONTRAST", formatPair(contrastScore));
        if (invWordsScore != null) votes.put("TSV_INVERTED_WORDS", formatPair(invWordsScore));

        if (votes.isEmpty()) {
            log.info("[OCR_AUDIT] stage=TSV_SCORE_MISS hash={} playedAt={} darkOnWhite='{}' otsu='{}' contrast='{}'",
                    shortHash(historyHash), playedAt, darkOnWhiteText, otsuText, contrastText);
            return new ScoreExtract(null, null, "UNREADABLE");
        }

        Map<String, Integer> weights = new HashMap<>();
        Map<String, String> bestSourceByScore = new HashMap<>();

        for (Map.Entry<String, String> entry : votes.entrySet()) {
            String source = entry.getKey();
            String score = entry.getValue();
            int weight = switch (source) {
                case "TSV_NORMAL_WORDS" -> 4;
                case "TSV_BOX_DARK_ON_WHITE" -> 3;
                case "TSV_BOX_OTSU" -> 2;
                case "TSV_BOX_CONTRAST" -> 2;
                default -> 1;
            };
            weights.merge(score, weight, Integer::sum);
            bestSourceByScore.putIfAbsent(score, source);
        }

        String bestScore = null;
        int bestWeight = -1;
        for (Map.Entry<String, Integer> entry : weights.entrySet()) {
            String candidate = entry.getKey();
            int weight = entry.getValue();
            boolean better = weight > bestWeight
                    || (weight == bestWeight && bestScore != null && isOneForSevenResolution(bestScore, candidate));
            if (better) {
                bestScore = candidate;
                bestWeight = weight;
            }
        }

        String source = votes.size() > 1
                ? "CONSENSUS:" + bestSourceByScore.get(bestScore)
                : bestSourceByScore.get(bestScore);

        log.info("[OCR_AUDIT] stage=TSV_SCORE_VOTES hash={} playedAt={} chosen={} source={} votes={} rawBoxes=[dark='{}', otsu='{}', contrast='{}']",
                shortHash(historyHash), playedAt, bestScore, source, votes,
                darkOnWhiteText, otsuText, contrastText);

        String[] parts = bestScore.split("-");
        return new ScoreExtract(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), source);
    }

    private String formatPair(int[] pair) {
        return pair[0] + "-" + pair[1];
    }

    private boolean isOneForSevenResolution(String current, String candidate) {
        String[] c1 = current.split("-");
        String[] c2 = candidate.split("-");
        if (c1.length != 2 || c2.length != 2) return false;
        boolean changed = false;
        for (int i = 0; i < 2; i++) {
            if (c1[i].equals(c2[i])) continue;
            if (c1[i].equals("7") && c2[i].equals("1")) {
                changed = true;
            } else {
                return false;
            }
        }
        return changed;
    }

    private int[] parseBoxScorePair(String text) {
        if (text == null || text.isBlank()) return null;
        Matcher m = STRICT_SCORE_PAIR.matcher(text);
        if (!m.find()) return null;
        int left = Integer.parseInt(m.group(1));
        int right = Integer.parseInt(m.group(2));
        return (left >= 0 && left <= SCORE_BOX_MAX_GOALS && right >= 0 && right <= SCORE_BOX_MAX_GOALS)
                ? new int[]{left, right}
                : null;
    }

    private int[] parseScoreFromZoneWords(List<TsvWord> words, int W, int minY, int maxY) {
        if (words == null || words.isEmpty()) return null;
        int minX = (int) (W * 0.43);
        int maxX = (int) (W * 0.57);

        List<TsvWord> center = new ArrayList<>();
        for (TsvWord w : words) {
            if (w.centerX() >= minX && w.centerX() <= maxX
                    && w.centerY() >= minY && w.centerY() <= maxY) {
                center.add(w);
            }
        }
        if (center.isEmpty()) return null;
        center.sort(Comparator.comparingInt(TsvWord::x));

        StringBuilder joined = new StringBuilder();
        for (TsvWord w : center) {
            if (!joined.isEmpty()) joined.append(' ');
            joined.append(w.text());
        }

        String raw = joined.toString().replaceAll("[\\[\\]]+", "").trim();

        Matcher m = FLEX_SCORE_PAIR.matcher(raw);
        if (m.find()) {
            Integer left = parseStrictIntegerScore(m.group(1));
            Integer right = parseStrictIntegerScore(m.group(2));
            if (left != null && right != null && left <= SCORE_BOX_MAX_GOALS && right <= SCORE_BOX_MAX_GOALS) {
                return new int[]{left, right};
            }
        }

        List<Integer> nums = new ArrayList<>();
        for (TsvWord w : center) {
            Integer v = parseStrictIntegerScore(w.text());
            if (v != null && v <= SCORE_BOX_MAX_GOALS) nums.add(v);
        }
        if (nums.size() == 2) {
            return new int[]{nums.get(0), nums.get(1)};
        }
        return null;
    }

    // ---- Step 3: Direct comparison against normalized TSV cards ----

    private record MatchCandidate(NormalizedCard card, boolean homeOnLeft, int matchQuality) {}

    private record MatchSearchResult(
            Optional<MatchCandidate> match,
            boolean sawNegativePlayTime,
            LocalDateTime negativePlayedAt,
            String negativeTeams,
            boolean sawHandleMatchOutOfWindow,
            LocalDateTime outOfWindowPlayedAt,
            String outOfWindowTeams
    ) {}

    private MatchSearchResult searchMatchingCard(
            List<NormalizedCard> cards,
            String homeHandle,
            String awayHandle,
            LocalDateTime matchStartTime,
            String historyHash
    ) {
        String homeKey = normalizeCompareKey(homeHandle);
        String awayKey = normalizeCompareKey(awayHandle);

        boolean sawNegative = false;
        LocalDateTime negativeAt = null;
        String negativeTeams = "";
        boolean sawOutOfWindow = false;
        LocalDateTime outOfWindowAt = null;
        String outOfWindowTeams = "";
        List<MatchCandidate> matches = new ArrayList<>();

        LocalDateTime joinedFloor = matchStartTime != null
                ? matchStartTime.truncatedTo(ChronoUnit.MINUTES)
                : null;

        for (NormalizedCard card : cards) {
            String leftKey = normalizeCompareKey(card.leftHandle());
            String rightKey = normalizeCompareKey(card.rightHandle());

            int lh = scoreKeyMatch(leftKey, homeKey);
            int ra = scoreKeyMatch(rightKey, awayKey);
            int la = scoreKeyMatch(leftKey, awayKey);
            int rh = scoreKeyMatch(rightKey, homeKey);

            boolean normalOrder = lh > 0 && ra > 0;
            boolean flippedOrder = la > 0 && rh > 0;

            if (!normalOrder && !flippedOrder) {
                log.info("[OCR_AUDIT] stage=TSV_SKIP hash={} reason=HANDLE_MISMATCH tsv=[{}]",
                        shortHash(historyHash), card.toTsvRow().replace('\t', '|'));
                continue;
            }

            String teamsLabel = formatTeams(card.leftTeam(), card.rightTeam());

            if (joinedFloor != null && card.playedAt() != null) {
                // Strictly BEFORE players joined the match (minute precision) -> NEGATIVE_PLAY_TIME
                if (card.playedAt().isBefore(joinedFloor)) {
                    log.warn("[OCR_AUDIT] stage=TSV_NEGATIVE_TIME hash={} playedAt={} joinedAt={}",
                            shortHash(historyHash), card.playedAt(), joinedFloor);
                    sawNegative = true;
                    negativeAt = card.playedAt();
                    negativeTeams = teamsLabel;
                    continue;
                }

                long diffMin = Duration.between(joinedFloor, card.playedAt()).toMinutes();
                boolean inWindow = diffMin >= 0 && diffMin <= WINDOW_AFTER_MINUTES;
                log.info("[OCR_AUDIT] stage=TSV_TIME_CHECK hash={} playedAt={} joinedAt={} diffMin={} inWindow={}",
                        shortHash(historyHash), card.playedAt(), joinedFloor, diffMin, inWindow);
                if (!inWindow) {
                    sawOutOfWindow = true;
                    outOfWindowAt = card.playedAt();
                    outOfWindowTeams = teamsLabel;
                    continue;
                }
            }

            int normalScore = normalOrder ? (lh + ra) : -1;
            int flippedScore = flippedOrder ? (la + rh) : -1;
            matches.add(normalScore >= flippedScore
                    ? new MatchCandidate(card, true, normalScore)
                    : new MatchCandidate(card, false, flippedScore));
        }

        Optional<MatchCandidate> best = matches.stream()
                .max(Comparator
                        .comparing((MatchCandidate mc) -> mc.card().playedAt(), Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparingInt(MatchCandidate::matchQuality)
                        .thenComparing((MatchCandidate mc) -> mc.card().avgConfidence()));

        return new MatchSearchResult(
                best, sawNegative, negativeAt, negativeTeams,
                sawOutOfWindow, outOfWindowAt, outOfWindowTeams
        );
    }

    private String formatTeams(String left, String right) {
        String l = (left == null || left.isBlank()) ? "?" : left.trim();
        String r = (right == null || right.isBlank()) ? "?" : right.trim();
        return l + " vs " + r;
    }

    // ---- Timestamp normalization ----

    private LocalDateTime extractTimestampFromText(String lineText, LocalDateTime referenceStart) {
        if (lineText == null || lineText.isBlank()) return null;
        Matcher m = FLEX_TIMESTAMP_PATTERN.matcher(lineText);
        if (!m.find()) return null;

        try {
            int p1 = Integer.parseInt(m.group(1));
            int p2 = Integer.parseInt(m.group(2));
            String year = m.group(3);
            int hour = Integer.parseInt(m.group(4));
            String minute = m.group(5);
            if (hour < 0 || hour > 23) return null;

            String normalized = String.format(Locale.ROOT, "%02d/%02d/%s %02d:%s", p1, p2, year, hour, minute);

            LocalDateTime dmy = tryParseDate(normalized, DMY_FORMAT);
            LocalDateTime mdy = tryParseDate(normalized, MDY_FORMAT);

            if (dmy != null && mdy == null) return dmy;
            if (mdy != null && dmy == null) return mdy;
            if (dmy == null) return null;

            if (referenceStart != null) {
                long dmyDiff = Math.abs(Duration.between(referenceStart, dmy).toMinutes());
                long mdyDiff = Math.abs(Duration.between(referenceStart, mdy).toMinutes());
                return dmyDiff <= mdyDiff ? dmy : mdy;
            }
            return dmy;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private LocalDateTime tryParseDate(String text, DateTimeFormatter fmt) {
        try {
            return LocalDateTime.parse(text, fmt);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    // ---- Direct key normalization & comparison ----

    private String normalizeCompareKey(String raw) {
        if (raw == null) return "";
        return raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private int scoreKeyMatch(String candidateKey, String expectedKey) {
        if (candidateKey.length() < MIN_HANDLE_LEN || expectedKey.length() < MIN_HANDLE_LEN) return 0;
        if (candidateKey.equals(expectedKey)) return 3;
        if (candidateKey.contains(expectedKey) || expectedKey.contains(candidateKey)) return 2;
        int maxDist = expectedKey.length() >= 8 ? 2 : 1;
        return levenshteinDistance(candidateKey, expectedKey) <= maxDist ? 1 : 0;
    }

    private int levenshteinDistance(String s1, String s2) {
        int[] prev = new int[s2.length() + 1];
        for (int j = 0; j <= s2.length(); j++) prev[j] = j;
        for (int i = 1; i <= s1.length(); i++) {
            int[] curr = new int[s2.length() + 1];
            curr[0] = i;
            for (int j = 1; j <= s2.length(); j++) {
                int cost = s1.charAt(i - 1) == s2.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            prev = curr;
        }
        return prev[s2.length()];
    }

    // ---- Image preprocessing ----

    private BufferedImage cropHistoryCardsRegion(BufferedImage source) {
        int x = (int) (source.getWidth() * 0.10);
        int y = (int) (source.getHeight() * 0.16);
        int w = Math.min(source.getWidth() - x, (int) (source.getWidth() * 0.80));
        int h = Math.min(source.getHeight() - y, (int) (source.getHeight() * 0.72));
        return source.getSubimage(Math.max(0, x), Math.max(0, y), Math.max(1, w), Math.max(1, h));
    }

    private BufferedImage preprocessContrast(BufferedImage source, int scale, boolean invert) {
        int newW = source.getWidth() * scale;
        int newH = source.getHeight() * scale;

        BufferedImage scaled = new BufferedImage(newW, newH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2d = scaled.createGraphics();
        g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g2d.drawImage(source, 0, 0, newW, newH, null);
        g2d.dispose();

        BufferedImage gray = new BufferedImage(newW, newH, BufferedImage.TYPE_BYTE_GRAY);
        int minLum = 255;
        int maxLum = 0;
        int[] lums = new int[newW * newH];

        for (int i = 0; i < lums.length; i++) {
            int x = i % newW;
            int y = i / newW;
            int rgb = scaled.getRGB(x, y);
            int lum = (((rgb >> 16) & 0xFF) + ((rgb >> 8) & 0xFF) + (rgb & 0xFF)) / 3;
            lums[i] = lum;
            if (lum < minLum) minLum = lum;
            if (lum > maxLum) maxLum = lum;
        }

        int range = Math.max(1, maxLum - minLum);
        for (int i = 0; i < lums.length; i++) {
            int x = i % newW;
            int y = i / newW;
            int stretched = ((lums[i] - minLum) * 255) / range;
            int out = invert ? (255 - stretched) : stretched;
            out = Math.max(0, Math.min(255, out));
            int grayRgb = (out << 16) | (out << 8) | out;
            gray.setRGB(x, y, grayRgb);
        }
        return gray;
    }

    private BufferedImage preprocessContrastPadded(BufferedImage source, int scale, boolean invert, int padPx) {
        BufferedImage core = preprocessContrast(source, scale, invert);
        int w = core.getWidth();
        int h = core.getHeight();

        long borderSum = 0;
        int borderCount = 0;
        for (int x = 0; x < w; x++) {
            borderSum += (core.getRGB(x, 0) & 0xFF);
            borderSum += (core.getRGB(x, h - 1) & 0xFF);
            borderCount += 2;
        }
        for (int y = 1; y < h - 1; y++) {
            borderSum += (core.getRGB(0, y) & 0xFF);
            borderSum += (core.getRGB(w - 1, y) & 0xFF);
            borderCount += 2;
        }
        int bgLum = borderCount > 0 ? (int) (borderSum / borderCount) : (invert ? 255 : 0);
        bgLum = Math.max(0, Math.min(255, bgLum));

        BufferedImage padded = new BufferedImage(w + padPx * 2, h + padPx * 2, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = padded.createGraphics();
        g.setColor(new Color(bgLum, bgLum, bgLum));
        g.fillRect(0, 0, padded.getWidth(), padded.getHeight());
        g.drawImage(core, padPx, padPx, null);
        g.dispose();
        return padded;
    }

    private BufferedImage preprocessOtsuBinarized(BufferedImage source, int scale, int padPx) {
        int newW = source.getWidth() * scale;
        int newH = source.getHeight() * scale;

        BufferedImage scaled = new BufferedImage(newW, newH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2d = scaled.createGraphics();
        g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g2d.drawImage(source, 0, 0, newW, newH, null);
        g2d.dispose();

        int[] lums = new int[newW * newH];
        int[] hist = new int[256];
        long borderSum = 0;
        int borderCount = 0;

        for (int y = 0; y < newH; y++) {
            for (int x = 0; x < newW; x++) {
                int rgb = scaled.getRGB(x, y);
                int lum = (((rgb >> 16) & 0xFF) + ((rgb >> 8) & 0xFF) + (rgb & 0xFF)) / 3;
                lums[y * newW + x] = lum;
                hist[lum]++;
                if (y == 0 || y == newH - 1 || x == 0 || x == newW - 1) {
                    borderSum += lum;
                    borderCount++;
                }
            }
        }

        int threshold = computeOtsuThreshold(hist, lums.length);
        boolean darkBackground = (borderCount > 0 && (borderSum / borderCount) < 128);

        BufferedImage out = new BufferedImage(newW + padPx * 2, newH + padPx * 2, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D og = out.createGraphics();
        og.setColor(Color.WHITE);
        og.fillRect(0, 0, out.getWidth(), out.getHeight());
        og.dispose();

        for (int y = 0; y < newH; y++) {
            for (int x = 0; x < newW; x++) {
                int lum = lums[y * newW + x];
                boolean isText = darkBackground ? (lum > threshold) : (lum < threshold);
                out.setRGB(x + padPx, y + padPx, isText ? 0x000000 : 0xFFFFFF);
            }
        }
        return out;
    }

    private int computeOtsuThreshold(int[] hist, int total) {
        if (total <= 0) return 128;
        float sum = 0;
        for (int t = 0; t < 256; t++) sum += t * hist[t];

        float sumB = 0;
        int wB = 0;
        float varMax = 0;
        int threshold = 128;

        for (int t = 0; t < 256; t++) {
            wB += hist[t];
            if (wB == 0) continue;
            int wF = total - wB;
            if (wF == 0) break;

            sumB += (float) (t * hist[t]);
            float mB = sumB / wB;
            float mF = (sum - sumB) / wF;
            float varBetween = (float) wB * (float) wF * (mB - mF) * (mB - mF);

            if (varBetween > varMax) {
                varMax = varBetween;
                threshold = t;
            }
        }
        return threshold;
    }

    private ResultDot[] detectCardDots(BufferedImage cardsRegion, TsvLine tsLine, int W, int H) {
        int lineH = Math.max(12, tsLine.bottom() - tsLine.top());
        int yStart = Math.max(0, tsLine.top() - Math.max(8, (int) (lineH * 0.65)));
        int yEnd = Math.min(H, tsLine.bottom() + Math.max(4, (int) (lineH * 0.25)));

        ResultDot leftDot = detectSingleDot(cardsRegion, (int) (W * 0.01), (int) (W * 0.13), yStart, yEnd);
        ResultDot rightDot = detectSingleDot(cardsRegion, (int) (W * 0.87), (int) (W * 0.99), yStart, yEnd);
        return new ResultDot[]{leftDot, rightDot};
    }

    private ResultDot detectSingleDot(BufferedImage img, int xStart, int xEnd, int yStart, int yEnd) {
        int xs = Math.max(0, xStart);
        int xe = Math.min(img.getWidth(), xEnd);
        int ys = Math.max(0, yStart);
        int ye = Math.min(img.getHeight(), yEnd);
        int area = Math.max(0, (xe - xs) * (ye - ys));
        if (area == 0) return ResultDot.UNKNOWN;

        int green = 0, red = 0, whiteGrey = 0;
        float[] hsb = new float[3];

        for (int y = ys; y < ye; y++) {
            for (int x = xs; x < xe; x++) {
                int rgb = img.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                Color.RGBtoHSB(r, g, b, hsb);
                float h = hsb[0], s = hsb[1], v = hsb[2];

                if (s >= 0.35f && v >= 0.35f) {
                    if (h >= 0.22f && h <= 0.48f) {
                        green++;
                    } else if (h <= 0.06f || h >= 0.92f) {
                        red++;
                    }
                } else if (s <= 0.20f && v >= 0.65f) {
                    whiteGrey++;
                }
            }
        }

        int minPixels = Math.max(12, (int) (area * 0.008));
        if (green >= minPixels || red >= minPixels) {
            if (Math.max(green, red) >= Math.max(minPixels, (int) (whiteGrey * 0.35))) {
                return green >= red ? ResultDot.GREEN : ResultDot.RED;
            }
        }
        if (whiteGrey >= minPixels) {
            return ResultDot.WHITE_GREY;
        }
        return ResultDot.UNKNOWN;
    }

    private CardDots evaluateCardDots(
            ResultDot leftDot,
            ResultDot rightDot,
            int leftScore,
            int rightScore,
            boolean homeOnLeft
    ) {
        ResultDot expLeft;
        ResultDot expRight;
        if (leftScore > rightScore) {
            expLeft = ResultDot.GREEN;
            expRight = ResultDot.RED;
        } else if (leftScore < rightScore) {
            expLeft = ResultDot.RED;
            expRight = ResultDot.GREEN;
        } else {
            expLeft = ResultDot.WHITE_GREY;
            expRight = ResultDot.WHITE_GREY;
        }

        ResultDot homeDot = homeOnLeft ? leftDot : rightDot;
        ResultDot awayDot = homeOnLeft ? rightDot : leftDot;

        boolean detected = leftDot != ResultDot.UNKNOWN && rightDot != ResultDot.UNKNOWN;
        boolean matches = !detected || (leftDot == expLeft && rightDot == expRight);

        String expectedSummary = "LEFT:" + expLeft + "|RIGHT:" + expRight;
        String status = !detected ? "UNVERIFIED" : (matches ? "OK" : "MISMATCH");
        String summary = String.format(
                "HOME:%s | AWAY:%s (card L:%s R:%s, expected L:%s R:%s) [%s]",
                homeDot, awayDot, leftDot, rightDot, expLeft, expRight, status
        );
        return new CardDots(leftDot, rightDot, expectedSummary, matches, summary);
    }

    private VerificationResult invalidWithExtractedData(
            ProofContext ctx,
            String failureCode,
            String reason,
            Integer homeScore,
            Integer awayScore,
            boolean fullTimeConfirmed
    ) {
        return new VerificationResult(
                false,
                reason,
                ctx.histW,
                ctx.histH,
                ctx.historyHash,
                ctx.ftHash,
                ctx.ftW,
                ctx.ftH,
                homeScore,
                awayScore,
                ctx.matchedPlayedAt,
                fullTimeConfirmed,
                failureCode,
                ctx.historyFilename,
                ctx.historyExt,
                ctx.ftFilename,
                ctx.ftExt,
                ctx.joinedWarnings(),
                ctx.tsvExtract,
                ctx.matchedTeams,
                ctx.matchedDots
        );
    }

    // ---- Utility & audit logging ----

    private String normalizeInline(String raw) {
        return raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
    }

    private String runOcr(BufferedImage image) throws TesseractException {
        synchronized (ocrLock) {
            return tesseract.doOCR(image);
        }
    }

    private void logTsvTable(
            String historyHash,
            String homeHandle,
            String awayHandle,
            LocalDateTime matchStartTime,
            String tsvTable,
            int count
    ) {
        log.info("[OCR_AUDIT] stage=TSV_TABLE hash={} home={} away={} start={} count={}\n{}",
                shortHash(historyHash), homeHandle, awayHandle, matchStartTime, count, tsvTable);
    }

    private boolean hasValidScreenshotDimensions(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        if (w < MIN_DIMENSION_PX || h < MIN_DIMENSION_PX) return false;
        double ratio = (double) Math.max(w, h) / (double) Math.min(w, h);
        return ratio >= 1.2 && ratio <= 2.8;
    }

    private String sanitizeFilename(String raw) {
        if (raw == null) return "";
        String cleaned = raw.trim();
        int slash = Math.max(cleaned.lastIndexOf('/'), cleaned.lastIndexOf('\\'));
        return slash >= 0 ? cleaned.substring(slash + 1).trim() : cleaned;
    }

    private String extractExtension(String filename) {
        if (filename == null || filename.isBlank()) return "";
        String clean = sanitizeFilename(filename);
        int idx = clean.lastIndexOf('.');
        if (idx < 0 || idx == clean.length() - 1) return "";
        return clean.substring(idx + 1).toLowerCase(Locale.ROOT).trim();
    }

    private String normalizeExt(String ext) {
        if (ext == null) return "";
        String e = ext.toLowerCase(Locale.ROOT).trim();
        return "jpeg".equals(e) ? "jpg" : e;
    }

    private String detectRealExtension(byte[] b) {
        if (b == null || b.length < 2) return "";
        if (b.length >= 8
                && (b[0] & 0xFF) == 0x89 && (b[1] & 0xFF) == 0x50
                && (b[2] & 0xFF) == 0x4E && (b[3] & 0xFF) == 0x47
                && (b[4] & 0xFF) == 0x0D && (b[5] & 0xFF) == 0x0A
                && (b[6] & 0xFF) == 0x1A && (b[7] & 0xFF) == 0x0A) {
            return "png";
        }
        if (b.length >= 3
                && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return "jpg";
        }
        if (b.length >= 4
                && (b[0] & 0xFF) == 0x47 && (b[1] & 0xFF) == 0x49
                && (b[2] & 0xFF) == 0x46 && (b[3] & 0xFF) == 0x38) {
            return "gif";
        }
        if (b.length >= 12
                && (b[0] & 0xFF) == 0x52 && (b[1] & 0xFF) == 0x49
                && (b[2] & 0xFF) == 0x46 && (b[3] & 0xFF) == 0x46
                && (b[8] & 0xFF) == 0x57 && (b[9] & 0xFF) == 0x45
                && (b[10] & 0xFF) == 0x42 && (b[11] & 0xFF) == 0x50) {
            return "webp";
        }
        if ((b[0] & 0xFF) == 0x42 && (b[1] & 0xFF) == 0x4D) {
            return "bmp";
        }
        if (b.length >= 12
                && (b[4] & 0xFF) == 0x66 && (b[5] & 0xFF) == 0x74
                && (b[6] & 0xFF) == 0x79 && (b[7] & 0xFF) == 0x70) {
            String brand = new String(b, 8, 4, java.nio.charset.StandardCharsets.US_ASCII)
                    .toLowerCase(Locale.ROOT);
            if ("avif".equals(brand) || "avis".equals(brand)) return "avif";
            if (Set.of("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1").contains(brand)) {
                return "heic";
            }
        }
        if (b.length >= 4
                && (((b[0] & 0xFF) == 0x49 && (b[1] & 0xFF) == 0x49 && (b[2] & 0xFF) == 0x2A && (b[3] & 0xFF) == 0x00)
                || ((b[0] & 0xFF) == 0x4D && (b[1] & 0xFF) == 0x4D && (b[2] & 0xFF) == 0x00 && (b[3] & 0xFF) == 0x2A))) {
            return "tiff";
        }
        return "";
    }

    private String formatExtensionDiagnostic(
            String claimedExt,
            String realExt,
            String warningPrefix,
            Set<String> warningFlags
    ) {
        if (realExt == null || realExt.isEmpty()) {
            return claimedExt != null && !claimedExt.isEmpty() ? claimedExt : "unknown";
        }
        if (claimedExt != null && !claimedExt.isEmpty()
                && !normalizeExt(claimedExt).equals(normalizeExt(realExt))) {
            warningFlags.add(warningPrefix + "EXT_SPOOFED:CLAIMED_"
                    + claimedExt.toUpperCase(Locale.ROOT)
                    + "_REAL_" + realExt.toUpperCase(Locale.ROOT));
            return realExt + " (claimed: " + claimedExt + ")";
        }
        return realExt;
    }

    private void addFilenameWarnings(String filename, String prefix, Set<String> flags) {
        if (filename == null || filename.isBlank()) return;
        String lower = filename.toLowerCase(Locale.ROOT);
        for (String kw : AUTO_DISQUALIFY_KEYWORDS) {
            if (lower.contains(kw)) {
                flags.add(prefix + "SUSPICIOUS_KEYWORD:" + kw.toUpperCase(Locale.ROOT));
            }
        }
        for (String kw : WARN_ONLY_KEYWORDS) {
            if (lower.contains(kw)) {
                flags.add(prefix + "FILENAME_FROM_" + kw.toUpperCase(Locale.ROOT));
            }
        }
    }

    private boolean containsAutoDisqualifyKeyword(String filename) {
        if (filename == null || filename.isBlank()) return false;
        String lower = filename.toLowerCase(Locale.ROOT);
        for (String kw : AUTO_DISQUALIFY_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    private String formatTsvTable(List<NormalizedCard> cards) {
        StringBuilder sb = new StringBuilder();
        sb.append("playedAt\tleftTeam\trightTeam\tleftHandle\trightHandle\tleftScore\trightScore\tscoreSource\tconf\tleftDot\trightDot");
        for (NormalizedCard c : cards) {
            sb.append('\n').append(c.toTsvRow());
        }
        return sb.toString();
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

    private String shortHash(String hash) {
        if (hash == null || hash.length() < 8) return "none";
        return hash.substring(0, 8);
    }

    private void logAudit(
            String stage,
            ProofContext ctx,
            String home,
            String away,
            String reason
    ) {
        log.warn("[OCR_AUDIT] stage={} histHash={} ftHash={} home={} away={} dims={}x{} warnings={} reason={}",
                stage, shortHash(ctx.historyHash), shortHash(ctx.ftHash), home, away,
                ctx.histW, ctx.histH, ctx.joinedWarnings(), reason);
    }

    private VerificationResult invalid(ProofContext ctx, String failureCode, String reason) {
        return new VerificationResult(
                false,
                reason,
                ctx.histW,
                ctx.histH,
                ctx.historyHash,
                ctx.ftHash,
                ctx.ftW,
                ctx.ftH,
                null,
                null,
                ctx.matchedPlayedAt,
                false,
                failureCode,
                ctx.historyFilename,
                ctx.historyExt,
                ctx.ftFilename,
                ctx.ftExt,
                ctx.joinedWarnings(),
                ctx.tsvExtract,
                ctx.matchedTeams,
                ctx.matchedDots
        );
    }
}