package com.peachfive.peachtalk.character;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

// 앱 캐릭터 목록·상세의 소속 그룹 코드 (groupCode)
// 앱은 이 값으로 그룹별 화면(피치걸스 공식 채널 등)을 그 그룹 캐릭터에게만 보여 준다
// 다른 IP 그룹과 캐릭터를 테스트 전용으로 넣는다 (시드 캐릭터를 건드리지 않는다)
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class CharacterGroupCodeApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private EntityManager entityManager;

    private Member member;
    private String groupCode;
    private Long characterId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("group-" + suffix + "@example.com",
                "hashed", "g" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(member.getId()));

        groupCode = "other-ip-" + suffix;
        Long groupId = jdbcTemplate.queryForObject(
                "INSERT INTO character_groups (code, name, context) VALUES (?, '다른 IP', '배경') RETURNING id",
                Long.class, groupCode);
        characterId = jdbcTemplate.queryForObject("""
                INSERT INTO characters (group_id, code, name, name_en, short_bio, bio, initial_message,
                                        theme_color, avatar_bg_color, persona_profile, persona_version)
                VALUES (?, ?, '루미', 'LUMI', '한 줄 소개', '상세 소개', '안녕!', '#FF8FA3', '#FFE5EC', '페르소나', 1)
                RETURNING id
                """, Long.class, groupId, "lumi-" + suffix);
        entityManager.clear();
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + jwtProvider.createAccessToken(member.getId(), member.getRole().name()));
    }

    @Test
    void list_includesEachCharactersGroupCode() throws Exception {
        mockMvc.perform(as(get("/characters")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + characterId + "')].groupCode").value(groupCode))
                // 시드 캐릭터는 피치걸스 그룹 (V5)
                .andExpect(jsonPath("$[?(@.code == 'komi')].groupCode").value("peachgirls"));
    }

    @Test
    void detail_includesGroupCode() throws Exception {
        mockMvc.perform(as(get("/characters/{characterId}", characterId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groupCode").value(groupCode));
    }
}
