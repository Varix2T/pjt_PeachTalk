package com.peachfive.peachtalk.photocard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.dto.AiChatResponse;
import com.peachfive.peachtalk.chat.dto.AiChatResponse.Answer;
import com.peachfive.peachtalk.chat.dto.AiChatResponse.Blocked;
import com.peachfive.peachtalk.chat.dto.SendMessageRequest;
import com.peachfive.peachtalk.chat.service.AiClient;
import com.peachfive.peachtalk.chat.service.ChatService;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.photocard.service.PhotocardDrawService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

// 포토카드 획득 판정 (S15P31C109-379). 실제 DB로 횟수·지급·중복 방지를 확인한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@Transactional
class PhotocardDrawServiceTest {

    @Autowired private PhotocardDrawService photocardDrawService;
    @Autowired private ChatService chatService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @MockitoBean private AiClient aiClient;

    private Long memberId;
    private Long characterId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member member = memberRepository.saveAndFlush(new Member("card-" + suffix + "@example.com",
                "hashed", "c" + suffix, LocalDate.of(2001, 3, 14), null));
        memberId = member.getId();
        characterId = characterRepository.findAll().getFirst().getId();
        // 로컬 DB에 이 캐릭터의 포토카드가 이미 있어도 테스트가 흔들리지 않게 비우고 시작한다 (롤백된다)
        jdbcTemplate.update("DELETE FROM member_photocards WHERE photocard_id IN "
                + "(SELECT id FROM photocards WHERE character_id = ?)", characterId);
        jdbcTemplate.update("DELETE FROM photocards WHERE character_id = ?", characterId);
        jdbcTemplate.update("DELETE FROM photocard_grade_rates WHERE character_id = ?", characterId);
    }

    private void setRate(String gradeCode, String ratePercent) {
        jdbcTemplate.update("INSERT INTO photocard_grade_rates (character_id, grade_code, rate_percent) "
                + "VALUES (?, ?, ?::numeric)", characterId, gradeCode, ratePercent);
    }

    private Long addCard(String gradeCode) {
        return jdbcTemplate.queryForObject("INSERT INTO photocards (character_id, grade_code, image_key) "
                        + "VALUES (?, ?, ?) RETURNING id", Long.class,
                characterId, gradeCode, "photocards/test/" + UUID.randomUUID() + ".png");
    }

    // times번 대화한 것으로 치고, 마지막 대화의 결과를 돌려준다
    private Optional<Long> talk(int times) {
        Optional<Long> last = Optional.empty();
        for (int i = 0; i < times; i++) {
            last = photocardDrawService.countAndDraw(memberId, characterId);
        }
        return last;
    }

    private List<Long> ownedCards() {
        return jdbcTemplate.queryForList(
                "SELECT photocard_id FROM member_photocards WHERE member_id = ?", Long.class, memberId);
    }

    private Integer messageCount() {
        return jdbcTemplate.query(
                "SELECT message_count FROM photocard_progress WHERE member_id = ? AND character_id = ?",
                rs -> rs.next() ? rs.getInt(1) : 0, memberId, characterId);
    }

    @Test
    void fiftiethMessage_grantsOneCard() {
        setRate("COMMON", "100");
        Long card = addCard("COMMON");

        assertThat(talk(49)).isEmpty();
        assertThat(ownedCards()).isEmpty();

        assertThat(talk(1)).contains(card);
        assertThat(ownedCards()).containsExactly(card);
    }

    @Test
    void everyFiftyMessages_grantsDifferentCard_untilAllCollected() {
        setRate("COMMON", "100");
        Set<Long> cards = Set.of(addCard("COMMON"), addCard("COMMON"));

        Optional<Long> first = talk(50);
        Optional<Long> second = talk(50);
        Optional<Long> third = talk(50);

        // 두 번은 서로 다른 카드, 다 모은 뒤 세 번째는 없음
        assertThat(first).isPresent();
        assertThat(second).isPresent();
        assertThat(new HashSet<>(List.of(first.get(), second.get()))).isEqualTo(cards);
        assertThat(third).isEmpty();
        assertThat(ownedCards()).hasSize(2);
        assertThat(messageCount()).isEqualTo(150);
    }

    // 뽑힌 등급을 다 모았으면 다른 등급에서 준다
    @Test
    void pickedGradeHasNoCardLeft_grantsFromOtherGrade() {
        setRate("LEGENDARY", "100");
        setRate("COMMON", "0.01");
        Long common = addCard("COMMON");

        // 전설 카드는 한 장도 없으므로 무엇이 뽑히든 일반 카드를 받는다
        assertThat(talk(50)).contains(common);
    }

    @Test
    void characterWithoutRates_grantsNothing() {
        addCard("COMMON");

        assertThat(talk(50)).isEmpty();
        assertThat(ownedCards()).isEmpty();
    }

    // 다른 회원이 가진 카드는 내가 아직 없는 카드다
    @Test
    void cardsOwnedByOtherMember_areStillAvailable() {
        setRate("COMMON", "100");
        Long card = addCard("COMMON");
        Member other = memberRepository.saveAndFlush(new Member("other-" + UUID.randomUUID() + "@example.com",
                "hashed", "o" + UUID.randomUUID().toString().substring(0, 8), LocalDate.of(2001, 3, 14), null));
        jdbcTemplate.update("INSERT INTO member_photocards (member_id, photocard_id) VALUES (?, ?)",
                other.getId(), card);

        assertThat(talk(50)).contains(card);
    }

    // 채팅 연결: 정상 답변 1회마다 1씩 오르고, 같은 요청을 다시 보내도(재시도) 두 번 세지 않는다
    @Test
    void chat_countsAnsweredMessageOnce_evenWhenRetried() {
        given(aiClient.chat(any()))
                .willReturn(new AiChatResponse(AiChatResponse.ANSWER, new Answer("가짜 답변", "neutral"), null));
        SendMessageRequest request = new SendMessageRequest("안녕", UUID.randomUUID().toString());

        chatService.sendMessage(memberId, characterId, request);
        chatService.sendMessage(memberId, characterId, request);

        assertThat(messageCount()).isEqualTo(1);
    }

    // 차단된 메시지는 세지 않는다
    @Test
    void chat_blockedMessage_isNotCounted() {
        given(aiClient.chat(any())).willReturn(new AiChatResponse(AiChatResponse.BLOCKED, null,
                new Blocked("INPUT", "FAKE_BLOCK", "가짜 차단")));

        try {
            chatService.sendMessage(memberId, characterId,
                    new SendMessageRequest("나쁜 말", UUID.randomUUID().toString()));
        } catch (BusinessException expected) {
            // 400 MESSAGE_BLOCKED
        }

        assertThat(messageCount()).isZero();
    }
}
