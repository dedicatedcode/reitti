package com.dedicatedcode.reitti.e2e;

import com.dedicatedcode.reitti.TestConfiguration;
import com.dedicatedcode.reitti.TestContainerConfiguration;
import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Isolated Spring Boot context for browser E2E tests (without MockMvc) so that
 * MockMvc's {@code .with(csrf())} post-processor from other integration tests
 * cannot mutate {@code CsrfFilter}'s token repository in the same JVM.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@ActiveProfiles("test")
@Import({TestContainerConfiguration.class, TestConfiguration.class})
@Tag("e2e")
public @interface E2ETest {
}
