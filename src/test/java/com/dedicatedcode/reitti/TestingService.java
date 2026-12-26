package com.dedicatedcode.reitti;

import com.dedicatedcode.reitti.model.Language;
import com.dedicatedcode.reitti.model.Role;
import com.dedicatedcode.reitti.model.TimeDisplayMode;
import com.dedicatedcode.reitti.model.TimeMode;
import com.dedicatedcode.reitti.model.UnitSystem;
import com.dedicatedcode.reitti.model.devices.Device;
import com.dedicatedcode.reitti.model.geo.*;
import com.dedicatedcode.reitti.model.security.ApiToken;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.*;
import com.dedicatedcode.reitti.service.UserService;
import com.dedicatedcode.reitti.service.importer.GeoJsonImporter;
import com.dedicatedcode.reitti.service.importer.GpxImporter;
import org.awaitility.Awaitility;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerKey;
import org.quartz.impl.matchers.GroupMatcher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;

@Service
public class TestingService {

    @Autowired
    private UserJdbcService userJdbcService;
    @Autowired
    private GpxImporter gpxImporter;
    @Autowired
    private GeoJsonImporter geoJsonImporter;
    @Autowired
    private SourceLocationPointJdbcService sourceLocationPointRepository;
    @Autowired
    private RawLocationPointJdbcService rawLocationPointRepository;
    @Autowired
    private TripJdbcService tripRepository;
    @Autowired
    private ProcessedVisitJdbcService processedVisitRepository;
    @Autowired
    private UserService userService;
    @Autowired
    private SignificantPlaceJdbcService significantPlaceJdbcService;
    @Autowired
    private PlaceHistoryJdbcService placeHistoryJdbcService;
    @Autowired
    private ApiTokenJdbcService apiTokenJdbcService;
    @Autowired
    private DeviceJdbcService deviceJdbcService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private Scheduler scheduler;

    public void importData(User user, String path) {
        Device device = findDefaultDevice(user);
        importData(user, device, path);
    }

    public void importData(User user, Device device, String path) {
        InputStream is = getClass().getResourceAsStream(path);
        if (path.endsWith(".gpx")) {
            gpxImporter.importGpx(is, user, device, null);
        } else if (path.endsWith(".geojson")) {
            geoJsonImporter.importGeoJson(is, user, device, null);
        } else {
            throw new IllegalStateException("Unsupported file type: " + path);
        }
    }

    public User admin() {
        return this.userJdbcService.findById(1L)
                .orElseThrow(() -> new UsernameNotFoundException("User not found: " + (Long) 1L));
    }

    public User randomUser() {
        return this.userService.createNewUser("test-user_" + UUID.randomUUID(),"Test User", null, null);
    }

    public User randomUserWithPassword(String rawPassword) {
        return this.userService.createNewUser(
                "test-user_" + UUID.randomUUID(),
                "Test User",
                rawPassword,
                Role.USER,
                UnitSystem.METRIC,
                Language.EN,
                null,
                null,
                null,
                TimeDisplayMode.DEFAULT,
                TimeMode.TWENTY_FOUR_HOUR,
                "#f1ba63"
        );
    }

    public User randomAdmin() {
        User user = this.userService.createNewUser("test-admin_" + UUID.randomUUID(), "Test Admin", null, null);
        return this.userJdbcService.updateUser(user.withRole(Role.ADMIN).withPassword("test-password"));
    }

    public void awaitDataImport(int seconds) {
        AtomicLong lastRawCount = new AtomicLong(-1);
        AtomicLong lastTripCount = new AtomicLong(-1);
        AtomicInteger stableChecks = new AtomicInteger(0);

        // Require multiple consecutive stable checks
        final int requiredStableChecks = 5;

        Awaitility.await()
                .pollInterval(Math.max(1, seconds / 300), TimeUnit.SECONDS)
                .atMost(seconds, TimeUnit.SECONDS)
                .alias("Wait for processing to complete")
                .until(() -> {
                    if (!isSchedulerIdle()) {
                        stableChecks.set(0);
                        return false;
                    }

                    // Check if all counts are stable
                    long currentRawCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM raw_location_points", Long.class);
                    long currentTripCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM trips", Long.class);

                    boolean countsStable =
                            currentRawCount == lastRawCount.get() &&
                                    currentTripCount == lastTripCount.get();

                    lastRawCount.set(currentRawCount);
                    lastTripCount.set(currentTripCount);

                    if (countsStable) {
                        return stableChecks.incrementAndGet() >= requiredStableChecks;
                    } else {
                        stableChecks.set(0);
                        return false;
                    }
                });
    }

    public void clearData() {
        //now clear the database
        jdbcTemplate.update("DELETE FROM trip_transport_modes");
        jdbcTemplate.update("DELETE FROM trips");
        jdbcTemplate.update("DELETE FROM processed_visits");
        jdbcTemplate.update("DELETE FROM raw_location_points");
    }

    private boolean isSchedulerIdle() throws SchedulerException {
        // Check if any jobs are currently executing
        if (!scheduler.getCurrentlyExecutingJobs().isEmpty()) {
            return false;
        }

        // Check if any triggers are pending
        for (TriggerKey triggerKey : scheduler.getTriggerKeys(GroupMatcher.anyTriggerGroup())) {
            Trigger trigger = scheduler.getTrigger(triggerKey);
            if (trigger != null && !trigger.getJobKey().getGroup().equals("h3-indexing")) {
                Trigger.TriggerState state = scheduler.getTriggerState(triggerKey);
                // NORMAL means waiting to fire, BLOCKED means currently running
                if (state == Trigger.TriggerState.NORMAL || state == Trigger.TriggerState.BLOCKED) {
                    return false;
                }
            }
        }
        return true;
    }

    public void importAndProcess(User user, String path) {
        importData(user, path);
        awaitDataImport(120);
    }

    public void importAndProcess(User user, Device device, String path) {
        importData(user, device, path);
        awaitDataImport(120);
    }

    public SignificantPlace newSignificantPlace(User user) {
        return newSignificantPlace(user, 53.48278089848833, 9.32412809124706, null);
    }

    public SignificantPlace newSignificantPlace(User user, String name) {
        return newSignificantPlace(user, 53.48278089848833, 9.32412809124706, name);
    }

    public SignificantPlace newSignificantPlace(User user, double latitude, double longitude, String name) {
        SignificantPlace significantPlace = this.significantPlaceJdbcService.create(user, SignificantPlace.create(latitude, longitude));
        if (name != null) {
            this.placeHistoryJdbcService.replaceCurrentOsmValues(significantPlace.getId(), name, null, null, null);
            return this.significantPlaceJdbcService.findById(significantPlace.getId()).orElseThrow();
        } else {
            return significantPlace;
        }
    }

    public ApiToken createApiToken(User user, String name, Device device) {
        return this.apiTokenJdbcService.save(new ApiToken(user, name, device));
    }

    public Device createRandomDevice(User user) {
        Instant now = Instant.now();
        Device device = new Device(
                null,
                "test-device_" + UUID.randomUUID(),
                true,
                true,
                true,
                "#3e3e3e",
                false,
                now,
                now,
                1L
        );
        Device saved = deviceJdbcService.save(device, user);
        ApiToken apiToken = new ApiToken(user, saved.name(), saved);
        this.apiTokenJdbcService.save(apiToken);
        return saved;
    }

    public Device findDefaultDevice(User user) {
        return this.deviceJdbcService.getAll(user).stream().filter(Device::defaultDevice).findFirst().orElseThrow();
    }

    public ProcessedVisit createVisit(User user, SignificantPlace place, Instant start, Instant end) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO processed_visits (user_id, place_id, start_time, end_time, duration_seconds, metadata) VALUES (?,?,?,?,?,?::jsonb) RETURNING id",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, user.getId());
            ps.setLong(2, place.getId());
            ps.setTimestamp(3, Timestamp.from(start));
            ps.setTimestamp(4, Timestamp.from(end));
            ps.setLong(5, end.getEpochSecond() - start.getEpochSecond());
            ps.setString(6, "{}");
            return ps;
        }, keyHolder);
        return this.processedVisitRepository.findById(user, keyHolder.getKey().longValue()).orElseThrow();
    }

    public Trip createTrip(User user, ProcessedVisit startVisit, ProcessedVisit endVisit) {
        return createTrip(user, startVisit, endVisit, TransportMode.UNKNOWN);
    }

    public Trip createTrip(User user, ProcessedVisit startVisit, ProcessedVisit endVisit, TransportMode transportMode) {
        Instant start = startVisit.getEndTime();
        Instant end = endVisit.getStartTime();

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO trips (user_id, start_time, end_time, duration_seconds, estimated_distance_meters, travelled_distance_meters, start_visit_id, end_visit_id, metadata) VALUES (?,?,?,?,?,?,?,?,?::jsonb) RETURNING id",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, user.getId());
            ps.setTimestamp(2, Timestamp.from(start));
            ps.setTimestamp(3, Timestamp.from(end));
            long duration = end.getEpochSecond() - start.getEpochSecond();
            ps.setLong(4, duration);
            ps.setDouble(5, 0.0);
            ps.setDouble(6, 0.0);
            ps.setLong(7, startVisit.getId());
            ps.setLong(8, endVisit.getId());
            ps.setString(9, "{}");
            return ps;
        }, keyHolder);
        Long tripId = keyHolder.getKey().longValue();
        long duration = end.getEpochSecond() - start.getEpochSecond();
        jdbcTemplate.update("INSERT INTO trip_transport_modes (trip_id, offset_seconds, duration_in_seconds, transportation_mode, distance_meters) VALUES (?,?,?,?,?)",
                tripId, 0L, duration, transportMode.name(), 0.0);
        return this.tripRepository.findById(user, tripId).orElseThrow();
    }

    public void awaitExpected(Function<JdbcTemplate, Boolean> consumer, int seconds) {
        Awaitility.await().atMost(seconds, TimeUnit.SECONDS).until(() -> consumer.apply(this.jdbcTemplate));
    }

    public List<SourceLocationPoint> loadPoints(User user, Device device) {
        return this.sourceLocationPointRepository.
                findByUserAndTimestampBetweenOrderByTimestampAsc(user, device, Instant.parse("2000-01-01T00:00:00Z"), Instant.parse("2100-01-01T00:00:00Z"), true, true);
    }
}
