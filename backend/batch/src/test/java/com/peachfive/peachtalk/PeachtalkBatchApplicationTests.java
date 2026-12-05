package com.peachfive.peachtalk;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 배치 서버가 로컬 DB로 뜨고, Spring Batch 메타 테이블이 batch 스키마에 생기는지 확인한다 (S15P31C109-277).
 * 메인 API의 PeachtalkApplicationTests처럼 DB가 실행 중이어야 한다.
 */
@SpringBootTest
class PeachtalkBatchApplicationTests {

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Test
	void contextLoads() {
	}

	@Test
	void createsBatchMetaTablesInBatchSchema() {
		Integer count = jdbcTemplate.queryForObject(
				"SELECT count(*) FROM information_schema.tables WHERE table_schema = 'batch' AND table_name = 'batch_job_instance'",
				Integer.class);
		assertThat(count).isEqualTo(1);
	}
}
