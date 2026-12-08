package com.cnpm.flightbooking.flight.internal;

import com.cnpm.flightbooking.flight.FlightFacade;
import com.cnpm.flightbooking.flight.dto.FlightResponse;
import com.cnpm.flightbooking.flight.dto.SeatAvailabilityResponse;
import com.cnpm.flightbooking.flight.dto.SeatHoldResponse;
import com.cnpm.flightbooking.flight.dto.SeatStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class FlightControllerTest {

    private MockMvc mockMvc;

    @Mock
    private FlightFacade flightFacade;

    @InjectMocks
    private FlightController flightController;

    @BeforeEach
    void setUp() {
        this.mockMvc = MockMvcBuilders.standaloneSetup(flightController).build();
    }

    @Test
    @DisplayName("GET /api/v1/flights/{flightId} returns 200 OK")
    void shouldGetFlight() throws Exception {
        when(flightFacade.getFlightById(1L))
                .thenReturn(new FlightResponse(1L, "VN-123", 6, new BigDecimal("1500000")));

        mockMvc.perform(get("/api/v1/flights/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.flightNumber").value("VN-123"))
                .andExpect(jsonPath("$.availableSeats").value(6));
    }

    @Test
    @DisplayName("GET /api/v1/flights/{flightId}/seats returns seat map")
    void shouldGetFlightSeats() throws Exception {
        when(flightFacade.getFlightSeats(1L)).thenReturn(List.of(
                new SeatAvailabilityResponse("1A", "BUSINESS", SeatStatus.AVAILABLE),
                new SeatAvailabilityResponse("1B", "BUSINESS", SeatStatus.HELD)
        ));

        mockMvc.perform(get("/api/v1/flights/1/seats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].seatNumber").value("1A"))
                .andExpect(jsonPath("$[0].status").value("AVAILABLE"))
                .andExpect(jsonPath("$[1].status").value("HELD"));
    }

    @Test
    @DisplayName("POST /api/v1/flights/{flightId}/seats/{seatNumber}/hold returns 201 Created")
    void shouldHoldSeat() throws Exception {
        when(flightFacade.holdSeat(1L, "1A")).thenReturn(
                SeatHoldResponse.builder()
                        .flightId(1L)
                        .seatNumber("1A")
                        .holdToken("hold-123")
                        .expiresAt(Instant.now().plusSeconds(600))
                        .build()
        );

        mockMvc.perform(post("/api/v1/flights/1/seats/1A/hold"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.holdToken").value("hold-123"))
                .andExpect(jsonPath("$.seatNumber").value("1A"));
    }

    @Test
    @DisplayName("DELETE /api/v1/flights/{flightId}/seats/{seatNumber}/hold returns 204 No Content")
    void shouldReleaseHold() throws Exception {
        mockMvc.perform(delete("/api/v1/flights/1/seats/1A/hold")
                        .header("X-Hold-Token", "hold-123"))
                .andExpect(status().isNoContent());

        verify(flightFacade).releaseHold(1L, "1A", "hold-123");
    }
}
