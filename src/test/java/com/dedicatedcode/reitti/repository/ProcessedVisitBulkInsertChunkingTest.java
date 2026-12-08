package com.dedicatedcode.reitti.repository;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.geo.ProcessedVisit;
import com.dedicatedcode.reitti.model.geo.SignificantPlace;
import com.dedicatedcode.reitti.model.security.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@IntegrationTest
@TestPropertySource(properties = "reitti.processing.max-rows-per-insert=2")
class ProcessedVisitBulkInsertChunkingTest {

    @Autowired
    private ProcessedVisitJdbcService processedVisitJdbcService;

    @Autowired
    private SignificantPlaceJdbcService placeJdbcService;

    @Autowired
    private TestingService testingService;

    private User testUser;
    private SignificantPlace testPlace;

    @BeforeEach
    void setUp() {
        testingService.clearData();
        testUser = testingService.randomUser();
        testPlace = placeJdbcService.create(testUser, new SignificantPlace(
                null,
                "Home",
                null,
                null,
                null,
                53.863149,
                10.700927,
                List.of(),
                SignificantPlace.PlaceType.HOME,
                java.time.ZoneId.systemDefault(),
                true,
                0L
        ));
    }

    @Test
    void bulkInsert_WithMoreRowsThanChunkSize_ShouldPersistEveryRowAcrossChunks() {
        int rows = 5;
        Instant base = Instant.now().minus(24, ChronoUnit.HOURS);
        List<ProcessedVisit> visits = new ArrayList<>();
        for (int i = 0; i < rows; i++) {
            Instant start = base.plus(i, ChronoUnit.HOURS);
            visits.add(new ProcessedVisit(testPlace, start, start.plus(30, ChronoUnit.MINUTES), 1800L, null));
        }

        List<ProcessedVisit> stored = processedVisitJdbcService.bulkInsert(testUser, visits);

        assertEquals(rows, stored.size(), "every input visit should be returned with an id");
        assertTrue(stored.stream().allMatch(v -> v.getId() != null), "every stored visit should have an id");

        List<ProcessedVisit> persisted = processedVisitJdbcService.findByUser(testUser);
        assertEquals(rows, persisted.size(), "all rows must be present in the database");
    }
}