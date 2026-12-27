package com.dedicatedcode.reitti.controller;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.*;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.UserJdbcService;
import com.dedicatedcode.reitti.repository.UserSettingsJdbcService;
import com.dedicatedcode.reitti.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@IntegrationTest
public class UserSettingsControllerTest {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private UserJdbcService userJdbcService;

    @Autowired
    private UserSettingsJdbcService userSettingsJdbcService;

    @Autowired
    private UserService userService;

    @Autowired
    private TestingService testingService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .webAppContextSetup(context)
                .apply(springSecurity())
                .build();
    }

    private String randomUsername() {
        return "user_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private User createTestUser(String username, String displayName, String password) {
        return this.userService.createNewUser(username, displayName, password, Role.USER, UnitSystem.METRIC, Language.EN, null, null, null, TimeDisplayMode.DEFAULT, TimeMode.TWENTY_FOUR_HOUR, "#e2e2e2");
    }

    @Test
    void getUsersContent_AsRegularUser_ShouldReturnUserForm() throws Exception {
        // Create the test user as a regular user
        String testUsername = randomUsername();
        User testUser = createTestUser(testUsername, "Test User", "password");

        mockMvc.perform(get("/settings/users-content")
                        .with(user(testUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: user-form-page"))
                .andExpect(model().attributeExists("userId"))
                .andExpect(model().attributeExists("username"))
                .andExpect(model().attribute("username", testUsername))
                .andExpect(model().attribute("isAdmin", false));
    }

    @Test
    void getUsersContent_AsAdmin_ShouldReturnUsersList() throws Exception {
        // Create the admin user
        String adminUsername = randomUsername();
        User adminUser = createTestUser(adminUsername, "Admin User", "password");
        adminUser = adminUser.withRole(Role.ADMIN);
        userJdbcService.updateUser(adminUser);
        
        mockMvc.perform(get("/settings/users-content")
                        .with(user(adminUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: users-list"))
                .andExpect(model().attributeExists("users"))
                .andExpect(model().attributeExists("currentUsername"))
                .andExpect(model().attribute("currentUsername", adminUsername))
                .andExpect(model().attribute("isAdmin", true));
    }

    @Test
    void createUser_AsAdmin_ShouldCreateNewUser() throws Exception {
        // Create the admin user
        String adminUsername = randomUsername();
        User adminUser = createTestUser(adminUsername, "Admin User", "password");
        adminUser = adminUser.withRole(Role.ADMIN);
        userJdbcService.updateUser(adminUser);
        
        String newUsername = randomUsername();
        String newDisplayName = "New User";
        String newPassword = "password123";

        // Verify user doesn't exist before creation
        Optional<User> userBefore = userJdbcService.findByUsername(newUsername);
        assertThat(userBefore).isEmpty();

        mockMvc.perform(post("/settings/users")
                        .param("username", newUsername)
                        .param("displayName", newDisplayName)
                        .param("password", newPassword)
                        .param("role", "USER")
                        .param("preferred_language", "EN")
                        .param("unit_system", "METRIC")
                        .param("color", "#dcae4a")
                        .with(csrf())
                        .with(user(adminUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: users-list"))
                .andExpect(model().attributeExists("successMessage"))
                .andExpect(model().attributeExists("users"))
                .andExpect(model().attributeExists("currentUsername"))
                .andExpect(model().attribute("isAdmin", true));

        // Verify user was created in database
        Optional<User> userAfter = userJdbcService.findByUsername(newUsername);
        assertThat(userAfter).isPresent();
        assertThat(userAfter.get().getUsername()).isEqualTo(newUsername);
        assertThat(userAfter.get().getDisplayName()).isEqualTo(newDisplayName);
        assertThat(userAfter.get().getRole()).isEqualTo(Role.USER);
    }

    @Test
    void createUser_AsAdmin_WithLiveDataOnly_ShouldCreateLiveDataOnlyUser() throws Exception {
        // Create the admin user
        String adminUsername = randomUsername();
        User adminUser = createTestUser(adminUsername, "Admin User", "password");
        adminUser = adminUser.withRole(Role.ADMIN);
        userJdbcService.updateUser(adminUser);

        String newUsername = randomUsername();
        String newDisplayName = "Live Data User";
        String newPassword = "password123";

        mockMvc.perform(post("/settings/users")
                        .param("username", newUsername)
                        .param("displayName", newDisplayName)
                        .param("password", newPassword)
                        .param("role", "USER")
                        .param("userType", "LIVE_DATA_ONLY")
                        .param("preferred_language", "EN")
                        .param("unit_system", "METRIC")
                        .param("color", "#dcae4a")
                        .with(csrf())
                        .with(user(adminUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: users-list"))
                .andExpect(model().attributeExists("successMessage"));

        Optional<User> userAfter = userJdbcService.findByUsername(newUsername);
        assertThat(userAfter).isPresent();
        assertThat(userAfter.get().getUserType()).isEqualTo(UserType.LIVE_DATA_ONLY);
    }

    @Test
    void createUser_AsRegularUser_ShouldShowAccessDenied() throws Exception {
        // Create the test user as a regular user
        String testUsername = randomUsername();
        User testUser = createTestUser(testUsername, "Test User", "password");

        String newUsername = randomUsername();
        String newDisplayName = "New User";
        String newPassword = "password123";

        mockMvc.perform(post("/settings/users")
                                .param("username", newUsername)
                                .param("displayName", newDisplayName)
                                .param("password", newPassword)
                                .param("role", "USER")
                                .param("preferred_language", "EN")
                                .param("unit_system", "METRIC")
                                .param("color", "#dcae4a")
                                .with(csrf())
                                .with(user(testUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: user-form-page"))
                .andExpect(model().attributeExists("errorMessage"));

        // Verify user was NOT created in database
        Optional<User> userAfter = userJdbcService.findByUsername(newUsername);
        assertThat(userAfter).isEmpty();
    }

    @Test
    void createUser_WithInvalidData_ShouldShowError() throws Exception {
        // Create the admin user
        String adminUsername = randomUsername();
        User adminUser = createTestUser(adminUsername, "Admin User", "password");
        adminUser = adminUser.withRole(Role.ADMIN);
        userJdbcService.updateUser(adminUser);

        mockMvc.perform(post("/settings/users")
                                .param("username", "")
                                .param("displayName", "")
                                .param("password", "")
                                .param("role", "USER")
                                .param("preferred_language", "EN")
                                .param("unit_system", "METRIC")
                                .param("color", "#dcae4a")
                                .with(csrf())
                                .with(user(adminUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: users-list"))
                .andExpect(model().attributeExists("errorMessage"))
                .andExpect(model().attribute("isAdmin", true));
    }

    @Test
    void updateUser_AsAdmin_ShouldUpdateExistingUser() throws Exception {
        // Create the admin user
        String adminUsername = randomUsername();
        User adminUser = createTestUser(adminUsername, "Admin User", "password");
        adminUser = adminUser.withRole(Role.ADMIN);
        userJdbcService.updateUser(adminUser);
        
        // Create a user first
        String originalUsername = randomUsername();
        String originalDisplayName = "Update User";
        String originalPassword = "password123";

        userJdbcService.createUser(new User(originalUsername, originalDisplayName).withPassword(originalPassword));

        User createdUser = userJdbcService.findByUsername(originalUsername).orElseThrow();
        Long userId = createdUser.getId();

        String updatedUsername = randomUsername();
        String updatedDisplayName = "Updated User";
        String updatedPassword = "newpassword123";

        mockMvc.perform(post("/settings/users/update")
                                .param("userId", userId.toString())
                                .param("username", updatedUsername)
                                .param("displayName", updatedDisplayName)
                                .param("password", updatedPassword)
                                .param("role", "ADMIN")
                                .param("preferred_language", "ZH_CN")
                                .param("unit_system", "METRIC")
                                .param("color", "#dcae4a")
                                .with(csrf())
                                .with(user(adminUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: users-list"))
                .andExpect(model().attributeExists("successMessage"))
                .andExpect(model().attributeExists("users"))
                .andExpect(model().attribute("isAdmin", true));

        // Verify user was updated in database
        User updatedUser = userJdbcService.findById(userId).orElseThrow();
        assertThat(updatedUser.getUsername()).isEqualTo(updatedUsername);
        assertThat(updatedUser.getDisplayName()).isEqualTo(updatedDisplayName);
        assertThat(updatedUser.getRole()).isEqualTo(Role.ADMIN);
    }

    @Test
    void deleteUser_AsAdmin_ShouldDeleteUser() throws Exception {
        // Create the admin user
        String adminUsername = randomUsername();
        User adminUser = createTestUser(adminUsername, "Admin User", "password");
        adminUser = adminUser.withRole(Role.ADMIN);
        userJdbcService.updateUser(adminUser);
        
        // Create a user first
        String usernameToDelete = randomUsername();
        String displayName = "Delete User";
        String password = "password123";
        createTestUser(usernameToDelete, displayName, password);

        User createdUser = userJdbcService.findByUsername(usernameToDelete).orElseThrow();
        Long userId = createdUser.getId();

        // Verify user exists before deletion
        assertThat(userJdbcService.findById(userId)).isPresent();

        mockMvc.perform(post("/settings/users/{userId}/delete", userId)
                        .with(csrf())
                        .with(user(adminUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: users-list"))
                .andExpect(model().attributeExists("successMessage"))
                .andExpect(model().attributeExists("users"))
                .andExpect(model().attribute("isAdmin", true));

        // Verify user was deleted from database
        assertThat(userJdbcService.findById(userId)).isEmpty();
    }

    @Test
    void deleteUser_AsRegularUser_ShouldShowAccessDenied() throws Exception {
        // Create the test user as a regular user
        String testUsername = randomUsername();
        User testUser = createTestUser(testUsername, "Test User", "password");

        // Create another user to try to delete
        String usernameToDelete = randomUsername();
        String displayName = "Delete User";
        String password = "password123";
        createTestUser(usernameToDelete, displayName, password);

        User createdUser = userJdbcService.findByUsername(usernameToDelete).orElseThrow();
        Long userId = createdUser.getId();

        mockMvc.perform(post("/settings/users/{userId}/delete", userId)
                        .with(csrf())
                        .with(user(testUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: user-form-page"))
                .andExpect(model().attributeExists("errorMessage"));

        // Verify user was NOT deleted from database
        assertThat(userJdbcService.findById(userId)).isPresent();
    }

    @Test
    void deleteUser_SelfDeletion_ShouldShowError() throws Exception {
        // Create the current user
        String currentUsername = randomUsername();
        String displayName = "Test User";
        String password = "password123";
        createTestUser(currentUsername, displayName, password);

        User currentUser = userJdbcService.findByUsername(currentUsername).orElseThrow();
        Long userId = currentUser.getId();

        mockMvc.perform(post("/settings/users/{userId}/delete", userId)
                        .with(csrf())
                        .with(user(currentUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: user-form-page"))
                .andExpect(model().attributeExists("errorMessage"))
                .andExpect(model().attribute("isAdmin", false));

        // Verify user was NOT deleted from database
        assertThat(userJdbcService.findById(userId)).isPresent();
    }

    @Test
    void getUserForm_AsAdmin_WithoutUserId_ShouldReturnEmptyForm() throws Exception {
        // Create the admin user
        String adminUsername = randomUsername();
        User adminUser = createTestUser(adminUsername, "Admin User", "password");
        adminUser = adminUser.withRole(Role.ADMIN);
        userJdbcService.updateUser(adminUser);
        
        mockMvc.perform(get("/settings/user-form")
                        .with(user(adminUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: user-form-page"))
                .andExpect(model().attributeDoesNotExist("userId"))
                .andExpect(model().attributeDoesNotExist("username"))
                .andExpect(model().attributeDoesNotExist("displayName"))
                .andExpect(model().attribute("isAdmin", true));
    }

    @Test
    void getUserForm_AsRegularUser_WithoutUserId_ShouldShowAccessDenied() throws Exception {
        // Create the test user as a regular user
        String testUsername = randomUsername();
        User testUser = createTestUser(testUsername, "Test User", "password");

        mockMvc.perform(get("/settings/user-form")
                        .with(user(testUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: user-form-page"))
                .andExpect(model().attributeExists("errorMessage"));
    }

    @Test
    void getUserForm_AsAdmin_WithUserId_ShouldReturnPopulatedForm() throws Exception {
        // Create the admin user
        String adminUsername = randomUsername();
        User adminUser = createTestUser(adminUsername, "Admin User", "password");
        adminUser = adminUser.withRole(Role.ADMIN);
        userJdbcService.updateUser(adminUser);
        
        Long userId = 1L;
        String username = "formuser";
        String displayName = "Form User";
        String role = "USER";

        mockMvc.perform(get("/settings/user-form")
                        .param("userId", userId.toString())
                        .param("username", username)
                        .param("displayName", displayName)
                        .param("role", role)
                        .with(user(adminUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: user-form-page"))
                .andExpect(model().attribute("userId", userId))
                .andExpect(model().attribute("username", username))
                .andExpect(model().attribute("displayName", displayName))
                .andExpect(model().attribute("selectedRole", role))
                .andExpect(model().attributeExists("unitSystems"))
                .andExpect(model().attributeExists("selectedUnitSystem"))
                .andExpect(model().attribute("isAdmin", true));
    }

    @Test
    void updateUser_CurrentUser_ShouldSetReloginFlag() throws Exception {
        // Create the current user
        String currentUsername = randomUsername();
        String displayName = "Test User";
        String password = "password123";
        createTestUser(currentUsername, displayName, password);

        User currentUser = userJdbcService.findByUsername(currentUsername).orElseThrow();
        Long userId = currentUser.getId();

        String newUsername = randomUsername();

        mockMvc.perform(post("/settings/users/update")
                                .param("userId", userId.toString())
                                .param("username", newUsername)
                                .param("displayName", displayName)
                                .param("password", password)
                                .param("role", "USER")
                                .param("preferred_language", "DE")
                                .param("unit_system", "METRIC")
                                .param("color", "#dcae4a")
                                .with(csrf())
                                .with(user(currentUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: user-form-page"))
                .andExpect(model().attributeExists("successMessage"))
                .andExpect(model().attribute("requireRelogin", true))
                .andExpect(model().attribute("newUsername", newUsername));

        // Verify user was updated in database
        User updatedUser = userJdbcService.findById(userId).orElseThrow();
        assertThat(updatedUser.getUsername()).isEqualTo(newUsername);
    }

    @Test
    void updateUser_LiveDataOnlyUser_ShouldRemainLiveDataOnly() throws Exception {
        String currentUsername = randomUsername();
        User currentUser = createTestUser(currentUsername, "Test User", "password");
        currentUser = userJdbcService.updateUser(currentUser.withUserType(UserType.LIVE_DATA_ONLY));
        Long userId = currentUser.getId();

        mockMvc.perform(post("/settings/users/update")
                                .param("userId", userId.toString())
                                .param("username", currentUsername)
                                .param("displayName", "Updated Display Name")
                                .param("password", "password")
                                .param("role", "USER")
                                .param("preferred_language", "EN")
                                .param("unit_system", "METRIC")
                                .param("color", "#dcae4a")
                                .with(csrf())
                                .with(user(currentUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: user-form-page"));

        User updatedUser = userJdbcService.findById(userId).orElseThrow();
        assertThat(updatedUser.getUserType()).isEqualTo(UserType.LIVE_DATA_ONLY);
    }

    @Test
    void getUserForm_AsAdmin_WithoutUserId_ShouldIncludeAvailableUsers() throws Exception {
        // Create the admin user
        String adminUsername = randomUsername();
        User adminUser = createTestUser(adminUsername, "Admin User", "password");
        adminUser = adminUser.withRole(Role.ADMIN);
        userJdbcService.updateUser(adminUser);
        
        mockMvc.perform(get("/settings/user-form")
                        .with(user(adminUser)))
                .andExpect(status().isOk())
                .andExpect(view().name("fragments/user-management :: user-form-page"))
                .andExpect(model().attributeExists("unitSystems"))
                .andExpect(model().attribute("selectedLanguage", Language.EN))
                .andExpect(model().attribute("selectedUnitSystem", "METRIC"))
                .andExpect(model().attribute("selectedRole", "USER"))
                .andExpect(model().attribute("isAdmin", true));
    }

    @Test
    void updateUser_AsRegularUser_ShouldNotBeAbleToPromoteThemselves() throws Exception {
        User currentUser = testingService.randomUser();

        mockMvc.perform(post("/settings/users/update")
                                .param("userId", currentUser.getId().toString())
                                .param("username", currentUser.getUsername())
                                .param("displayName", "Test User")
                                .param("role", Role.ADMIN.toString())
                                .param("preferred_language", "EN")
                                .param("unit_system", UnitSystem.METRIC.toString())
                                .param("color", "#dcae4a")
                                .with(csrf())
                                .with(user(currentUser)))
                .andExpectAll(
                        status().isForbidden(),
                        view().name("error")
                );
    }

    @Test
    void updateUser_AsRegularUserNamedLikeAnAdminId_ShouldNotBeAbleToPromoteThemselves() throws Exception {
        User admin = testingService.randomAdmin();
        User currentUser = createTestUser(randomUsername(), "Test User", "password");
        User session = currentUser.withUsername(admin.getId().toString());

        userJdbcService.findById(admin.getId());

        mockMvc.perform(post("/settings/users/update")
                                .param("userId", currentUser.getId().toString())
                                .param("username", currentUser.getUsername())
                                .param("displayName", "Test User")
                                .param("role", Role.ADMIN.toString())
                                .param("preferred_language", "EN")
                                .param("unit_system", UnitSystem.METRIC.toString())
                                .param("color", "#dcae4a")
                                .with(csrf())
                                .with(user(session)));

        assertThat(userJdbcService.findById(currentUser.getId()).orElseThrow().getRole()).isEqualTo(Role.USER);
    }

    @Test
    void updateUser_AsAdmin_ShouldNotDemoteTheLastAdmin() throws Exception {
        User adminUser = userJdbcService.updateUser(createTestUser(randomUsername(), "Admin User", "password").withRole(Role.ADMIN));
        // temporarily make this the only admin
        List<User> otherAdmins = userJdbcService.getAllUsers().stream().filter(u -> u.getRole() == Role.ADMIN && !u.getId().equals(adminUser.getId())).toList();
        otherAdmins.forEach(a -> userJdbcService.updateUser(a.withRole(Role.USER)));
        try {
            mockMvc.perform(post("/settings/users/update").param("userId", adminUser.getId().toString()).param("username", adminUser.getUsername()).param("displayName", "Admin User").param("role", "USER").param("preferred_language", "EN").param("unit_system", "METRIC").param("color", "#dcae4a").with(csrf()).with(user(adminUser))).andExpect(status().isOk()).andExpect(model().attributeExists("errorMessage"));

            assertThat(userJdbcService.findById(adminUser.getId()).orElseThrow().getRole()).isEqualTo(Role.ADMIN);
        } finally {
            otherAdmins.forEach(a -> userJdbcService.findById(a.getId()).ifPresent(current -> userJdbcService.updateUser(current.withRole(Role.ADMIN))));
        }
    }

    @Test
    void updateUser_AsLastAdmin_ShouldUpdateRegularUser() throws Exception {
        User adminUser = userJdbcService.updateUser(createTestUser(randomUsername(), "Admin User", "password").withRole(Role.ADMIN));
        User regularUser = createTestUser(randomUsername(), "Regular User", "password");
        // temporarily make this the only admin
        List<User> otherAdmins = userJdbcService.getAllUsers().stream().filter(u -> u.getRole() == Role.ADMIN && !u.getId().equals(adminUser.getId())).toList();
        otherAdmins.forEach(a -> userJdbcService.updateUser(a.withRole(Role.USER)));
        try {
            mockMvc.perform(post("/settings/users/update")
                                    .param("userId", regularUser.getId().toString())
                                    .param("username", regularUser.getUsername())
                                    .param("displayName", "Renamed User")
                                    .param("role", "USER")
                                    .param("preferred_language", "EN")
                                    .param("unit_system", "METRIC")
                                    .param("color", "#dcae4a")
                                    .with(csrf())
                                    .with(user(adminUser)))
                    .andExpectAll(
                            status().isOk(),
                            model().attributeExists("successMessage")
                    );

            assertThat(userJdbcService.findById(regularUser.getId()).orElseThrow().getDisplayName()).isEqualTo("Renamed User");
        } finally {
            otherAdmins.forEach(a -> userJdbcService.findById(a.getId()).ifPresent(current -> userJdbcService.updateUser(current.withRole(Role.ADMIN))));
        }
    }

    @Test
    void updateUser_AsAdmin_ShouldDemoteAnotherAdminWhileAnAdminRemains() throws Exception {
        User adminUser = userJdbcService.updateUser(createTestUser(randomUsername(), "Admin User", "password").withRole(Role.ADMIN));
        User otherAdmin = userJdbcService.updateUser(createTestUser(randomUsername(), "Other Admin", "password").withRole(Role.ADMIN));

        mockMvc.perform(post("/settings/users/update")
                                .param("userId", otherAdmin.getId().toString())
                                .param("username", otherAdmin.getUsername())
                                .param("displayName", "Other Admin")
                                .param("role", "USER")
                                .param("preferred_language", "EN")
                                .param("unit_system", "METRIC")
                                .param("color", "#dcae4a")
                                .with(csrf())
                                .with(user(adminUser)))
                .andExpectAll(
                        status().isOk(),
                        model().attributeExists("successMessage")
                );

        assertThat(userJdbcService.findById(otherAdmin.getId()).orElseThrow().getRole()).isEqualTo(Role.USER);
    }

    @Test
    void updateUser_WithInvalidColor_ShouldKeepExistingColor() throws Exception {
        String username = randomUsername();
        User currentUser = createTestUser(username, "Test User", "password");

        mockMvc.perform(post("/settings/users/update")
                                .param("userId", currentUser.getId().toString())
                                .param("username", username)
                                .param("displayName", "Test User")
                                .param("preferred_language", "EN")
                                .param("unit_system", "METRIC")
                                .param("color", "red\" onmouseover=\"alert(1)")
                                .with(csrf())
                                .with(user(currentUser)))
                .andExpectAll(
                        status().isPreconditionFailed(),
                        view().name("error")
                );

        assertThat(userSettingsJdbcService.findByUserId(currentUser.getId()).orElseThrow().getColor()).isEqualTo("#e2e2e2");
    }
}
