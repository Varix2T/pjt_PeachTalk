package com.peachfive.peachtalk.photocard.service;

import com.peachfive.peachtalk.photocard.repository.PhotocardDrawRepository;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 포토카드 획득 판정 (S15P31C109-379)
// 정상 답변을 받을 때마다 대화 횟수를 1 올리고, 50의 배수가 되면 포토카드를 뽑아 준다
@Service
public class PhotocardDrawService {

    // 몇 번 대화할 때마다 한 장을 줄지
    static final int MESSAGES_PER_CARD = 50;

    private final PhotocardDrawRepository photocardDrawRepository;

    public PhotocardDrawService(PhotocardDrawRepository photocardDrawRepository) {
        this.photocardDrawRepository = photocardDrawRepository;
    }

    // 돌려주는 값: 이번에 얻은 포토카드 ID. 얻지 못했으면 빈 값
    // 횟수 올리기와 카드 지급을 한 트랜잭션으로 묶는다 (지급이 실패하면 횟수도 되돌아가 다음 대화에서 다시 판정)
    @Transactional
    public Optional<Long> countAndDraw(Long memberId, Long characterId) {
        int count = photocardDrawRepository.increaseMessageCount(memberId, characterId);
        if (count % MESSAGES_PER_CARD != 0) {
            return Optional.empty();
        }
        return PhotocardDrawRule.draw(photocardDrawRepository.findGradePools(memberId, characterId),
                        ThreadLocalRandom.current())
                .filter(photocardId -> photocardDrawRepository.grant(memberId, photocardId));
    }
}
