package com.gy.smartorder.config

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource

/**
 * prod처럼 Flyway 마이그레이션(V1, V2, ...)으로 빈 PostgreSQL에 스키마를 만들고 Hibernate `validate`로
 * 엔티티와 맞는지 본다. 엔티티에 컬럼을 더하고 마이그레이션을 빠뜨리면 컨텍스트가 뜨지 않아 실패한다.
 * 테스트 전용 데이터베이스가 필요해서 `SMARTORDER_IT_FLYWAY_URL`이 있을 때만 돈다(이미 적용된 버전은 건너뛴다).
 *   docker exec so4-pg psql -U postgres -c "CREATE DATABASE smartorder_flyway"
 *   SMARTORDER_IT_FLYWAY_URL=jdbc:postgresql://localhost:26050/smartorder_flyway ./gradlew test --tests '*FlywaySchemaValidationTest'
 */
@SpringBootTest(
    properties = [
        "spring.flyway.enabled=true",
        "spring.flyway.locations=classpath:db/migration",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.batch.jdbc.initialize-schema=never",
    ],
)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "SMARTORDER_IT_FLYWAY_URL", matches = "jdbc:postgresql:.+")
class FlywaySchemaValidationTest @Autowired constructor(
    private val flyway: Flyway,
) {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun datasource(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { System.getenv("SMARTORDER_IT_FLYWAY_URL") }
            registry.add("spring.datasource.driver-class-name") { "org.postgresql.Driver" }
            registry.add("spring.datasource.username") { System.getenv("SMARTORDER_IT_FLYWAY_USER") ?: "postgres" }
            registry.add("spring.datasource.password") { System.getenv("SMARTORDER_IT_FLYWAY_PASSWORD") ?: "postgres" }
        }
    }

    @Test
    fun `모든 마이그레이션이 적용되고 엔티티와 스키마가 일치한다`() {
        // 컨텍스트가 떴다는 것 자체가 validate 통과다. 적용된 마이그레이션이 최신 버전까지 왔는지만 확인한다.
        val applied = flyway.info().applied().map { it.version.version }
        assertThat(applied).contains("1", "2", "3", "4", "5", "6")
        assertThat(flyway.info().pending()).isEmpty()
    }
}
