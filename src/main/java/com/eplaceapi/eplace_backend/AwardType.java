package com.eplaceapi.eplace_backend;

import lombok.Getter;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

@Getter
public enum AwardType {
    FIRST_ONLY("1st only", List.of(new BigDecimal("1.00"))),
    FIRST_AND_SECOND("1st and 2nd", List.of(new BigDecimal("0.70"), new BigDecimal("0.30"))),
    FIRST_SECOND_AND_THIRD("1st, 2nd and 3rd", List.of(
            new BigDecimal("0.50"),
            new BigDecimal("0.30"),
            new BigDecimal("0.20")
    ));

    public static final BigDecimal ENTRY_RETENTION_RATE = new BigDecimal("0.95");  // after 5% cut
    public static final BigDecimal PAYOUT_RETENTION_RATE = new BigDecimal("0.94"); // after 6% cut

    private final String label;
    private final List<BigDecimal> shares;

    AwardType(String label, List<BigDecimal> shares) {
        this.label = label;
        this.shares = shares;
    }

    public int getWinnerCount() {
        return shares.size();
    }

    /**
     * Net pool after cutting 5% from each confirmed participant's joinAmount.
     */
    public static BigDecimal calculateNetPoolAfterEntryCut(BigDecimal joinAmount, int confirmedParticipants) {
        if (joinAmount == null || confirmedParticipants <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal netPerPlayer = joinAmount.multiply(ENTRY_RETENTION_RATE);
        return netPerPlayer.multiply(BigDecimal.valueOf(confirmedParticipants))
                .setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Award amount for 0-based rank index (0 = 1st, 1 = 2nd, 2 = 3rd) from the post-5%-cut pool.
     */
    public BigDecimal getAwardAmountForRank(BigDecimal netPoolAfterEntryCut, int rankIndex) {
        if (rankIndex < 0 || rankIndex >= shares.size() || netPoolAfterEntryCut == null) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return netPoolAfterEntryCut.multiply(shares.get(rankIndex))
                .setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Final payout amount after cutting 6% from the winner's awardAmount.
     */
    public static BigDecimal calculateFinalPayoutAfterSixPercentCut(BigDecimal awardAmount) {
        if (awardAmount == null) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return awardAmount.multiply(PAYOUT_RETENTION_RATE)
                .setScale(2, RoundingMode.HALF_UP);
    }

    public static AwardType fromLabel(String label) {
        for (AwardType type : values()) {
            if (type.label.equalsIgnoreCase(label)) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unknown award distribution option: " + label);
    }
}