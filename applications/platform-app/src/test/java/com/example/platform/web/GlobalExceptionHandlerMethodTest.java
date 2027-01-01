package com.example.platform.web;

import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.hamcrest.Matchers.containsString;

class GlobalExceptionHandlerMethodTest {
    @RestController static class ReadOnly {
        @GetMapping("/number/{value}") int number(@PathVariable("value") int value) { return value; }
        @GetMapping("/group") void group() {
            throw new org.springdoc.api.OpenApiResourceNotFoundException("Unknown group");
        }
        @GetMapping("/read-only") Map<String,String> get(){return Map.of("status","read");}
    }
    @Test void badInputAndUnknownGroupsHaveDistinctResponses() throws Exception {
        var mvc = standaloneSetup(new ReadOnly()).setControllerAdvice(new GlobalExceptionHandler(Optional.empty())).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/number/absent"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("Invalid parameter: value"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/number/1"))
                .andExpect(status().isOk()).andExpect(content().string("1"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/group"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
    }

    @Test void aRemovedWriteRouteIsNotMisreportedAsAnInternalFailure() throws Exception {
        var mvc=standaloneSetup(new ReadOnly()).setControllerAdvice(new GlobalExceptionHandler(Optional.empty())).build();
        mvc.perform(post("/read-only").contentType("application/json").content("{}"))
            .andExpect(status().isMethodNotAllowed()).andExpect(header().string("Allow",containsString("GET")))
            .andExpect(jsonPath("$.errorCode").value("METHOD_NOT_ALLOWED"));
    }
}
