package com.omcodes.seatlock.common.web;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ErrorProbeController.class)
class ApiExceptionHandlerTest {

    private static final String PROBLEMS = "https://seatlock.dev/problems/";

    @Autowired
    private MockMvc mockMvc;

    @Test
    void notFound_isA404Problem_withTheCallersRequestId() throws Exception {
        mockMvc.perform(get("/test-errors/not-found").header("X-Request-Id", "req-123"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(PROBLEMS + "not-found"))
                .andExpect(jsonPath("$.title").value("Resource not found"))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value("Thing 7 not found"))
                .andExpect(jsonPath("$.traceId").value("req-123"))
                .andExpect(header().string("X-Request-Id", "req-123"));
    }

    @Test
    void invalidRequest_is400() throws Exception {
        mockMvc.perform(get("/test-errors/invalid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(PROBLEMS + "invalid-request"))
                .andExpect(jsonPath("$.detail").value("At most 4 seats per request"));
    }

    @Test
    void seatUnavailable_is409_andListsTheSeats() throws Exception {
        mockMvc.perform(get("/test-errors/seat-unavailable"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(PROBLEMS + "seat-unavailable"))
                .andExpect(jsonPath("$.unavailableSeatIds[0]").value(5))
                .andExpect(jsonPath("$.unavailableSeatIds[1]").value(9));
    }

    @Test
    void plainConflict_usesTheGenericConflictType() throws Exception {
        mockMvc.perform(get("/test-errors/conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(PROBLEMS + "conflict"))
                .andExpect(jsonPath("$.unavailableSeatIds").doesNotExist());
    }

    @Test
    void reusedIdempotencyKey_is422() throws Exception {
        mockMvc.perform(get("/test-errors/key-reused"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.type").value(PROBLEMS + "idempotency-key-reused"));
    }

    @Test
    void escapedLockFailure_is409_notAServerError() throws Exception {
        mockMvc.perform(get("/test-errors/lock"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(PROBLEMS + "concurrent-update"));
    }

    @Test
    void validationFailure_listsEachInvalidField() throws Exception {
        mockMvc.perform(post("/test-errors/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(PROBLEMS + "validation-failed"))
                .andExpect(jsonPath("$.errors[0].field").value("name"))
                .andExpect(jsonPath("$.errors[0].message").isNotEmpty())
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    void malformedJson_isA400WithATraceId() throws Exception {
        mockMvc.perform(post("/test-errors/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    void unknownUrl_stays404_notA500() throws Exception {
        mockMvc.perform(get("/no-such-endpoint"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    void wrongHttpMethod_is405() throws Exception {
        mockMvc.perform(post("/test-errors/not-found"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    void unexpectedError_is500_andLeaksNothing() throws Exception {
        String body = mockMvc.perform(get("/test-errors/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.type").value(PROBLEMS + "internal-error"))
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("secret internals").doesNotContain("seat_holds");
    }

    @Test
    void requestWithoutAnId_getsAGeneratedOne() throws Exception {
        String echoed = mockMvc.perform(get("/test-errors/conflict"))
                .andReturn().getResponse().getHeader("X-Request-Id");

        assertThat(echoed).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }

    @Test
    void unsafeRequestId_isReplaced() throws Exception {
        String unsafe = "bad id/with spaces";
        String echoed = mockMvc.perform(get("/test-errors/conflict").header("X-Request-Id", unsafe))
                .andReturn().getResponse().getHeader("X-Request-Id");

        assertThat(echoed).isNotEqualTo(unsafe).matches("[0-9a-f-]{36}");
    }
}