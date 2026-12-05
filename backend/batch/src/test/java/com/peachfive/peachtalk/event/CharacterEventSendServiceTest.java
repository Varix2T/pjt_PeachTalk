package com.peachfive.peachtalk.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.peachfive.peachtalk.event.CharacterEventSendService.Outcome;
import com.peachfive.peachtalk.event.entity.CharacterEventDelivery;
import com.peachfive.peachtalk.event.entity.CharacterEventDeliveryStatus;
import com.peachfive.peachtalk.event.repository.CharacterEventDeliveryRepository;
import com.peachfive.peachtalk.event.repository.CharacterEventRepository;
import com.peachfive.peachtalk.proactive.push.ProactivePushService;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * 캐릭터 이벤트 메시지 펼치기·보내기·끝내기 (S15P31C109-418, 설계: backend/docs/character-event-message.md 2절).
 * 실제 DB·Redis로 확인한다(둘 다 실행 중이어야 한다). 푸시는 가짜로 바꿔 불렸는지만 본다.
 * 캐릭터는 테스트마다 새로 만들어 로컬 DB의 다른 대화방과 섞이지 않게 한다.
 * @Transactional: 테스트마다 끝나면 DB는 롤백되고, 잠금도 롤백 뒤 풀린다.
 * 스케줄러는 꺼서(cron "-") 테스트 중에 실제 잡이 돌지 않게 한다.
 */
@SpringBootTest(properties = {
        "peachtalk.event.send-cron=-", "peachtalk.proactive.send-cron=-", "peachtalk.proactive.scan-cron=-"})
@Transactional
class CharacterEventSendServiceTest {

    @Autowired private CharacterEventSendService service;
    @Autowired private CharacterEventRepository eventRepository;
    @Autowired private CharacterEventDeliveryRepository deliveryRepository;
    @Autowired private CharacterEventProperties properties;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private EntityManager entityManager;
    @MockitoBean private ProactivePushService pushService;

    private long characterId;
    private final List<String> lockKeys = new java.util.ArrayList<>();

    @BeforeEach
    void setUp() {
        characterId = character();
    }

    @AfterEach
    void releaseLocks() {
        lockKeys.forEach(redisTemplate::delete);
    }

    // ===== 펼치기 =====

    @Test
    void 펼치면_그_캐릭터와_대화방이_있는_활성_회원만_PENDING으로_들어가고_SENDING이_된다() {
        long active = member("ACTIVE", "하나");
        long activeRoom = conversation(active, characterId);
        long suspended = member("SUSPENDED", "둘");
        conversation(suspended, characterId);
        long withdrawn = member("WITHDRAWN", "셋");
        conversation(withdrawn, characterId);
        long otherCharacterFan = member("ACTIVE", "넷");
        conversation(otherCharacterFan, character());   // 다른 캐릭터와만 대화
        long eventId = event("안녕 {닉네임}", "SCHEDULED");

        service.expand(eventId);

        assertThat(status(eventId)).isEqualTo("SENDING");
        List<long[]> rows = jdbcTemplate.query(
                "SELECT member_id, conversation_id FROM character_event_deliveries WHERE event_id = ? AND status = 'PENDING'",
                (rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}, eventId);
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()).containsExactly(active, activeRoom);

        // 다시 넣어도 한 회원에 한 줄뿐이다
        assertThat(deliveryRepository.insertRecipients(eventId, characterId)).isZero();
    }

    @Test
    void 등록_뒤_캐릭터를_숨겼으면_펼치지_않고_CANCELED() {
        conversation(member("ACTIVE", "하나"), characterId);
        long eventId = event("본문", "SCHEDULED");
        jdbcTemplate.update("UPDATE characters SET hidden_at = now() WHERE id = ?", characterId);

        service.expand(eventId);

        assertThat(status(eventId)).isEqualTo("CANCELED");
        assertThat(deliveryCount(eventId)).isZero();
    }

    @Test
    void 이미_취소된_이벤트는_펼치지_않는다() {
        conversation(member("ACTIVE", "하나"), characterId);
        long eventId = event("본문", "CANCELED");

        service.expand(eventId);

        assertThat(status(eventId)).isEqualTo("CANCELED");
        assertThat(deliveryCount(eventId)).isZero();
    }

    // ===== 보내기 =====

    @Test
    void 보내면_닉네임을_바꾼_캐릭터_메시지를_저장하고_SENT_IDLE_계획만_취소하고_푸시한다() {
        long memberId = member("ACTIVE", "복숭아");
        long room = conversation(memberId, characterId);
        long idlePlan = plan(room, "IDLE");
        long eventId = sendingEventWith("{닉네임}! MV 나왔어 {닉네임}");

        Outcome outcome = service.deliver(pendingOf(eventId));

        assertThat(outcome).isEqualTo(Outcome.SENT);
        entityManager.flush();
        var message = jdbcTemplate.queryForMap(
                "SELECT role, text, character_event_id FROM messages WHERE conversation_id = ?", room);
        assertThat(message.get("role")).isEqualTo("ASSISTANT");
        String nickname = nickname(memberId);
        assertThat(message.get("text")).isEqualTo(nickname + "! MV 나왔어 " + nickname);
        assertThat(((Number) message.get("character_event_id")).longValue()).isEqualTo(eventId);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM character_event_deliveries WHERE event_id = ?", String.class, eventId))
                .isEqualTo("SENT");
        assertThat(planStatus(idlePlan)).isEqualTo("CANCELED");
        verify(pushService).sendAfterCommit(any(), any(), any());
    }

    @Test
    void 일정_기반_계획은_보내도_그대로_둔다() {
        long memberId = member("ACTIVE", "하나");
        long room = conversation(memberId, characterId);
        long schedulePlan = plan(room, "SCHEDULE");
        long eventId = sendingEventWith("본문");

        service.deliver(pendingOf(eventId));
        entityManager.flush();

        assertThat(planStatus(schedulePlan)).isEqualTo("PLANNED");
    }

    @Test
    void 대화방_잠금을_못_잡으면_PENDING으로_남고_상한에_닿으면_FAILED() {
        long memberId = member("ACTIVE", "하나");
        long room = conversation(memberId, characterId);
        long eventId = sendingEventWith("본문");
        holdLock(room, "client-message-1");   // 사용자가 답변을 기다리는 중

        assertThat(service.deliver(pendingOf(eventId))).isEqualTo(Outcome.RETRY);
        entityManager.flush();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT attempts FROM character_event_deliveries WHERE event_id = ?", Integer.class, eventId))
                .isEqualTo(1);

        jdbcTemplate.update("UPDATE character_event_deliveries SET attempts = ? WHERE event_id = ?",
                properties.lockMaxAttempts() - 1, eventId);
        entityManager.clear();
        assertThat(service.deliver(pendingOf(eventId))).isEqualTo(Outcome.FAILED);
        entityManager.flush();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM character_event_deliveries WHERE event_id = ?", String.class, eventId))
                .isEqualTo("FAILED");
        assertThat(messageCount(room)).isZero();
        assertThat(redisTemplate.opsForValue().get("chat:lock:" + room)).isEqualTo("client-message-1");
        verify(pushService, never()).sendAfterCommit(any(), any(), any());
    }

    @Test
    void 선제발화가_잠금을_쥐고_있어도_보류한다() {
        long memberId = member("ACTIVE", "하나");
        long room = conversation(memberId, characterId);
        long eventId = sendingEventWith("본문");
        holdLock(room, "proactive:1:abc");

        assertThat(service.deliver(pendingOf(eventId))).isEqualTo(Outcome.RETRY);
        assertThat(messageCount(room)).isZero();
    }

    @Test
    void 펼친_뒤_이용_제한된_회원에게는_보내지_않는다() {
        long memberId = member("ACTIVE", "하나");
        long room = conversation(memberId, characterId);
        long eventId = sendingEventWith("본문");
        jdbcTemplate.update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", memberId);
        entityManager.clear();

        assertThat(service.deliver(pendingOf(eventId))).isEqualTo(Outcome.FAILED);
        entityManager.flush();
        assertThat(messageCount(room)).isZero();
        verify(pushService, never()).sendAfterCommit(any(), any(), any());
    }

    // ===== 끝내기 =====

    @Test
    void 남은_PENDING이_없는_SENDING만_DONE이_된다() {
        long memberA = member("ACTIVE", "하나");
        conversation(memberA, characterId);
        long memberB = member("ACTIVE", "둘");
        conversation(memberB, characterId);

        long stillSending = event("본문", "SCHEDULED");
        service.expand(stillSending);                       // 둘 다 PENDING
        long finished = event("본문", "SCHEDULED");
        service.expand(finished);
        jdbcTemplate.update("UPDATE character_event_deliveries SET status = 'FAILED' WHERE event_id = ?", finished);
        long noRecipients = event("본문", "SENDING");     // 대상 0명

        eventRepository.finishSendingWithoutPending();

        assertThat(status(stillSending)).isEqualTo("SENDING");
        assertThat(status(finished)).isEqualTo("DONE");
        assertThat(status(noRecipients)).isEqualTo("DONE");
    }

    @Test
    void 이번_실행에서_본_발송_뒤의_PENDING만_집는다() {
        long memberA = member("ACTIVE", "하나");
        conversation(memberA, characterId);
        long memberB = member("ACTIVE", "둘");
        conversation(memberB, characterId);
        long eventId = event("본문", "SCHEDULED");
        service.expand(eventId);
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM character_event_deliveries WHERE event_id = ? ORDER BY id", Long.class, eventId);

        assertThat(deliveryRepository.findFirstByStatusAndIdGreaterThanOrderByIdAsc(
                CharacterEventDeliveryStatus.PENDING, ids.get(0))).get()
                .extracting(CharacterEventDelivery::getId).isEqualTo(ids.get(1));
        assertThat(deliveryRepository.findFirstByStatusAndIdGreaterThanOrderByIdAsc(
                CharacterEventDeliveryStatus.PENDING, ids.get(1))).isEmpty();
    }

    // ===== 도우미 =====

    private long character() {
        String code = "evt-" + UUID.randomUUID().toString().substring(0, 8);
        return jdbcTemplate.queryForObject("""
                INSERT INTO characters (group_id, code, name, name_en, short_bio, bio, initial_message,
                                        theme_color, avatar_bg_color, persona_profile, persona_version)
                VALUES ((SELECT id FROM character_groups ORDER BY id LIMIT 1), ?, '이벤트', 'EVENT', '한 줄 소개',
                        '상세 소개', '안녕!', '#FF8FA3', '#FFE5EC', '이름: 이벤트', 1)
                RETURNING id
                """, Long.class, code);
    }

    private long member(String status, String nickname) {
        String unique = UUID.randomUUID().toString().substring(0, 10);
        // 탈퇴 회원은 탈퇴 시각이 있어야 한다 (DB 제약 ck_members_withdrawn)
        return jdbcTemplate.queryForObject("""
                INSERT INTO members (email, password_hash, nickname, birthday, status, withdrawn_at)
                VALUES (?, 'x', ?, DATE '2000-01-01', ?, CASE WHEN ? = 'WITHDRAWN' THEN now() END) RETURNING id
                """, Long.class, unique + "@test.local", nickname + unique.substring(0, 4), status, status);
    }

    private long conversation(long memberId, long ofCharacterId) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO conversations (member_id, character_id) VALUES (?, ?) RETURNING id",
                Long.class, memberId, ofCharacterId);
    }

    private long event(String body, String status) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO character_events (character_id, title, body, send_at, status)
                VALUES (?, '공지', ?, now() - interval '1 minute', ?) RETURNING id
                """, Long.class, characterId, body, status);
    }

    // 그 캐릭터와 대화방이 있는 회원에게 펼쳐진 SENDING 이벤트
    private long sendingEventWith(String body) {
        long eventId = event(body, "SCHEDULED");
        service.expand(eventId);
        return eventId;
    }

    private String nickname(long memberId) {
        return jdbcTemplate.queryForObject("SELECT nickname FROM members WHERE id = ?", String.class, memberId);
    }

    private CharacterEventDelivery pendingOf(long eventId) {
        Long id = jdbcTemplate.queryForObject(
                "SELECT id FROM character_event_deliveries WHERE event_id = ? AND status = 'PENDING'",
                Long.class, eventId);
        return deliveryRepository.findById(id).orElseThrow();
    }

    private long plan(long conversationId, String trigger) {
        boolean schedule = "SCHEDULE".equals(trigger);
        return jdbcTemplate.queryForObject("""
                INSERT INTO proactive_plans (conversation_id, send_at, status, trigger_type, schedule_id, schedule_version)
                VALUES (?, now() + interval '3 hours', 'PLANNED', ?, ?, ?) RETURNING id
                """, Long.class, conversationId, trigger, schedule ? -conversationId : null,
                schedule ? -conversationId : null);
    }

    private void holdLock(long conversationId, String holder) {
        String key = "chat:lock:" + conversationId;
        lockKeys.add(key);
        redisTemplate.opsForValue().set(key, holder, Duration.ofSeconds(60));
    }

    private String status(long eventId) {
        entityManager.flush();
        return jdbcTemplate.queryForObject("SELECT status FROM character_events WHERE id = ?", String.class, eventId);
    }

    private String planStatus(long planId) {
        return jdbcTemplate.queryForObject("SELECT status FROM proactive_plans WHERE id = ?", String.class, planId);
    }

    private int deliveryCount(long eventId) {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM character_event_deliveries WHERE event_id = ?", Integer.class, eventId);
    }

    private int messageCount(long conversationId) {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM messages WHERE conversation_id = ?", Integer.class, conversationId);
    }
}
