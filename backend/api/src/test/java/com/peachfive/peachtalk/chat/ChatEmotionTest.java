package com.peachfive.peachtalk.chat;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.common.security.JwtProvider;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

// AI 답변 감정(emotion) 저장·전달 (S15P31C109-243)
// 가짜 AI(FakeAiClient)는 기본으로 neutral을 주고, 메시지에 [감정:값]이 있으면 그 값을 준다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest(properties = "peachtalk.ai.client=fake")
@AutoConfigureMockMvc
@Transactional
class ChatEmotionTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private JwtProvider jwtProvider;

    private Member member;
    private Long characterId;

    @BeforeEach
    void createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("emotion-" + suffix + "@example.com",
                "hashed", "e" + suffix, LocalDate.of(2001, 3, 14), null));
        characterId = characterRepository.findAll().getFirst().getId();
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + jwtProvider.createAccessToken(member.getId(), member.getRole().name()));
    }

    private ResultActions send(String text) throws Exception {
        return mockMvc.perform(authorized(post("/chats/{characterId}/messages", characterId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"text": "%s", "clientMessageId": "%s"}
                        """.formatted(text, UUID.randomUUID())));
    }

    @Test
    void send_savesEmotionAndReturnsItOnAiMessageOnly() throws Exception {
        send("[감정:happy] 오늘 너 보러 왔어")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.aiMessage.emotion").value("happy"))
                .andExpect(jsonPath("$.userMessage.emotion").value(nullValue()));
    }

    // 저장하지 않고 전송 응답에만 넣으면 다시 들어왔을 때 표정이 사라진다
    @Test
    void history_returnsSavedEmotion() throws Exception {
        send("[감정:shy] 칭찬해 줄게").andExpect(status().isOk());

        mockMvc.perform(authorized(get("/chats/{characterId}/messages", characterId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[-1].sender").value("ai"))
                .andExpect(jsonPath("$.items[-1].emotion").value("shy"));
    }

    @Test
    void send_withoutEmotionMark_returnsNeutral() throws Exception {
        send("안녕")
                .andExpect(jsonPath("$.aiMessage.emotion").value("neutral"));
    }

    // 허용값이 아니면 저장하지 않지만(null) 메시지 전송은 성공한다
    @Test
    void send_unknownEmotion_savesNullAndStillSucceeds() throws Exception {
        send("[감정:angry] 이건 모르는 감정")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.aiMessage.text").exists())
                .andExpect(jsonPath("$.aiMessage.emotion").value(nullValue()));
    }

    @Test
    void open_initialMessageHasNoEmotion() throws Exception {
        mockMvc.perform(authorized(post("/chats/{characterId}", characterId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastMessage.emotion").value(nullValue()));
    }
}
