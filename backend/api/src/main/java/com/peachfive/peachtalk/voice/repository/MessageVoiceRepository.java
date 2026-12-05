package com.peachfive.peachtalk.voice.repository;

import com.peachfive.peachtalk.voice.entity.MessageVoice;
import java.time.OffsetDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

// 답변 음성 (S15P31C109-315). 조회는 findById(messageId)
// 상태 변경은 모두 조건부 한 문장이다. 반환값이 1이면 이 요청이 바꾼 것, 0이면 다른 요청이 먼저 바꿨거나 조건이 맞지 않은 것
// 각 문장은 자기 트랜잭션으로 바로 커밋한다(@Transactional). 백그라운드 합성이 바로 이어서 이 행을 읽고 바꾸기 때문이다
// 시각은 서비스의 Clock 값을 받는다 (테스트에서 시각을 고정할 수 있게).
// requestedAt은 DB(TIMESTAMPTZ, 마이크로초)와 같은 정밀도여야 markReady·markFailed의 비교가 맞으므로, 서비스가 마이크로초로 잘라서 넘긴다
public interface MessageVoiceRepository extends JpaRepository<MessageVoice, Long> {

    // 처음 요청: 행이 없을 때만 GENERATING으로 넣는다 (넣었으면 1, 이미 있었으면 0)
    // 같은 답변 요청이 동시에 와도 오류 없이 한 요청만 1을 받는다
    // (그냥 INSERT면 두 번째가 PK 오류 → PostgreSQL은 그 트랜잭션 전체를 못 쓰게 되어 500이 난다)
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO message_voices (message_id, status, voice_id, storage_key, requested_at)
            VALUES (:messageId, 'GENERATING', :voiceId, NULL, :requestedAt)
            ON CONFLICT (message_id) DO NOTHING
            """, nativeQuery = true)
    int insertGeneratingIfAbsent(@Param("messageId") Long messageId,
                                 @Param("voiceId") String voiceId,
                                 @Param("requestedAt") OffsetDateTime requestedAt);

    // 다시 요청: FAILED이거나, GENERATING인데 기준 시각(staleBefore)보다 먼저 요청된(멈춘) 경우에만 GENERATING으로 되돌린다
    // READY와 아직 진행 중인 GENERATING은 바꾸지 않는다 → 0
    // 음성 ID는 지금 캐릭터 설정으로 다시 적는다
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query(value = """
            UPDATE message_voices
            SET status = 'GENERATING', voice_id = :voiceId, storage_key = NULL, requested_at = :requestedAt
            WHERE message_id = :messageId
              AND (status = 'FAILED' OR (status = 'GENERATING' AND requested_at < :staleBefore))
            """, nativeQuery = true)
    int restartIfRetryable(@Param("messageId") Long messageId,
                           @Param("voiceId") String voiceId,
                           @Param("requestedAt") OffsetDateTime requestedAt,
                           @Param("staleBefore") OffsetDateTime staleBefore);

    // 합성 성공: 이 합성을 시작한 요청(requestedAt)의 GENERATING일 때만 READY로 바꾼다
    // 멈춘 것으로 보고 다시 요청된 뒤 옛 합성이 늦게 끝나면 requestedAt이 달라 0 → 새 요청의 결과를 덮어쓰지 않는다
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query(value = """
            UPDATE message_voices
            SET status = 'READY', storage_key = :storageKey
            WHERE message_id = :messageId AND status = 'GENERATING' AND requested_at = :requestedAt
            """, nativeQuery = true)
    int markReady(@Param("messageId") Long messageId,
                  @Param("requestedAt") OffsetDateTime requestedAt,
                  @Param("storageKey") String storageKey);

    // 합성 실패: 이 합성을 시작한 요청(requestedAt)의 GENERATING일 때만 FAILED로 바꾼다 (0이면 환불도 하지 않는다)
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query(value = """
            UPDATE message_voices
            SET status = 'FAILED'
            WHERE message_id = :messageId AND status = 'GENERATING' AND requested_at = :requestedAt
            """, nativeQuery = true)
    int markFailed(@Param("messageId") Long messageId,
                   @Param("requestedAt") OffsetDateTime requestedAt);
}
