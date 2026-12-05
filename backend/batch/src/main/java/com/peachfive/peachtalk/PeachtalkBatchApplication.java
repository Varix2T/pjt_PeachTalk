package com.peachfive.peachtalk;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 선제발화 배치 서버 (S15P31C109-277). 메인 API({@code PeachtalkApplication})와 별개로 뜬다.
 * 기준 패키지가 메인 API와 같아서 common 모듈의 엔티티·리포지토리가 그대로 잡힌다.
 */
@SpringBootApplication
public class PeachtalkBatchApplication {

	public static void main(String[] args) {
		SpringApplication.run(PeachtalkBatchApplication.class, args);
	}

}
