package com.peachfive.peachtalk.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.repository.CharacterGroupRepository;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.dto.AiChatRequest;
import com.peachfive.peachtalk.chat.dto.AiChatResponse;
import com.peachfive.peachtalk.chat.dto.AiChatResponse.Answer;
import com.peachfive.peachtalk.chat.service.AiClient;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

// FastAPI 요청의 persona.profile에 사용자 닉네임이 들어가는지 확인한다 (S15P31C109-272)
// @MockitoBean: 진짜 AiClient 대신 가짜 빈을 끼워 넣고, Spring이 보낸 요청 객체를 잡아서(ArgumentCaptor) 들여다본다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ChatPersonaNicknameTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private CharacterGroupRepository characterGroupRepository;
    @Autowired private JwtProvider jwtProvider;
    @MockitoBean private AiClient aiClient;

    private Member member;
    private Character character;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("nick-" + suffix + "@example.com",
                "hashed", "팬" + suffix, LocalDate.of(2001, 3, 14), null));
        character = characterRepository.findAll().getFirst();
        given(aiClient.chat(any())).willReturn(
                new AiChatResponse(AiChatResponse.ANSWER, new Answer("가짜 답변", "neutral"), null));
    }

    private AiChatRequest sendAndCaptureAiRequest() throws Exception {
        mockMvc.perform(post("/chats/{characterId}/messages", character.getId())
                        .header(HttpHeaders.AUTHORIZATION,
                                "Bearer " + jwtProvider.createAccessToken(member.getId(), member.getRole().name()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"text": "내 이름 뭐야?", "clientMessageId": "%s"}
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isOk());

        ArgumentCaptor<AiChatRequest> captor = ArgumentCaptor.forClass(AiChatRequest.class);
        verify(aiClient).chat(captor.capture());
        return captor.getValue();
    }

    @Test
    void persona_profileEndsWithUserNickname() throws Exception {
        AiChatRequest request = sendAndCaptureAiRequest();

        assertThat(request.persona().profile())
                .endsWith("[대화 상대]\n닉네임: " + member.getNickname());
    }

    // 닉네임 단락을 붙여도 기존 내용(그룹 세계관 + 캐릭터 프로필)은 그대로 앞에 있어야 한다
    @Test
    void persona_keepsGroupContextAndCharacterProfileBeforeNickname() throws Exception {
        AiChatRequest request = sendAndCaptureAiRequest();

        String groupContext = characterGroupRepository.findById(character.getGroupId()).orElseThrow().getContext();
        assertThat(request.persona().profile())
                .startsWith(groupContext + "\n\n" + character.getPersonaProfile() + "\n\n");
        assertThat(request.persona().name()).isEqualTo(character.getName());
    }
}
