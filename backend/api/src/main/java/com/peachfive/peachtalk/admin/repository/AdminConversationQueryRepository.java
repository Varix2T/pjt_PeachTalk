package com.peachfive.peachtalk.admin.repository;

import com.peachfive.peachtalk.chat.entity.Message;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

// 관리자 대화 조회 전용 (S15P31C109-341). 조회만 한다
// 채팅 기능의 MessageRepository(common)는 "차단 메시지 제외·커서 방식"이라 관리자 화면(전부 보기·쪽 번호)과 맞지 않아 따로 둔다
public interface AdminConversationQueryRepository extends Repository<Message, Long> {

    // 대화방별 메시지 수·마지막 메시지 시각을 한 번에 센다 (대화방마다 따로 세지 않는다). 차단 메시지도 포함
    @Query("""
            SELECT new com.peachfive.peachtalk.admin.repository.ConversationMessageStats(
                       m.conversationId, COUNT(m), MAX(m.createdAt))
            FROM Message m
            WHERE m.conversationId IN :conversationIds
            GROUP BY m.conversationId
            """)
    List<ConversationMessageStats> findMessageStats(@Param("conversationIds") Collection<Long> conversationIds);

    // 대화방의 모든 메시지 (차단 메시지 포함). 정렬·쪽 크기는 pageable로 받는다
    Page<Message> findByConversationId(Long conversationId, Pageable pageable);

    // 주어진 메시지 중 선제발화로 보낸 것의 ID. 선제발화 계획(SENT)이 보낸 메시지 ID를 갖고 있다
    @Query("SELECT p.sentMessageId FROM ProactivePlan p WHERE p.sentMessageId IN :messageIds")
    List<Long> findProactiveMessageIds(@Param("messageIds") Collection<Long> messageIds);
}
