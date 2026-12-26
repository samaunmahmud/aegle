package com.aegle.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.aegle.blindread.BlindReadService;
import com.aegle.blindread.BlindReads;
import com.aegle.blindread.BlindReads.Arm;
import com.aegle.blindread.BlindReads.Case;
import com.aegle.blindread.BlindReads.Gap;
import com.aegle.blindread.BlindReads.Report;
import com.aegle.blindread.BlindReads.Share;
import com.aegle.blindread.BlindReads.Verdict;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Every expected figure comes from docs/blind-reads/worked-example.json, which is written by
 * tools/reference/blind_reads_reference.py using statsmodels, scikit-learn and SciPy. None of it was
 * copied from this code's own output.
 */
class BlindReadsTest {

    private static final double EXACT = 1e-9;
    private static JsonNode fixture;

    @BeforeAll
    static void readTheFixture() throws Exception {
        fixture = new ObjectMapper().readTree(
                Files.readString(Path.of("..", "docs", "blind-reads", "worked-example.json")));
    }

    private static List<Case> workedExample() {
        List<Case> cases = new ArrayList<>();
        for (JsonNode c : fixture.path("cases")) {
            cases.add(new Case(Arm.valueOf(c.path("arm").asText()), c.path("ai").asText(),
                    c.path("blind").textValue(), c.path("final").textValue()));
        }
        return cases;
    }

    private static void matches(Share actual, JsonNode expected) {
        assertThat(actual.count()).isEqualTo(expected.path("k").asInt());
        assertThat(actual.of()).isEqualTo(expected.path("n").asInt());
        assertThat(actual.rate()).isCloseTo(expected.path("rate").asDouble(), within(EXACT));
        assertThat(actual.low()).isCloseTo(expected.path("low").asDouble(), within(EXACT));
        assertThat(actual.high()).isCloseTo(expected.path("high").asDouble(), within(EXACT));
    }

    private static void matches(Gap actual, JsonNode expected) {
        assertThat(actual.difference()).isCloseTo(expected.path("difference").asDouble(), within(EXACT));
        assertThat(actual.low()).isCloseTo(expected.path("low").asDouble(), within(EXACT));
        assertThat(actual.high()).isCloseTo(expected.path("high").asDouble(), within(EXACT));
    }

    @Test
    void theWholeReportMatchesTheIndependentReference() {
        Report report = BlindReads.report(workedExample());
        JsonNode expected = fixture.path("expected");

        assertThat(report.blindAssigned()).isEqualTo(expected.path("blindAssigned").asInt());
        assertThat(report.shownAssigned()).isEqualTo(expected.path("shownAssigned").asInt());
        matches(report.blindAgreement(), expected.path("blindAgreement"));
        matches(report.shownAgreement(), expected.path("shownAgreement"));
        matches(report.pull(), expected.path("pull"));
        matches(report.completion(), expected.path("completion"));
        matches(report.switched(), expected.path("switched"));
        matches(report.left(), expected.path("left"));
        assertThat(report.worst().low()).isCloseTo(expected.path("worstLow").asDouble(), within(EXACT));
        assertThat(report.worst().high()).isCloseTo(expected.path("worstHigh").asDouble(), within(EXACT));
        assertThat(report.kappa()).isCloseTo(expected.path("kappa").asDouble(), within(EXACT));
        assertThat(report.changedMindP()).isCloseTo(expected.path("mcnemar").path("p").asDouble(), within(EXACT));
    }

    @Test
    void theIntervalOnADifferenceMatchesStatsmodelsIncludingAtTheEdges() {
        assertThat(fixture.path("newcombe")).isNotEmpty();
        for (JsonNode n : fixture.path("newcombe")) {
            matches(BlindReads.newcombe(n.path("k1").asInt(), n.path("n1").asInt(),
                    n.path("k2").asInt(), n.path("n2").asInt()), n);
        }
    }

    @Test
    void theExactTestMatchesScipyAndSurvivesCountsThatUnderflow() {
        assertThat(fixture.path("mcnemar")).isNotEmpty();
        for (JsonNode m : fixture.path("mcnemar")) {
            assertThat(BlindReads.mcnemar(m.path("toward").asInt(), m.path("away").asInt()))
                    .isCloseTo(m.path("p").asDouble(), within(EXACT));
        }
        // 0.5^4000 is zero in a double. An even split must still read as no evidence at all.
        assertThat(BlindReads.mcnemar(2000, 2000)).isCloseTo(1.0, within(1e-6));
    }

    /**
     * The worst-case range claims to need no assumption about the unanswered studies. So try to
     * break it: answer them every which way and look for a difference that lands outside.
     */
    @Test
    void noWayOfAnsweringTheMissingStudiesEscapesTheWorstCaseRange() {
        Random random = new Random(7);
        double tightestLow = 1;
        double tightestHigh = 1;
        for (int trial = 0; trial < 20_000; trial++) {
            List<Case> cases = randomCases(random, 2 + random.nextInt(14));
            BlindReads.Range claimed = BlindReads.report(cases).worst();
            if (claimed == null) {
                continue;
            }
            double lean = random.nextInt(3) / 2.0;     // all one way, all the other, or a mixture
            int[] agree = new int[2];
            int[] all = new int[2];
            for (Case c : cases) {
                int arm = c.arm().ordinal();
                String answer = c.arm() == Arm.BLIND ? c.blindLabel() : c.finalLabel();
                double chance = c.arm() == Arm.BLIND ? lean : 1 - lean;
                boolean agrees = answer == null ? random.nextDouble() < chance : answer.equals(c.ai());
                agree[arm] += agrees ? 1 : 0;
                all[arm]++;
            }
            double truth = agree[1] / (double) all[1] - agree[0] / (double) all[0];
            assertThat(truth).isBetween(claimed.low() - 1e-12, claimed.high() + 1e-12);
            tightestLow = Math.min(tightestLow, truth - claimed.low());
            tightestHigh = Math.min(tightestHigh, claimed.high() - truth);
        }
        // And it is no wider than it has to be: both ends were actually reached.
        assertThat(tightestLow).isCloseTo(0, within(1e-12));
        assertThat(tightestHigh).isCloseTo(0, within(1e-12));
    }

    private static List<Case> randomCases(Random random, int n) {
        List<Case> cases = new ArrayList<>();
        String[] labels = {"A", "B", "C"};
        for (int i = 0; i < n; i++) {
            Arm arm = random.nextBoolean() ? Arm.BLIND : Arm.SHOWN;
            String answer = random.nextInt(3) == 0 ? null : labels[random.nextInt(3)];
            cases.add(new Case(arm, labels[random.nextInt(3)], arm == Arm.BLIND ? answer : null,
                    arm == Arm.SHOWN ? answer : null));
        }
        return cases;
    }

    /**
     * The interval claims 95%. Simulated on two groups with a real 12-point gap, it should contain
     * the truth about that often: far less would mean the page is overconfident.
     */
    @Test
    void theIntervalHoldsTheTrueDifferenceAboutAsOftenAsItSays() {
        Random random = new Random(11);
        int held = 0;
        int trials = 4_000;
        for (int t = 0; t < trials; t++) {
            int shown = 0;
            int blind = 0;
            for (int i = 0; i < 90; i++) {
                shown += random.nextDouble() < 0.92 ? 1 : 0;
            }
            for (int i = 0; i < 45; i++) {
                blind += random.nextDouble() < 0.80 ? 1 : 0;
            }
            Gap gap = BlindReads.newcombe(shown, 90, blind, 45);
            held += gap.low() <= 0.12 && 0.12 <= gap.high() ? 1 : 0;
        }
        assertThat(held / (double) trials).isBetween(0.935, 0.985);
    }

    @Test
    void refusesToCompareUntilBothGroupsAreBigEnough() {
        List<Case> cases = new ArrayList<>(cases(Arm.SHOWN, 200, 190));
        cases.addAll(cases(Arm.BLIND, 29, 10));

        Report early = BlindReads.report(cases);
        assertThat(early.verdict()).isEqualTo(Verdict.TOO_SOON);
        assertThat(early.pull()).isNull();
        assertThat(early.summary()).contains("29 blind").contains("needs 30");

        cases.addAll(cases(Arm.BLIND, 1, 0));
        assertThat(BlindReads.report(cases).verdict()).isEqualTo(Verdict.LEADS);
    }

    @Test
    void saysTheGroupsStoppedBeingAlikeRatherThanReportingADifference() {
        // Agreement differs hugely, but half the blind studies were never answered. Whoever skipped
        // them chose what is being compared, so the difference must not be the headline.
        List<Case> cases = new ArrayList<>(cases(Arm.SHOWN, 100, 98));
        cases.addAll(cases(Arm.BLIND, 50, 25));
        for (int i = 0; i < 50; i++) {
            cases.add(new Case(Arm.BLIND, "A", null, null));
        }
        Report report = BlindReads.report(cases);
        assertThat(report.verdict()).isEqualTo(Verdict.NOT_COMPARABLE);
        assertThat(report.summary()).contains("no longer compare like with like");
    }

    @Test
    void anAnswerOpenedEarlyCountsAsMissingEvenOnceTheStudyIsSigned() {
        Report report = BlindReads.report(List.of(new Case(Arm.BLIND, "A", null, "A")));
        assertThat(report.blindAssigned()).isEqualTo(1);
        assertThat(report.blindAgreement()).isNull();
        assertThat(report.switched()).isNull();
    }

    @Test
    void aReaderAndModelThatOnlyEverSayOneThingHaveNoKappa() {
        assertThat(BlindReads.report(cases(Arm.BLIND, 40, 40)).kappa()).isNull();
        assertThat(BlindReads.report(List.of()).kappa()).isNull();
    }

    @Test
    void aTypedCorrectionIsComparedByMeaningNotBySpelling() {
        assertThat(BlindReadService.finalLabel("BASAL_CELL_CARCINOMA", "MODIFY", " Basal cell-carcinoma "))
                .isEqualTo("BASAL_CELL_CARCINOMA");
        assertThat(BlindReadService.finalLabel("NORMAL", "REJECT", null)).isNotEqualTo("NORMAL");
        assertThat(BlindReadService.finalLabel("NORMAL", "ACCEPT", null)).isEqualTo("NORMAL");
        assertThat(BlindReadService.finalLabel("NORMAL", null, null)).isNull();
    }

    private static List<Case> cases(Arm arm, int n, int agreeing) {
        List<Case> cases = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String answer = i < agreeing ? "A" : "B";
            cases.add(new Case(arm, "A", arm == Arm.BLIND ? answer : null, arm == Arm.SHOWN ? answer : null));
        }
        return cases;
    }
}
