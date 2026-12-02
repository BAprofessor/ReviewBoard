package com.reviewboard.verifier;

/**
 * 单条评审发现的证据回读校验结果。
 */
public record VerificationResult(
        boolean verified,
        double similarityScore,
        String correctedQuote,
        Integer charStart,
        Integer charEnd,
        String note,
        Long matchedChunkId
) {
    public VerificationResult(
            boolean verified,
            double similarityScore,
            String correctedQuote,
            Integer charStart,
            Integer charEnd,
            String note) {
        this(verified, similarityScore, correctedQuote, charStart, charEnd, note, null);
    }
}
