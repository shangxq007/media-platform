package com.example.platform.web.render;

import com.example.platform.creative.RevisionDesk;
import com.example.platform.creative.TimelineCandidateReview;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RevisionDeskControllerTest {
    @Test void malformedPinCannotReachAWriter() throws Exception {
        var desk = mock(RevisionDesk.class);
        var review = mock(TimelineCandidateReview.class);
        var mvc = MockMvcBuilders.standaloneSetup(new RevisionDeskController(desk,review)).build();
        mvc.perform(post("/api/tenants/t/projects/p/revisions/decisions/" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON).content("""
                {"domain":"ARTICLE","expected":{"assetId":"f57e738d-8718-4beb-a71c-7cab84f938fb",
                  "version":1,"contentDigest":"bad"},"sequence":0,"action":"LABELS","labels":1}
                """)).andExpect(status().isBadRequest());
        String pin = """
                {"assetId":"f57e738d-8718-4beb-a71c-7cab84f938fb","version":1,"contentDigest":"%s"}
                """.formatted("a".repeat(64));
        for (String intent : java.util.List.of("{}", """
                {"domain":"BOARD","expected":%s,"sequence":0,"action":"LABELS","labels":1}
                """.formatted(pin), """
                {"domain":"ARTICLE","expected":%s,"sequence":0,"action":"CONNECT",
                "connection":{"article":%s,"card":"f57e738d-8718-4beb-a71c-7cab84f938fb","paragraph":0,"resolution":"REPLACE"}}
                """.formatted(pin,pin))) {
            mvc.perform(post("/api/tenants/t/projects/p/revisions/preview")
                    .contentType(MediaType.APPLICATION_JSON).content(intent)).andExpect(status().isBadRequest());
            mvc.perform(post("/api/tenants/t/projects/p/revisions/decisions/" + UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON).content("""
                    {"intent":%s,"binding":"%s"}
                    """.formatted(intent,"a".repeat(64)))).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(desk,review);
    }
}
