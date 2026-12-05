package com.peachfive.peachtalk.voice;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageEmotion;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.voice.service.VoiceStateReader;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

// 채팅 메시지 응답용 음성 상태 묶음 조회 (S15P31C109-328). 규칙은 VOICE-2와 같다 (VoiceStateTest 참고)
// 합성 중 기준 시간은 application.properties의 3분
@SpringBootTest
@Transactional
class VoiceStateReaderTest {

    @Autowired private VoiceStateReader voiceStateReader;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private Long conversationId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Long memberId = memberRepository.saveAndFlush(new Member("voicereader-" + suffix + "@example.com", "hashed",
                "r" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
        Long characterId = characterRepository.findAll().stream()
                .filter(c -> c.getVoiceId() != null)
                .map(Character::getId)
                .findFirst()
                .orElseThrow();
        conversationId = conversationRepository.saveAndFlush(new Conversation(memberId, characterId)).getId();
    }

    private Message answer() {
        return messageRepository.saveAndFlush(
                new Message(conversationId, MessageRole.ASSISTANT, "오늘 많이 힘들었겠다.", MessageEmotion.HAPPY));
    }

    private void voiceRow(Message message, String status, OffsetDateTime requestedAt) {
        entityManager.flush();
        jdbcTemplate.update("INSERT INTO message_voices (message_id, status, voice_id, storage_key, requested_at) "
                        + "VALUES (?, ?, 'niah_voice', ?, ?)",
                message.getId(), status, "READY".equals(status) ? "chat-audio/1/" + message.getId() + ".wav" : null,
                requestedAt);
        entityManager.clear();
    }

    // 다섯 경우를 한 번에 넘겨 각각 맞는 값이 나오는지 본다
    @Test
    void statesOf_mapsEveryCase() {
        OffsetDateTime now = OffsetDateTime.now();
        Message none = answer();
        Message generating = answer();
        Message stale = answer();
        Message ready = answer();
        Message failed = answer();
        voiceRow(generating, "GENERATING", now.minusSeconds(10));
        voiceRow(stale, "GENERATING", now.minusMinutes(4));
        voiceRow(ready, "READY", now.minusMinutes(10));
        voiceRow(failed, "FAILED", now.minusMinutes(1));

        Map<Long, String> states = voiceStateReader.statesOf(
                List.of(none.getId(), generating.getId(), stale.getId(), ready.getId(), failed.getId()));

        assertThat(states).containsExactlyInAnyOrderEntriesOf(Map.of(
                none.getId(), "none",
                generating.getId(), "generating",
                stale.getId(), "failed",
                ready.getId(), "ready",
                failed.getId(), "failed"));
    }

    // 없는 메시지 ID도 none으로 들어간다 (넘긴 ID는 모두 결과에 있다)
    @Test
    void statesOf_unknownId_isNone() {
        assertThat(voiceStateReader.statesOf(List.of(-1L))).containsExactlyEntriesOf(Map.of(-1L, "none"));
    }

    @Test
    void statesOf_empty_returnsEmptyWithoutQuery() {
        assertThat(voiceStateReader.statesOf(List.of())).isEmpty();
    }
}
