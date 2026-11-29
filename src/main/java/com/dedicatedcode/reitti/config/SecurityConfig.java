package com.dedicatedcode.reitti.config;

import com.dedicatedcode.reitti.config.security.*;
import com.dedicatedcode.reitti.model.Role;
import com.dedicatedcode.reitti.model.security.MagicLinkAccessLevel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.logout.LogoutSuccessHandler;
import org.springframework.security.web.authentication.rememberme.TokenBasedRememberMeServices;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;


@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private static final String ADMIN = Role.ADMIN.name();
    private static final String USER = Role.USER.name();

    private static final String FULL_ACCESS = MagicLinkAccessLevel.FULL_ACCESS.roleName();
    private static final String ONLY_LIVE = MagicLinkAccessLevel.ONLY_LIVE.roleName();
    private static final String ONLY_LIVE_WITH_PHOTOS = MagicLinkAccessLevel.ONLY_LIVE_WITH_PHOTOS.roleName();
    private static final String ONLY_LAST_LOCATION = MagicLinkAccessLevel.ONLY_LAST_LOCATION.roleName();
    private static final String MEMORY_VIEW_ONLY = MagicLinkAccessLevel.MEMORY_VIEW_ONLY.roleName();
    private static final String MEMORY_EDIT_ACCESS = MagicLinkAccessLevel.MEMORY_EDIT_ACCESS.roleName();

    private static final String[] MAP_SHELL_ROLES = {
            ADMIN, USER, FULL_ACCESS, ONLY_LIVE, ONLY_LIVE_WITH_PHOTOS, ONLY_LAST_LOCATION
    };
    private static final String[] MAP_HISTORY_ROLES = {
            ADMIN, USER, FULL_ACCESS, ONLY_LIVE, ONLY_LIVE_WITH_PHOTOS
    };
    private static final String[] MAP_METADATA_ROLES = {
            ADMIN, USER, FULL_ACCESS, ONLY_LIVE, ONLY_LIVE_WITH_PHOTOS, ONLY_LAST_LOCATION,
            MEMORY_VIEW_ONLY, MEMORY_EDIT_ACCESS
    };
    private static final String[] DEVICE_ROLES = {ADMIN, USER, FULL_ACCESS};
    private static final String[] TRIP_ROLES = {ADMIN, USER, FULL_ACCESS};
    private static final String[] MEMORY_ROLES = {
            ADMIN, USER, MEMORY_VIEW_ONLY, MEMORY_EDIT_ACCESS
    };
    private static final String[] MEMORY_EDIT_ROLES = {
            ADMIN, USER, MEMORY_EDIT_ACCESS
    };
    private static final String[] PHOTO_ROLES = {
            ADMIN, USER, FULL_ACCESS, ONLY_LIVE_WITH_PHOTOS, MEMORY_VIEW_ONLY, MEMORY_EDIT_ACCESS
    };
    private static final String[] PANORAMAX_ROLES = {
            ADMIN, USER, FULL_ACCESS, MEMORY_VIEW_ONLY, MEMORY_EDIT_ACCESS
    };

    @Autowired
    private TokenAuthenticationFilter bearerTokenAuthFilter;

    @Autowired
    private UrlTokenAuthenticationFilter urlTokenAuthenticationFilter;

    @Autowired
    private MagicLinkAuthenticationFilter magicLinkAuthenticationFilter;

    @Autowired
    private MagicLinkSessionValidationFilter magicLinkSessionValidationFilter;

    @Autowired
    private CustomAuthenticationSuccessHandler customAuthenticationSuccessHandler;

    @Autowired
    private SetupFilter setupFilter;

    @Autowired
    private LoginAttemptService loginAttemptService;

    @Autowired
    private HtmxAuthenticationEntryPoint authenticationEntryPoint;

    @Autowired(required = false)
    private LogoutSuccessHandler oidcLogoutSuccessHandler;

    @Autowired
    private RememberMeKeyProvider rememberMeKeyProvider;

    @Autowired
    private UserDetailsService userDetailsService;

    @Bean
    public TokenBasedRememberMeServices rememberMeServices() {
        TokenBasedRememberMeServices services = new SsoSafeTokenBasedRememberMeServices(userDetailsService, rememberMeKeyProvider);
        services.setTokenValiditySeconds(2592000); // 30 days
        services.setParameter("remember-me");
        services.setCookieCustomizer(cookie -> cookie.setAttribute("SameSite", "Lax"));
        return services;
    }

    private static RequestMatcher tokenAuthenticatedRequest() {
        return request -> {
            String apiToken = request.getHeader("X-API-Token");
            if (apiToken != null && !apiToken.isBlank()) {
                return true;
            }
            String authHeader = request.getHeader("Authorization");
            if (authHeader != null && !authHeader.isBlank()) {
                return true;
            }
            // Device clients authenticate via ?token= under /api/ (UrlTokenAuthenticationFilter),
            // they cannot obtain a CSRF token and must stay exempt.
            String urlToken = request.getParameter("token");
            if (urlToken == null || urlToken.isBlank()) {
                return false;
            }
            String path = request.getRequestURI().substring(request.getContextPath().length());
            return path.startsWith("/api/");
        };
    }

    @Bean
    public CsrfTokenRepository csrfTokenRepository() {
        return CookieCsrfTokenRepository.withHttpOnlyFalse();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, CsrfTokenRepository csrfTokenRepository) throws Exception {
        http
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers("/login", "/access", "/error").permitAll()
                        .requestMatchers("/css/**", "/js/**", "/images/**", "/fonts/**", "/img/**",
                                         "/error/magic-link/**", "/setup/**").permitAll()
                        .requestMatchers("/actuator/health").permitAll()
                        .requestMatchers("/api/v1/reitti-integration/notify/**").permitAll()
                        .requestMatchers(HttpMethod.GET,
                                         "/api/v2/locations/metadata/*/device/**",
                                         "/api/v3/locations/stream/*/device/**").hasAnyRole(DEVICE_ROLES)
                        .requestMatchers("/", "/user-css/**", "/manifest.json", "/events/**").hasAnyRole(MAP_SHELL_ROLES)
                        .requestMatchers(HttpMethod.GET,
                                         "/timeline/content/range",
                                         "/timeline/user-selection",
                                         "/api/avatars/**",
                                         "/notifications/pending",
                                         "/api/v1/extensions/**").hasAnyRole(MAP_SHELL_ROLES)
                        .requestMatchers(HttpMethod.GET, "/api/v2/locations/metadata/**").hasAnyRole(MAP_METADATA_ROLES)
                        .requestMatchers(HttpMethod.GET, "/api/v2/coverage/cells/**").hasAnyRole(MAP_HISTORY_ROLES)
                        .requestMatchers(HttpMethod.GET, "/api/v1/visits/**").hasAnyRole(MAP_HISTORY_ROLES)
                        .requestMatchers(HttpMethod.GET, "/api/v2/trips/**").hasAnyRole(TRIP_ROLES)
                        .requestMatchers("/settings/logging",
                                         "/settings/logging/**",
                                         "/settings/geocode-services",
                                         "/settings/geocode-services/**",
                                         "/settings/extensions",
                                         "/settings/extensions/**").hasRole(ADMIN)
                        .requestMatchers("/settings/**").hasAnyRole(ADMIN, USER)
                        .requestMatchers("/api/v1/photos/**").hasAnyRole(PHOTO_ROLES)

                        .requestMatchers("/memories/all",
                                         "/memories/year/**",
                                         "/memories/years-navigation",
                                         "/memories/new",
                                         "/memories/*/edit",
                                         "/memories/*/share",
                                         "/memories/*/share/**",
                                         "/memories/*/recalculate").hasAnyRole(ADMIN, USER)
                        .requestMatchers(HttpMethod.POST, "/memories", "/memories/*").hasAnyRole(ADMIN, USER)
                        .requestMatchers(HttpMethod.DELETE, "/memories/*").hasAnyRole(ADMIN, USER)
                        .requestMatchers("/memories/{id}", "/memories/fragments/empty").hasAnyRole(MEMORY_ROLES)
                        .requestMatchers("/memories/*/blocks/**").hasAnyRole(MEMORY_EDIT_ROLES)

                        .requestMatchers("/api/v2/locations/stream/**").hasAnyRole(
                                ADMIN, USER, FULL_ACCESS, MEMORY_VIEW_ONLY, MEMORY_EDIT_ACCESS)
                        .requestMatchers("/api/v3/locations/stream/**").hasAnyRole(
                                ADMIN, USER, FULL_ACCESS, ONLY_LIVE, ONLY_LIVE_WITH_PHOTOS,
                                MEMORY_VIEW_ONLY, MEMORY_EDIT_ACCESS)
                        .requestMatchers("/api/v2/memories/**").hasAnyRole(MEMORY_ROLES)
                        .requestMatchers("/panoramax/**", "/api/v1/panoramax/**").hasAnyRole(PANORAMAX_ROLES)
                        .requestMatchers("/api/v1/tiles/**").authenticated()
                        .anyRequest().hasAnyRole(ADMIN, USER)
                )
                .addFilterBefore(magicLinkSessionValidationFilter, AuthorizationFilter.class)
                .addFilterBefore(magicLinkAuthenticationFilter, MagicLinkSessionValidationFilter.class)
                .addFilterBefore(bearerTokenAuthFilter, MagicLinkAuthenticationFilter.class)
                .addFilterBefore(urlTokenAuthenticationFilter, TokenAuthenticationFilter.class)
                .addFilterBefore(setupFilter, MagicLinkSessionValidationFilter.class)
                .addFilterBefore(new LoginThrottleFilter(loginAttemptService), UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(new CsrfCookieFilter(csrfTokenRepository), CsrfFilter.class)
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokenRepository)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .ignoringRequestMatchers(tokenAuthenticatedRequest(), PathPatternRequestMatcher.withDefaults().matcher("/api/v1/reitti-integration/notify/**")))
                .formLogin(form -> form
                        .loginPage("/login")
                        .successHandler(customAuthenticationSuccessHandler)
                )
                .rememberMe(rememberMe -> rememberMe
                        .key(rememberMeKeyProvider.getKey())
                        .rememberMeServices(rememberMeServices())
                )
                .exceptionHandling(exceptionHandling -> exceptionHandling.authenticationEntryPoint(authenticationEntryPoint))
                .logout(logout -> {
                    if (oidcLogoutSuccessHandler != null) {
                        logout.logoutSuccessHandler(oidcLogoutSuccessHandler);
                    }
                    logout.deleteCookies("JSESSIONID", "remember-me", "XSRF-TOKEN")
                          .permitAll();
                });

        // Apply OAuth2 configuration if OIDC is enabled
        if (oidcLogoutSuccessHandler != null) {
            http.oauth2Login(oauth2 -> oauth2
                    .loginPage("/login")
                    .successHandler(customAuthenticationSuccessHandler)
            )
            .oauth2Client(Customizer.withDefaults())
            .oidcLogout((logout) -> logout.backChannel(Customizer.withDefaults()));
        }

        return http.build();
    }
}
