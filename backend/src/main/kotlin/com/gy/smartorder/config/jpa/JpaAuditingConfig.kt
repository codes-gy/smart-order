package com.gy.smartorder.config.jpa

import org.springframework.context.annotation.Configuration
import org.springframework.data.jpa.repository.config.EnableJpaAuditing

/**
 * 엔티티의 @CreatedDate/@LastModifiedDate(AuditingEntityListener)를 켠다.
 * 메인 애플리케이션 클래스가 아니라 별도 설정 클래스에 두는 이유: @WebMvcTest 같은 슬라이스 테스트는
 * JPA 메타모델 없이 뜨는데, @SpringBootApplication에 붙이면 그 테스트들까지 감사 빈을 요구해 깨진다.
 */
@Configuration
@EnableJpaAuditing
class JpaAuditingConfig
