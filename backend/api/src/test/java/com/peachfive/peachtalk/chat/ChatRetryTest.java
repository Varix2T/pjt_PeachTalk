package com.peachfive.peachtalk.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.dto.AiChatRequest;
import com.peachfive.peachtalk.chat.dto.AiChatResponse;
import com.peachfive.peachtalk.chat.dto.AiChatResponse.Answer;
import com.peachfive.peachtalk.chat.dto.AiChatResponse.Blocked;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.chat.service.AiClient;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 같은 clientMessageId 재시도 시 중복 저장 방지 (S15P31C109-216). 설계: backend/docs/chat-duplicate-request.md 2절
// 멱등성: 같은 요청을 여러 번 보내도 결과가 한 번 보낸 것과 같아야 한다
// @MockitoBean AiClient: FastAPI 응답(답변·차단·시간 초과)을 테스트마다 정해 주고, 몇 번 불렸는지 센다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ChatRetryTest {

    private static final AiChatResponse ANSWER =
            new AiChatResponse(AiChatResponse.ANSWER, new Answer("가짜 답변", "neutral"), null);
    private static final AiChatResponse INPUT_BLOCKED =
            new AiChatResponse(AiChatResponse.BLOCKED, null, new Blocked("INPUT", "FAKE_BLOCK", "가짜 차단"));

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private JwtProvider jwtProvider;
    @MockitoBean private AiClient aiClient;

    private Member member;
    private Long characterId;
    private Long conversationId;

    @BeforeEach
    void createConversation() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("retry-" + suffix + "@example.com",
                "hashed", "r" + suffix, LocalDate.of(2001, 3, 14), null));
        characterId = characterRepository.findAll().getFirst().getId();
        conversationId = conversationRepository.saveAndFlush(new Conversation(member.getId(), characterId)).getId();
    }

    private ResultActions send(String text, String clientMessageId) throws Exception {
        return mockMvc.perform(post("/chats/{characterId}/messages", characterId)
                .header(HttpHeaders.AUTHORIZATION,
                        "Bearer " + jwtProvider.createAccessToken(member.getId(), member.getRole().name()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"text": "%s", "clientMessageId": "%s"}
                        """.formatted(text, clientMessageId)));
    }

    private List<Message> storedMessages() {
        return messageRepository.findAll().stream()
                .filter(m -> m.getConversationId().equals(conversationId))
                .toList();
    }

    // 답변이 앱까지 가는 길에 끊겨 앱이 같은 요청을 다시 보낸 경우
    @Test
    void retry_afterAnswer_returnsStoredMessages_withoutCallingAiAgain() throws Exception {
        given(aiClient.chat(any())).willReturn(ANSWER);
        String clientMessageId = UUID.randomUUID().toString();

        MvcResult first = send("안녕", clientMessageId).andExpect(status().isOk()).andReturn();
        String firstBody = first.getResponse().getContentAsString();
        String userMessageId = JsonPath.read(firstBody, "$.userMessage.id");
        String aiMessageId = JsonPath.read(firstBody, "$.aiMessage.id");

        send("안녕", clientMessageId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clientMessageId").value(clientMessageId))
                .andExpect(jsonPath("$.userMessage.id").value(userMessageId))
                .andExpect(jsonPath("$.aiMessage.id").value(aiMessageId))
                .andExpect(jsonPath("$.aiMessage.text").value("가짜 답변"));

        verify(aiClient, times(1)).chat(any());
        assertThat(storedMessages()).hasSize(2);   // 사용자 1 + AI 1, 재시도로 늘지 않음
    }

    // 지난번 FastAPI가 시간 초과로 답을 못 준 경우: 사용자 메시지는 다시 저장하지 않고 FastAPI만 다시 부른다
    // 같은 메시지 ID로 다시 불러야 FastAPI가 기억 작업을 두 번 만들지 않는다
    @Test
    void retry_afterTimeout_callsAiAgainWithSameUserMessage_withoutSavingItAgain() throws Exception {
        given(aiClient.chat(any()))
                .willThrow(new BusinessException(ErrorCode.AI_TIMEOUT))
                .willReturn(ANSWER);
        String clientMessageId = UUID.randomUUID().toString();

        send("안녕", clientMessageId).andExpect(status().isGatewayTimeout());
        send("안녕", clientMessageId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.aiMessage.text").value("가짜 답변"));

        ArgumentCaptor<AiChatRequest> captor = ArgumentCaptor.forClass(AiChatRequest.class);
        verify(aiClient, times(2)).chat(captor.capture());
        List<AiChatRequest> requests = captor.getAllValues();
        assertThat(requests.get(1).message().id()).isEqualTo(requests.get(0).message().id());

        List<Message> stored = storedMessages();
        assertThat(stored).hasSize(2);
        assertThat(stored.stream().filter(m -> m.getRole() == MessageRole.USER)).hasSize(1);
    }

    // 지난번 입력 차단된 메시지의 재시도: 다시 검사하지 않고 저장된 차단 결과로 응답
    @Test
    void retry_afterInputBlocked_returnsBlocked_withoutCallingAiAgain() throws Exception {
        given(aiClient.chat(any())).willReturn(INPUT_BLOCKED);
        String clientMessageId = UUID.randomUUID().toString();

        send("나쁜 말", clientMessageId).andExpect(status().isBadRequest());
        send("나쁜 말", clientMessageId)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MESSAGE_BLOCKED"));

        verify(aiClient, times(1)).chat(any());
        assertThat(storedMessages()).hasSize(1);
    }

    // Redis 잠금이 사라진 사이 두 요청이 동시에 저장을 시도해도 DB가 마지막으로 막는다
    @Test
    void sameClientMessageId_inSameConversation_cannotBeSavedTwice() {
        messageRepository.saveAndFlush(Message.user(conversationId, "안녕", "dup-1"));

        assertThatThrownBy(() -> messageRepository.saveAndFlush(Message.user(conversationId, "안녕", "dup-1")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // 고유 범위는 대화방 단위. 다른 대화방이 같은 값을 써도 충돌하지 않는다
    @Test
    void sameClientMessageId_inOtherConversation_isAllowed() {
        Long otherConversationId = conversationRepository.saveAndFlush(
                new Conversation(member.getId(), characterRepository.findAll().get(1).getId())).getId();

        messageRepository.saveAndFlush(Message.user(conversationId, "안녕", "dup-2"));
        messageRepository.saveAndFlush(Message.user(otherConversationId, "안녕", "dup-2"));

        assertThat(messageRepository.findByConversationIdAndClientMessageId(otherConversationId, "dup-2")).isPresent();
    }

    // AI 답변·최초 메시지는 clientMessageId가 없다(NULL). NULL끼리는 고유 인덱스에 걸리지 않는다
    @Test
    void messagesWithoutClientMessageId_doNotCollide() {
        messageRepository.saveAndFlush(new Message(conversationId, MessageRole.ASSISTANT, "답 1"));
        messageRepository.saveAndFlush(new Message(conversationId, MessageRole.ASSISTANT, "답 2"));

        assertThat(storedMessages()).hasSize(2);
    }
}
