package com.peachfive.peachtalk.character.repository;

import com.peachfive.peachtalk.character.entity.CharacterGroup;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CharacterGroupRepository extends JpaRepository<CharacterGroup, Long> {

    // 관리자 그룹 목록 (S15P31C109-357). 등록한 순서대로
    List<CharacterGroup> findAllByOrderByIdAsc();

    // 같은 코드의 그룹이 이미 있는지 (관리자 등록 때 중복 확인)
    boolean existsByCode(String code);
}
