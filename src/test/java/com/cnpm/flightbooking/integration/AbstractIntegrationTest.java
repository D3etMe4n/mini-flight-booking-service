package com.cnpm.flightbooking.integration;

import com.cnpm.flightbooking.TestcontainersConfiguration;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.List;

@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
public abstract class AbstractIntegrationTest {

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    protected StringRedisTemplate redisTemplate;

    protected final JsonMapper jsonMapper = JsonMapper.builder().findAndAddModules().build();

    protected void resetDatabaseAndRedis() {
        jdbcTemplate.execute("""
                TRUNCATE TABLE
                    notification_logs,
                    payment_transactions,
                    idempotency_records,
                    bookings,
                    flight_seats,
                    flights,
                    event_publication
                RESTART IDENTITY CASCADE
                """);

        redisTemplate.execute((RedisConnection connection) -> {
            connection.serverCommands().flushDb();
            return null;
        });
    }

    protected Long seedFlight(String flightNumber, BigDecimal basePrice, List<String> seatNumbers) {
        Long flightId = jdbcTemplate.queryForObject("""
                INSERT INTO flights (
                    flight_number, departure_airport, arrival_airport,
                    departure_time, arrival_time, base_price,
                    total_seats, available_seats, version
                )
                VALUES (?, 'HAN', 'SGN', NOW() + INTERVAL '2 day', NOW() + INTERVAL '2 day 2 hour', ?, ?, ?, 0)
                RETURNING id
                """,
                Long.class,
                flightNumber,
                basePrice,
                seatNumbers.size(),
                seatNumbers.size()
        );

        for (String seat : seatNumbers) {
            String seatClass = seat.startsWith("1") ? "BUSINESS" : "ECONOMY";
            jdbcTemplate.update("""
                    INSERT INTO flight_seats (flight_id, seat_number, seat_class, is_reserved, version)
                    VALUES (?, ?, ?, FALSE, 0)
                    """, flightId, seat, seatClass);
        }

        return flightId;
    }
}
