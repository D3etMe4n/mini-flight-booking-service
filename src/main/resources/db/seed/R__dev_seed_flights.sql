INSERT INTO flights (id, flight_number, departure_airport, arrival_airport, departure_time, arrival_time, base_price, total_seats, available_seats, version)
VALUES
    (1, 'VN-123', 'HAN', 'SGN', '2026-12-20 08:00:00', '2026-12-20 10:15:00', 1500000.00, 6, 6, 0),
    (2, 'VJ-456', 'SGN', 'DAD', '2026-12-21 14:30:00', '2026-12-21 15:50:00', 1200000.00, 4, 4, 0)
ON CONFLICT (id) DO NOTHING;

SELECT setval('flights_id_seq', GREATEST((SELECT COALESCE(MAX(id), 1) FROM flights), 1));

INSERT INTO flight_seats (flight_id, seat_number, seat_class, is_reserved, version) VALUES
    (1, '1A', 'BUSINESS', FALSE, 0),
    (1, '1B', 'BUSINESS', FALSE, 0),
    (1, '2A', 'ECONOMY', FALSE, 0),
    (1, '2B', 'ECONOMY', FALSE, 0),
    (1, '3A', 'ECONOMY', FALSE, 0),
    (1, '3B', 'ECONOMY', FALSE, 0),
    (2, '1A', 'ECONOMY', FALSE, 0),
    (2, '1B', 'ECONOMY', FALSE, 0),
    (2, '2A', 'ECONOMY', FALSE, 0),
    (2, '2B', 'ECONOMY', FALSE, 0)
ON CONFLICT (flight_id, seat_number) DO NOTHING;
