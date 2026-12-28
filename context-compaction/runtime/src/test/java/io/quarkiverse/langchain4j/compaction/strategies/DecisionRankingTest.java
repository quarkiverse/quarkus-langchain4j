package io.quarkiverse.langchain4j.compaction.strategies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.langchain4j.model.decision.request.ChoiceQuestion;
import dev.langchain4j.model.decision.request.DecisionRequest;
import dev.langchain4j.model.decision.request.TextInput;
import io.quarkiverse.langchain4j.compaction.Fixtures;

class DecisionRankingTest {

    private static final DecisionRanking.Question QUESTION = new DecisionRanking.Question("Which one matters most?",
            "None of them");

    private final Fixtures.RecordingDecisionModel model = new Fixtures.RecordingDecisionModel();

    private static List<String> items(int count, String text) {
        List<String> items = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            items.add(text + " " + i);
        }
        return items;
    }

    /** the characters of a request: its input, its question and its options */
    private static int chars(DecisionRequest request) {
        ChoiceQuestion question = (ChoiceQuestion) request.questions().values().iterator().next();
        int chars = ((TextInput) request.input()).text().length() + question.text().length();
        for (Map.Entry<String, String> option : question.options().entrySet()) {
            chars += option.getKey().length() + option.getValue().length();
        }
        return chars;
    }

    @Test
    void scoresAnItemByHowMuchTheModelPrefersItToNone() {
        model.yes("alpha", 0.9).yes("beta", 0.25);

        DecisionRanking.Scores scores = DecisionRanking
                .rank(model, "the context", QUESTION, List.of("alpha one", "beta two", "gamma three")).await();

        assertThat(scores.failed()).isFalse();
        assertThat(scores.requests()).isEqualTo(1);
        assertThat(scores.values()[0]).isCloseTo(0.9, within(1e-9));
        assertThat(scores.values()[1]).isCloseTo(0.25, within(1e-9));
        assertThat(scores.values()[2]).isZero();
        // one choice question about all the items, with the option "none"
        assertThat(model.requests).hasSize(1);
        assertThat(((TextInput) model.requests.getFirst().input()).text()).isEqualTo("the context");
        assertThat(model.options(0)).containsOnlyKeys("item_1", "item_2", "item_3", "none")
                .containsEntry("item_2", "beta two").containsEntry("none", "None of them");
        ChoiceQuestion question = (ChoiceQuestion) model.requests.getFirst().questions().values().iterator().next();
        assertThat(question.text()).isEqualTo("Which one matters most?");
    }

    @Test
    void spreadsTheItemsOverRequestsOfTheSameSize() {
        model.yes("item 29", 0.8);

        DecisionRanking.Scores scores = DecisionRanking.rank(model, "context", QUESTION, items(30, "item")).await();

        // 30 items do not fit one request of 25: two requests of 15, not one of 25 and one of 5
        assertThat(scores.requests()).isEqualTo(2);
        assertThat(model.options(0)).hasSize(16);
        assertThat(model.options(1)).hasSize(16);
        assertThat(scores.values()).hasSize(30);
        assertThat(scores.values()[29]).isCloseTo(0.8, within(1e-9));
        assertThat(scores.values()[0]).isZero();
    }

    @Test
    void limitsTheCharactersOfARequest() {
        List<String> items = items(6, "x".repeat(1000));

        DecisionRanking.Scores scores = DecisionRanking.rank(model, "c".repeat(500), QUESTION, items).await();

        assertThat(scores.requests()).isEqualTo(2);
        for (DecisionRequest request : model.requests) {
            assertThat(chars(request)).isLessThanOrEqualTo(DecisionRanking.MAX_REQUEST_CHARS);
        }
        assertThat(model.options(0)).hasSize(4);
        assertThat(model.options(1)).hasSize(4);
    }

    @Test
    void asksAboutAnItemLargerThanARequest() {
        DecisionRanking.Scores scores = DecisionRanking
                .rank(model, "context", QUESTION, List.of("y".repeat(5000), "small")).await();

        assertThat(scores.failed()).isFalse();
        assertThat(scores.requests()).isEqualTo(2);
    }

    @Test
    void sendsNoRequestWithoutItems() {
        DecisionRanking.Scores scores = DecisionRanking.rank(model, "context", QUESTION, List.of()).await();

        assertThat(scores.failed()).isFalse();
        assertThat(scores.values()).isEmpty();
        assertThat(model.requests).isEmpty();
    }

    @Test
    void scoresTheItemsOfARefusedQuestionZero() {
        model.yes("item", 0.9).refusing("item 3");

        DecisionRanking.Scores scores = DecisionRanking.rank(model, "context", QUESTION, items(30, "item")).await();

        assertThat(scores.failed()).isFalse();
        // the first request holds the items 0 to 14: all refused with the item 3
        assertThat(scores.values()[0]).isZero();
        assertThat(scores.values()[14]).isZero();
        assertThat(scores.values()[15]).isCloseTo(0.9, within(1e-9));
    }

    @Test
    void reportsAFailedRequest() {
        model.failures = 1;

        DecisionRanking.Scores scores = DecisionRanking.rank(model, "context", QUESTION, items(3, "item")).await();

        assertThat(scores.failed()).isTrue();
        assertThat(scores.failure()).hasMessage("decision model unavailable");
        assertThat(scores.requests()).isEqualTo(1);
    }

    @Test
    void failsWhenTheModelDoesNotReportProbabilities() {
        model.withoutProbabilities = true;

        DecisionRanking.Scores scores = DecisionRanking.rank(model, "context", QUESTION, items(3, "item")).await();

        assertThat(scores.failed()).isTrue();
        assertThat(scores.failure()).hasMessageContaining("probability of the options");
    }
}
