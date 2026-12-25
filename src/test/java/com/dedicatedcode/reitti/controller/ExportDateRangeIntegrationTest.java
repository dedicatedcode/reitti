package com.dedicatedcode.reitti.controller;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.dto.LocationPoint;
import com.dedicatedcode.reitti.model.devices.Device;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.SourceLocationPointJdbcService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@IntegrationTest
class ExportDateRangeIntegrationTest {

    private static final Pattern GPX_TIME = Pattern.compile("<time>([^<]+)</time>");
    private static final Pattern GEOJSON_TIME = Pattern.compile("\"timestamp\"\\s*:\\s*\"([^\"]+)\"");

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TestingService testingService;
    @Autowired
    private SourceLocationPointJdbcService sourceLocationPointJdbcService;

    private User owner;
    private Device device;
    private String token;

    @BeforeEach
    void setUp() {
        owner = testingService.randomUser();
        device = testingService.createRandomDevice(owner);
        token = testingService.createApiToken(owner, "export", device).getToken();
    }

    @Test
    void gpxDownloadEndsWithTheSelectedEndDate() throws Exception {
        addPoints("2025-03-09T23:59:59Z", "2025-03-10T00:00:00Z", "2025-03-11T23:59:59Z", "2025-03-12T00:00:00Z", "2025-03-12T18:00:00Z");

        assertEquals(List.of("2025-03-10T00:00:00Z", "2025-03-11T23:59:59Z"),
                     download("2025-03-10", "2025-03-11", "UTC"));
    }

    @Test
    void gpxDownloadOfASingleDayContainsOnlyThatDay() throws Exception {
        addPoints("2025-03-10T12:00:00Z", "2025-03-11T12:00:00Z");

        assertEquals(List.of("2025-03-10T12:00:00Z"), download("2025-03-10", "2025-03-10", "UTC"));
    }

    @Test
    void gpxDownloadFollowsTheTimezoneWhenClocksChange() throws Exception {
        addPoints("2025-03-29T22:59:59Z", "2025-03-29T23:00:00Z", "2025-03-30T21:59:59Z", "2025-03-30T22:00:00Z",
                  "2025-10-25T21:59:59Z", "2025-10-25T22:00:00Z", "2025-10-26T22:59:59Z", "2025-10-26T23:00:00Z");

        assertEquals(List.of("2025-03-29T23:00:00Z", "2025-03-30T21:59:59Z"),
                     download("2025-03-30", "2025-03-30", "Europe/Berlin"));
        assertEquals(List.of("2025-10-25T22:00:00Z", "2025-10-26T22:59:59Z"),
                     download("2025-10-26", "2025-10-26", "Europe/Berlin"));
    }

    @Test
    void gpxApiIncludesTheEndDate() throws Exception {
        addPoints("2025-03-09T23:59:59Z", "2025-03-10T00:00:00Z", "2025-03-11T23:59:59Z", "2025-03-12T00:00:00Z");

        assertEquals(List.of("2025-03-10T00:00:00Z", "2025-03-11T23:59:59Z"),
                     timestamps(GPX_TIME, api("/api/v1/gpx/export", "2025-03-10", "2025-03-11")));
    }

    @Test
    void geoJsonApiIncludesTheEndDate() throws Exception {
        addPoints("2025-03-09T23:59:59Z", "2025-03-10T00:00:00Z", "2025-03-11T23:59:59Z", "2025-03-12T00:00:00Z");

        assertEquals(List.of("2025-03-10T00:00:00Z", "2025-03-11T23:59:59Z"),
                     timestamps(GEOJSON_TIME, api("/api/v1/geojson/export", "2025-03-10", "2025-03-11")));
    }

    private void addPoints(String... timestamps) {
        sourceLocationPointJdbcService.bulkInsert(owner, device, Stream.of(timestamps).map(this::pointAt).toList());
    }

    private LocationPoint pointAt(String timestamp) {
        LocationPoint point = new LocationPoint();
        point.setTimestamp(Instant.parse(timestamp));
        point.setLatitude(53.5);
        point.setLongitude(9.9);
        point.setAccuracyMeters(10.0);
        return point;
    }

    private List<String> download(String start, String end, String timezone) throws Exception {
        return timestamps(GPX_TIME, get("/settings/export-data/gpx")
                .param("deviceId", String.valueOf(device.id()))
                .param("startDate", start)
                .param("endDate", end)
                .param("timezone", timezone)
                .with(user(owner)));
    }

    private MockHttpServletRequestBuilder api(String path, String start, String end) {
        return get(path).header("X-API-Token", token).param("start", start).param("end", end);
    }

    private List<String> timestamps(Pattern pattern, MockHttpServletRequestBuilder export) throws Exception {
        MvcResult started = mockMvc.perform(export).andExpect(request().asyncStarted()).andReturn();
        started.getAsyncResult(5000);
        String body = mockMvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return pattern.matcher(body).results().map(match -> match.group(1)).toList();
    }
}
