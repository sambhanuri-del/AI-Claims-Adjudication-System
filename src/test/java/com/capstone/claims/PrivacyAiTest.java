package com.capstone.claims;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PrivacyAiTest {
    @Test
    void sendsOnlyFindingCategoriesAfterConfirmation() throws Exception {
        var client = mock(AiExplanation.class);
        var store = mock(ReviewStore.class);
        var ai = new PrivacyAi(client, store, new RedactionService(new DemoCatalog()));
        when(client.enabled()).thenReturn(true);
        var source = new ReviewEngine.Source("Bill", 1, 3, "Private sample patient");
        var finding = new ReviewEngine.Finding("GST", "GST arithmetic mismatch", "MEDIUM",
                "Private sample details", Map.of("amount", "45000"), List.of(), List.of(source), 20);
        var snapshot = new ReviewEngine.Snapshot(List.of(source), List.of(), Map.of(), List.of(finding),
                null, "CBC", BigDecimal.TEN);
        var review = new ReviewStore.Review(7L, snapshot, Map.of("GST","OPEN"), Map.of(), Map.of(), 20, 0);

        assertThatThrownBy(() -> ai.summarize(review, false)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(client);
        when(client.payload("GST arithmetic mismatch")).thenReturn("safe test payload");
        when(client.send("safe test payload")).thenReturn("Check the tax calculation against the rates on your bill.");
        assertThat(ai.summarize(review, true)).containsEntry("status","COMPLETED");
        verify(client).payload("GST arithmetic mismatch");
        verify(client).send("safe test payload");
        verify(store).recordAi(7L, "", 17, "COMPLETED");
    }
}
