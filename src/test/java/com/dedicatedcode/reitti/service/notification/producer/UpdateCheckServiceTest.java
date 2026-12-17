package com.dedicatedcode.reitti.service.notification.producer;

import com.dedicatedcode.reitti.model.Role;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.UserJdbcService;
import com.dedicatedcode.reitti.service.JdbcPropertyService;
import com.dedicatedcode.reitti.service.VersionService;
import com.dedicatedcode.reitti.service.notification.NotificationService;
import com.dedicatedcode.reitti.service.notification.type.NewVersionNotificationType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@ExtendWith(MockitoExtension.class)
class UpdateCheckServiceTest {

    private static final String VERSION_URL = "https://static.reitti.dev/version.json";
    private static final String VERSION_MANIFEST = """
            {
              "tag_name": "v3.5.0",
              "version": "3.5.0",
              "release_url": "https://github.com/dedicatedcode/reitti/releases/tag/v3.5.0",
              "published_at": "2026-12-17T12:00:00Z"
            }
            """;

    @Mock
    private VersionService versionService;
    @Mock
    private JdbcPropertyService propertyService;
    @Mock
    private UserJdbcService userJdbcService;
    @Mock
    private NotificationService notificationService;

    private RestTemplate restTemplate;
    private MockRestServiceServer server;
    private UpdateCheckService service;

    @BeforeEach
    void setUp() {
        this.restTemplate = new RestTemplate();
        this.server = MockRestServiceServer.bindTo(restTemplate).build();
        this.service = new UpdateCheckService(restTemplate, versionService, propertyService,
                userJdbcService, notificationService, new ObjectMapper(), VERSION_URL);
    }

    @Test
    void checkForNewVersion_WhenManifestHasNewerVersion_ShouldNotifyAdmins() {
        server.expect(requestTo(VERSION_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(VERSION_MANIFEST, MediaType.APPLICATION_JSON));

        when(versionService.getVersion()).thenReturn("3.4.0");
        when(propertyService.getProperty(anyString())).thenReturn(Optional.empty());
        when(userJdbcService.getAllUsers()).thenReturn(List.of(new User("admin", "Admin").withRole(Role.ADMIN)));
        when(notificationService.notifyAll(anyCollection(), eq(NewVersionNotificationType.KEY), anyMap())).thenReturn(1);

        service.checkForNewVersion();

        verify(notificationService).notifyAll(anyCollection(), eq(NewVersionNotificationType.KEY),
                argThat(params -> "v3.5.0".equals(params.get("version"))));
        verify(propertyService).setProperty("notifications.last-announced-version", "v3.5.0");
        server.verify();
    }

    @Test
    void checkForNewVersion_WhenAlreadyOnLatestVersion_ShouldNotNotify() {
        server.expect(requestTo(VERSION_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(VERSION_MANIFEST, MediaType.APPLICATION_JSON));

        when(versionService.getVersion()).thenReturn("3.5.0");

        service.checkForNewVersion();

        verifyNoInteractions(notificationService);
        server.verify();
    }
}
