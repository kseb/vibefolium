package name.abuchen.portfolio.headless;

import org.junit.jupiter.api.Tag;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Tag("integration") //$NON-NLS-1$
@Testcontainers(disabledWithoutDocker = true)
abstract class PostgresIntegrationTest
{
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine") //$NON-NLS-1$
                    .withDatabaseName("portfolio_test") //$NON-NLS-1$
                    .withUsername("portfolio") //$NON-NLS-1$
                    .withPassword("portfolio"); //$NON-NLS-1$

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry)
    {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl); //$NON-NLS-1$
        registry.add("spring.datasource.username", POSTGRES::getUsername); //$NON-NLS-1$
        registry.add("spring.datasource.password", POSTGRES::getPassword); //$NON-NLS-1$
        registry.add("portfolio.access.pocket-id-api-key", () -> "test-directory-key"); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
