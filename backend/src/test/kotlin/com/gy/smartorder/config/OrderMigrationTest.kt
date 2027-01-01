package com.gy.smartorder.config

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource

/**
 * 이미 주문이 쌓인 DB에 새 마이그레이션을 올리는 경우를 본다. 옛 버전까지만 적용한 스키마에 행을 넣고 나머지를 적용한다.
 * [FlywaySchemaValidationTest]와 같은 PostgreSQL을 쓰되 테스트마다 전용 스키마를 만들고 지운다.
 */
@EnabledIfEnvironmentVariable(named = "SMARTORDER_IT_FLYWAY_URL", matches = "jdbc:postgresql:.+")
class OrderMigrationTest {

    private val schema = "migration_${System.nanoTime()}"
    private val dataSource by lazy {
        DriverManagerDataSource(
            System.getenv("SMARTORDER_IT_FLYWAY_URL") + "?currentSchema=$schema",
            System.getenv("SMARTORDER_IT_FLYWAY_USER") ?: "postgres",
            System.getenv("SMARTORDER_IT_FLYWAY_PASSWORD") ?: "postgres",
        )
    }
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private fun migrate(target: String) = Flyway.configure()
        .dataSource(dataSource).schemas(schema).locations("classpath:db/migration").target(target)
        .load().migrate()

    @BeforeEach
    fun setUp() {
        migrate("3")
        jdbc.update(
            "insert into store (id, name, address, phone, status, business_number, latitude, longitude, " +
                "estimated_preparation_minutes, is_auto_accept, open_time, close_time, description, created_at, updated_at) " +
                "values (1, '옛 매장', '서울', '02-0000-0000', 'OPEN', 'MIG-1', 37.5, 127, 10, true, '09:00', '22:00', '', now(), now())",
        )
    }

    @AfterEach
    fun tearDown() {
        jdbc.execute("drop schema if exists $schema cascade")
    }

    private fun insertOrder(id: Long, totalPrice: Int, status: String = "PENDING") = jdbc.update(
        "insert into orders (id, store_id, member_id, total_price, status, packaging_type, use_stamp, idempotency_key, created_at, updated_at) " +
            "values (?, 1, 1, ?, ?, 'TAKE_OUT', false, ?, now() - interval '30 days', now() - interval '30 days')",
        id, totalPrice, status, "mig-$id",
    )

    private fun insertItem(orderId: Long, price: Int, quantity: Int, totalPrice: Int) = jdbc.update(
        "insert into order_item (order_id, menu_id, menu_name, price, quantity, total_price) values (?, 1, '라떼', ?, ?, ?)",
        orderId, price, quantity, totalPrice,
    )

    @Test
    fun `금액이 넘친 옛 주문이 있어도 V4가 적용되고, 그 뒤로는 틀린 금액을 저장할 수 없다`() {
        insertOrder(1, totalPrice = 0)
        insertItem(1, price = 4500, quantity = 477_219, totalPrice = 4500 * 477_219)

        migrate("4")

        assertThat(jdbc.queryForObject("select total_price from order_item where order_id = 1", Int::class.java)).isNegative()
        jdbc.update("update orders set status = 'CANCELLED' where id = 1")
        insertItem(1, price = 4500, quantity = 2, totalPrice = 9000)

        assertThatThrownBy { insertItem(1, 4500, 477_219, 4500 * 477_219) }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy { insertItem(1, 4500, 2, 4500) }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy { insertItem(1, 4500, 0, 0) }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy { insertOrder(2, totalPrice = -1) }.isInstanceOf(DataIntegrityViolationException::class.java)
    }

    @Test
    fun `V5는 결제된 주문과 결제 기록 없는 옛 PENDING 주문을 바꾸지 않고 만료 대상으로도 만들지 않는다`() {
        migrate("4")
        insertOrder(1, totalPrice = 4500)
        jdbc.update("insert into payment (order_id, payment_key, amount, approved_at) values (1, 'mig-pay', 4500, now())")
        insertOrder(2, totalPrice = 4500)
        insertOrder(3, totalPrice = 4500, status = "PICKED_UP")
        val before = jdbc.queryForList("select id, status, updated_at from orders order by id")

        migrate("5")

        assertThat(jdbc.queryForList("select id, status, updated_at from orders order by id")).isEqualTo(before)
        assertThat(jdbc.queryForObject("select count(*) from orders where payment_expires_at is not null", Int::class.java)).isZero()
    }

    @Test
    fun `V8은 이미 접수를 기다리던 주문을 자동 취소 대상으로 만들지 않는다`() {
        migrate("7")
        insertOrder(1, totalPrice = 4500)
        val before = jdbc.queryForList("select id, status, updated_at from orders")

        migrate("8")

        assertThat(jdbc.queryForList("select id, status, updated_at from orders")).isEqualTo(before)
        assertThat(jdbc.queryForObject("select count(*) from orders where accept_expires_at is not null", Int::class.java)).isZero()
    }
}
