package com.peachfive.peachtalk.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.dto.AiChatResponse;
import com.peachfive.peachtalk.chat.dto.AiChatResponse.Answer;
import com.peachfive.peachtalk.chat.dto.AiChatResponse.Blocked;
import com.peachfive.peachtalk.chat.service.AiClient;
import com.peachfive.peachtalk.common.config.ClockConfig;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.UsageType;
import com.peachfive.peachtalk.subscription.service.UsageService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 채팅 전송의 하루 대화 한도 (S15P31C109-222)
// 정상 답변만 1회로 세고, 가드레일 차단(입력·출력)·시간 초과·FastAPI 오류는 환불한다
// 한도를 다 쓰면 429이고 사용자 메시지도 저장하지 않는다. 응답에는 remainingQuota가 붙는다
// @MockitoBean AiClient: FastAPI 응답을 테스트마다 정한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다 (FREE 한도 20)
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ChatUsageLimitTest {

    private static final int FREE_LIMIT = 20;
    private static final AiChatResponse ANSWER =
            new AiChatResponse(AiChatResponse.ANSWER, new Answer("가짜 답변", "neutral"), null);
    private static final AiChatResponse INPUT_BLOCKED =
            new AiChatResponse(AiChatResponse.BLOCKED, null, new Blocked("INPUT", "FAKE_BLOCK", "가짜 차단"));
    private static final AiChatResponse OUTPUT_BLOCKED =
            new AiChatResponse(AiChatResponse.BLOCKED, null, new Blocked("OUTPUT", "FAKE_BLOCK", "가짜 차단"));

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private UsageService usageService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @MockitoBean private AiClient aiClient;

    private Member member;
    private Long characterId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("chatlimit-" + suffix + "@example.com", "hashed",
                "l" + suffix, LocalDate.of(2001, 3, 14), null));
        characterId = characterRepository.findAll().getFirst().getId();
    }

    private ResultActions send(String clientMessageId) throws Exception {
        return mockMvc.perform(post("/chats/{characterId}/messages", characterId)
                .header(HttpHeaders.AUTHORIZATION,
                        "Bearer " + jwtProvider.createAccessToken(member.getId(), member.getRole().name()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"text": "안녕", "clientMessageId": "%s"}
                        """.formatted(clientMessageId)));
    }

    private int remaining() {
        return usageService.getRemaining(member.getId(), UsageType.CHAT);
    }

    // 이 회원이 보낸 사용자 메시지 중 clientMessageId가 같은 것의 개수
    private int savedUserMessages(String clientMessageId) {
        Integer n = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM messages m JOIN conversations c ON c.id = m.conversation_id
                WHERE c.member_id = ? AND m.client_message_id = ?
                """, Integer.class, member.getId(), clientMessageId);
        return n == null ? 0 : n;
    }

    // ── 세는 경우 ─────────────────────────────

    @Test
    void normalAnswer_countsOnce_andReturnsRemainingQuota() throws Exception {
        willReturn(ANSWER).given(aiClient).chat(any());

        send("m1").andExpect(status().isOk()).andExpect(jsonPath("$.remainingQuota").value(FREE_LIMIT - 1));
        send("m2").andExpect(status().isOk()).andExpect(jsonPath("$.remainingQuota").value(FREE_LIMIT - 2));

        assertThat(remaining()).isEqualTo(FREE_LIMIT - 2);
    }

    // 답변을 받은 메시지의 재시도는 다시 세지 않고, 저장된 응답과 지금 남은 횟수를 돌려준다
    @Test
    void retryAfterAnswer_doesNotCountAgain() throws Exception {
        willReturn(ANSWER).given(aiClient).chat(any());
        send("m1").andExpect(status().isOk());

        send("m1").andExpect(status().isOk()).andExpect(jsonPath("$.remainingQuota").value(FREE_LIMIT - 1));

        assertThat(remaining()).isEqualTo(FREE_LIMIT - 1);
    }

    // 시간 초과로 환불된 메시지를 다시 보내 답을 받으면 그때 1회
    @Test
    void retryAfterTimeout_countsOnceWhenAnswered() throws Exception {
        willThrow(new BusinessException(ErrorCode.AI_TIMEOUT)).given(aiClient).chat(any());
        send("m1").andExpect(status().isGatewayTimeout());
        assertThat(remaining()).isEqualTo(FREE_LIMIT);

        willReturn(ANSWER).given(aiClient).chat(any());
        send("m1").andExpect(status().isOk()).andExpect(jsonPath("$.remainingQuota").value(FREE_LIMIT - 1));

        assertThat(remaining()).isEqualTo(FREE_LIMIT - 1);
    }

    // ── 세지 않는 경우 (환불) ─────────────────────────────

    @Test
    void inputBlocked_isNotCounted() throws Exception {
        willReturn(INPUT_BLOCKED).given(aiClient).chat(any());

        send("m1").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MESSAGE_BLOCKED"));

        assertThat(remaining()).isEqualTo(FREE_LIMIT);
    }

    // 차단된 메시지의 재시도는 FastAPI도 차감도 거치지 않는다
    @Test
    void retryAfterInputBlocked_isNotCounted() throws Exception {
        willReturn(INPUT_BLOCKED).given(aiClient).chat(any());
        send("m1").andExpect(status().isBadRequest());

        send("m1").andExpect(status().isBadRequest());

        assertThat(remaining()).isEqualTo(FREE_LIMIT);
    }

    @Test
    void outputBlocked_isNotCounted() throws Exception {
        willReturn(OUTPUT_BLOCKED).given(aiClient).chat(any());

        send("m1").andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("AI_REPLY_BLOCKED"));

        assertThat(remaining()).isEqualTo(FREE_LIMIT);
    }

    @Test
    void timeout_isNotCounted() throws Exception {
        willThrow(new BusinessException(ErrorCode.AI_TIMEOUT)).given(aiClient).chat(any());

        send("m1").andExpect(status().isGatewayTimeout());

        assertThat(remaining()).isEqualTo(FREE_LIMIT);
    }

    @Test
    void aiServiceError_isNotCounted() throws Exception {
        willThrow(new BusinessException(ErrorCode.AI_SERVICE_ERROR)).given(aiClient).chat(any());

        send("m1").andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("AI_SERVICE_ERROR"));

        assertThat(remaining()).isEqualTo(FREE_LIMIT);
    }

    // ── 한도 초과 ─────────────────────────────

    // 한도를 다 쓰면 429. FastAPI를 부르지 않고 사용자 메시지도 저장하지 않는다
    @Test
    void limitReached_returns429_withoutSavingMessageOrCallingAi() throws Exception {
        jdbcTemplate.update("INSERT INTO daily_usages (member_id, usage_date, usage_type, used_count) "
                + "VALUES (?, ?, 'CHAT', ?)", member.getId(), LocalDate.now(ClockConfig.KST), FREE_LIMIT);

        send("m1")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("USAGE_LIMIT_EXCEEDED"));

        verify(aiClient, never()).chat(any());
        assertThat(savedUserMessages("m1")).isZero();
    }
}
