package edu.registration;

/** FR-SCORE-05. Score a pair while preserving a component-level explanation. */
@FunctionalInterface
interface CompatibilityScorer<A, B> {
    /** @param left first entity
     * @param right second entity and any evidence needed for scoring
     * @return the scored pair
     */
    Domain.Score score(A left, B right);
}
