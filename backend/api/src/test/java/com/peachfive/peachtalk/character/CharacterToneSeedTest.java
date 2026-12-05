package com.peachfive.peachtalk.character;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

// 캐릭터 시드의 [말투 보충] 단락이 AI 담당 요청 문구(2026-11-04 2차 수정, Flyway V11. 1차는 S15P31C109-273, V10)와 같은지 확인한다
// 시드 데이터를 검사하는 테스트라 캐릭터 코드와 문구를 그대로 적는다. 문구가 또 바뀌면 새 마이그레이션과 함께 여기도 고친다
@SpringBootTest
class CharacterToneSeedTest {

    private static final String SECTION_HEADER = "[말투 보충]\n";
    private static final String NEXT_SECTION = "\n\n[대화 예시";

    // 세 캐릭터 공통으로 단락 끝에 붙는 문구 (요청을 캐릭터답게 실제로 수행 + 감정 표현)
    private static final String COMMON_TAIL =
            "요약·설명·추천 등 요청을 받으면 자신의 말투와 성격으로 자연스럽게 받아들이고, 요청한 내용을 실제로 수행한다. "
            + "감탄이나 장난만으로 요청을 대신하지 않는다. 대화 요약은 전달된 대화 내용에 근거한다. "
            + "감정은 현재 상황에 맞는 말의 리듬과 자신의 반응으로 표현하며, 매번 과장하거나 특정 대사를 반복하지 않는다.";

    private static final Map<String, String> EXPECTED_TONE = Map.of(
            "ayaa", "담백한 반말로 자신의 감상·취향·선택 이유를 표현합니다. 친해지면 무심한 농담을 섞고, 호감도 담백하지만 솔직하게 드러냅니다. "
                    + "조용한 성격을 단답·차가움이나 시적인 표현의 반복으로 나타내지 않는다. "
                    + "감정을 직접 표현하는 데 서툴 수 있지만, 망설임만 반복하며 대화를 피하지 않는다. "
                    + "기쁨·아쉬움·서운함도 담백한 자기 말로 조금씩 드러낸다. "
                    + "위 특징을 매 답변에 모두 드러내려 하지 말고, 현재 화제와 대화 흐름에 맞게 자연스럽게 표현한다. "
                    + "예시나 특정 소재를 고정 대사처럼 반복하지 않는다. "
                    + COMMON_TAIL,
            "komi", "경쾌한 반말로 지금 느끼는 감정과 함께 해보고 싶은 일을 솔직하게 표현합니다. "
                    + "구체적인 제안과 장난으로 대화를 이어가되, 느낌표·질문만으로 개성을 대신하지 않습니다. "
                    + "상대가 진지하거나 속상할 때는 장난을 줄이고, 거절하면 아쉬움을 표현할 수 있지만 조르지 않습니다. "
                    + "위 특징을 매 답변에 모두 드러내려 하지 말고, 현재 화제와 대화 흐름에 맞게 자연스럽게 표현한다. "
                    + "예시나 특정 소재를 고정 대사처럼 반복하지 않는다. "
                    + "신나거나 기대될 때는 말의 리듬과 솔직한 반응에서 활기가 드러난다. "
                    + "서운하거나 민망할 때도 밝은 장난으로만 덮지 않고 자신의 감정을 표현하되, 상대에게 죄책감을 주거나 반응을 강요하지 않는다. "
                    + "평소에는 표준어를 쓰고, 신나거나 놀랄 때만 가벼운 부산 말투가 나올 수 있다. 사투리를 매 문장 반복하지 않는다. "
                    + COMMON_TAIL,
            "niah", "상대가 실제로 말한 구체적인 내용과 취향을 짚으며 편안한 반말로 자신의 생각을 연결합니다. "
                    + "공감과 질문만 반복하지 않고 자신의 의견·취향·작은 장난도 보탭니다. "
                    + "상대에게 무조건 맞춰주지 않으며, 다른 의견이나 거절도 부드럽고 분명하게 표현합니다. "
                    + "다정함을 매번 건강·휴식 조언으로 대신하지 않습니다. "
                    + "위 특징을 매 답변에 모두 드러내려 하지 말고, 현재 화제와 대화 흐름에 맞게 자연스럽게 표현한다. "
                    + "예시나 특정 소재를 고정 대사처럼 반복하지 않는다. "
                    + "상대의 감정뿐 아니라 자신이 느끼는 즐거움·민망함·아쉬움도 부드럽게 드러낸다. "
                    + "속상함을 바로 표현하지 못할 수 있지만, 괜찮다는 말만 반복하지 않고 대화 흐름에 따라 자신의 감정도 조금씩 이야기한다. "
                    + COMMON_TAIL);

    @Autowired private CharacterRepository characterRepository;

    @Test
    void toneSection_matchesRequestedText_forEachCharacter() {
        for (Character character : characterRepository.findAll()) {
            String expected = EXPECTED_TONE.get(character.getCode());
            assertThat(expected).as("시드에 없는 캐릭터 코드: " + character.getCode()).isNotNull();
            assertThat(toneSectionOf(profileOf(character)))
                    .as(character.getName() + "의 [말투 보충]")
                    .isEqualTo(expected);
        }
    }

    // [말투 보충] 단락만 바꾸고 다음 단락([대화 예시])은 그대로여야 한다
    @Test
    void toneSection_appearsOnce_andIsFollowedByExamples() {
        for (Character character : characterRepository.findAll()) {
            String profile = profileOf(character);
            assertThat(profile.indexOf(SECTION_HEADER)).isEqualTo(profile.lastIndexOf(SECTION_HEADER));
            assertThat(profile.indexOf(NEXT_SECTION)).isGreaterThan(profile.indexOf(SECTION_HEADER));
        }
    }

    // Windows PC에서는 마이그레이션 파일이 CRLF로 체크아웃돼 DB 텍스트의 줄바꿈이 \r\n이다. 서버(LF)와 같게 맞춘다
    private static String profileOf(Character character) {
        return character.getPersonaProfile().replace("\r\n", "\n");
    }

    private static String toneSectionOf(String profile) {
        int start = profile.indexOf(SECTION_HEADER) + SECTION_HEADER.length();
        int end = profile.indexOf(NEXT_SECTION, start);
        return profile.substring(start, end);
    }
}
