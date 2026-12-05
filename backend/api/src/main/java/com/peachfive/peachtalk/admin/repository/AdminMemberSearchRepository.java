package com.peachfive.peachtalk.admin.repository;

import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.repository.Repository;

// 관리자 회원 목록 검색 전용 (S15P31C109-340)
// 회원 기능의 MemberRepository(common)를 건드리지 않으려고 따로 둔다. 조회만 한다
// JpaSpecificationExecutor: 조건을 코드로 조립해 넘기면(Specification) 조회·개수 세기·페이지 나누기를 해 준다
//   검색어·상태가 있을 때만 조건을 붙여야 해서, 조건이 고정된 @Query 대신 이 방식을 쓴다
public interface AdminMemberSearchRepository extends Repository<Member, Long>, JpaSpecificationExecutor<Member> {

    // LIKE에서 %와 _는 "아무 글자"라는 뜻이다. 검색어에 들어 있으면 글자 그대로 찾도록 앞에 이 문자를 붙인다
    char ESCAPE = '\\';

    // keyword: 이메일 또는 닉네임에 들어 있는 글자 (대소문자 구분 없음). null이면 조건 없음
    // status: null이면 모든 상태
    static Specification<Member> matching(String keyword, MemberStatus status) {
        return (member, query, builder) -> {
            List<Predicate> conditions = new ArrayList<>();
            if (status != null) {
                conditions.add(builder.equal(member.get("status"), status));
            }
            if (keyword != null) {
                String pattern = "%" + escape(keyword.toLowerCase(Locale.ROOT)) + "%";
                conditions.add(builder.or(
                        builder.like(builder.lower(member.get("email")), pattern, ESCAPE),
                        builder.like(builder.lower(member.get("nickname")), pattern, ESCAPE)));
            }
            return builder.and(conditions.toArray(Predicate[]::new));
        };
    }

    private static String escape(String keyword) {
        return keyword
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
