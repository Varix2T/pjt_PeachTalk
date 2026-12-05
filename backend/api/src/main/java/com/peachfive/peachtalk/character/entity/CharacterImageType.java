package com.peachfive.peachtalk.character.entity;

import java.util.UUID;

/**
 * 캐릭터 사진 종류와 저장소 키 규칙. 이름은 DB의 character_images.image_type 값과 같다 (S15P31C109-359·360)
 * 키: characters/{characterId}/{폴더}/{UUID}.{확장자}  예) characters/3/gallery/7f3a9c2e41b04d6c9a1e5f08b2d3c7aa.png
 * 올릴 때마다 새 키를 만든다 → 같은 주소 = 같은 사진이라 앱이 오래 캐시해도 되고, 교체가 실패해도 기존 파일은 남는다
 * 앞부분(characters/{id}/gallery|background/)은 CharacterImageAccessPolicy가 맡는 경로와 같아야 한다
 */
public enum CharacterImageType {

    GALLERY("gallery"),          // 캐릭터 상세 화면 갤러리. sort_order가 가장 앞인 사진이 대표(아바타) 사진
    BACKGROUND("background");    // 캐릭터 프로필 화면 배경. 캐릭터당 1장

    private final String folder;

    CharacterImageType(String folder) {
        this.folder = folder;
    }

    public String newKey(Long characterId, String extension) {
        String random = UUID.randomUUID().toString().replace("-", "");
        return "characters/" + characterId + "/" + folder + "/" + random + "." + extension;
    }
}
