package com.peachfive.peachtalk.character.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * character_groups 테이블 (V5__add_character_groups_and_public_fields.sql).
 * context(그룹 배경)는 FastAPI 대화 요청 때 캐릭터 persona_profile 앞에 붙여 전달한다.
 */
@Entity
@Table(name = "character_groups")
public class CharacterGroup {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "code", nullable = false, length = 50, unique = true)
    private String code;

    @Column(name = "name", nullable = false, length = 100)
    private String name;

    @Column(name = "context", nullable = false, columnDefinition = "text")
    private String context;

    protected CharacterGroup() {
        // JPA가 사용하는 기본 생성자
    }

    // 관리자 등록 (S15P31C109-357). 형식·중복 검사는 호출하는 쪽(AdminCharacterService)이 먼저 한다
    // created_at·updated_at은 엔티티에 두지 않아 DB 기본값(now())이 들어간다
    public CharacterGroup(String code, String name, String context) {
        this.code = code;
        this.name = name;
        this.context = context;
    }

    public Long getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    public String getContext() {
        return context;
    }
}
