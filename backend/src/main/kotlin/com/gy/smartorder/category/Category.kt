package com.gy.smartorder.category

import com.gy.smartorder.store.Store
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import org.springframework.data.annotation.CreatedDate
import org.springframework.data.annotation.LastModifiedDate
import org.springframework.data.jpa.domain.support.AuditingEntityListener
import java.time.LocalDateTime

@Entity
@Table(
    name = "category",
    indexes = [
        Index(name = "idx_category_store_order", columnList = "store_id, `order`")
    ]
)
@EntityListeners(AuditingEntityListener::class)
class Category (
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long = 0L,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "store_id", nullable = false)
    var store: Store,

    @Column(nullable = false, length = 50)
    var name: String,

    // `order`는 SQL 예약어라 따옴표로 감싸야 한다(Hibernate 백틱 = DB 방언에 맞는 인용 부호). V1__init.sql도 "order"로 만든다.
    @Column(name = "`order`", nullable = false)
    var order: Int = 0,

    @CreatedDate
    @Column(nullable = false, updatable = false)
    var createdAt: LocalDateTime = LocalDateTime.now(),

    @LastModifiedDate
    @Column(nullable = false)
    var updatedAt: LocalDateTime = LocalDateTime.now(),
)
{
    fun updateInfo(name: String, order: Int) {
        this.name = name
        this.order = order
    }
}