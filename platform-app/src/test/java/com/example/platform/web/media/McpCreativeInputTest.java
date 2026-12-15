package com.example.platform.web.media;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import com.example.platform.web.render.SemanticSourceSearch;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class McpCreativeInputTest {
    @Test
    void invalidQueryCannotBecomeASearch() {
        var search = mock(SemanticSourceSearch.class);
        var tools = new McpCreativeProposals(null, null, null, null, null, search, null, null);
        var input = new ObjectMapper().createObjectNode().put("projectId", "project").put("query", 12);
        assertThrows(IllegalArgumentException.class, () -> tools.call("tenant", "source.semanticSearch", input));
        verifyNoInteractions(search);
        tools.call("tenant", "source.semanticSearch", input.put("query", "12"));
        verify(search).search("tenant", "project", "12");
    }
}
