package com.cnpm.flightbooking.common.exception;

import com.cnpm.flightbooking.booking.exception.BookingNotFoundException;
import com.cnpm.flightbooking.booking.exception.IdempotencyConflictException;
import com.cnpm.flightbooking.flight.exception.SeatUnavailableException;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;

import java.util.Set;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        this.mockMvc = MockMvcBuilders.standaloneSetup(new DummyController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("Maps BusinessException subclasses to their exact HTTP status in ErrorResponse")
    void shouldHandleBusinessExceptions() throws Exception {
        mockMvc.perform(get("/test/not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("Booking not found with ID: 99"));

        mockMvc.perform(get("/test/seat-conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        mockMvc.perform(get("/test/idempotency-conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    @DisplayName("Maps validation, bad JSON, missing params, concurrency conflict, and 500 uniformly")
    void shouldHandleStandardAndFrameworkExceptions() throws Exception {
        mockMvc.perform(post("/test/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.details.name").exists());

        mockMvc.perform(post("/test/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{invalid-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Malformed JSON request payload"));

        mockMvc.perform(get("/test/missing-param"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(get("/test/constraint"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(get("/test/illegal-arg"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("bad argument"));

        mockMvc.perform(get("/test/optimistic-lock"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        mockMvc.perform(get("/test/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.message").value("Internal error, retry later"));
    }

    @RestController
    static class DummyController {
        @GetMapping("/test/not-found")
        void notFound() {
            throw new BookingNotFoundException(99L);
        }

        @GetMapping("/test/seat-conflict")
        void seatConflict() {
            throw new SeatUnavailableException("1A", 1L);
        }

        @GetMapping("/test/idempotency-conflict")
        void idempotencyConflict() {
            throw new IdempotencyConflictException("conflict");
        }

        @PostMapping("/test/validate")
        void validate(@Valid @RequestBody DummyBody body) {
        }

        @GetMapping("/test/missing-param")
        void missingParam(@RequestParam String requiredParam) {
        }

        @GetMapping("/test/constraint")
        void constraint() {
            throw new ConstraintViolationException("violation", Set.of());
        }

        @GetMapping("/test/illegal-arg")
        void illegalArg() {
            throw new IllegalArgumentException("bad argument");
        }

        @GetMapping("/test/optimistic-lock")
        void optimisticLock() {
            throw new ObjectOptimisticLockingFailureException("Flight", 1L);
        }

        @GetMapping("/test/unexpected")
        void unexpected() {
            throw new RuntimeException("boom");
        }
    }

    record DummyBody(@NotBlank(message = "Name required") String name) {
    }
}
