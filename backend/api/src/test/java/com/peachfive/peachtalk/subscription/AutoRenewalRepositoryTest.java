package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalEndType;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.annotation.Transactional;

// 로컬 DB(V6 적용)에 붙여서 자동 갱신 계약 매핑·DB 제약·낙관적 잠금을 확인한다
// @Transactional: 테스트마다 끝나면 롤백하므로 DB에 데이터가 남지 않는다
@SpringBootTest
@Transactional
class AutoRenewalRepositoryTest {

    // DB 저장 정밀도(마이크로초)에 맞춘 시각
    private static final OffsetDateTime START =
            OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);

    @Autowired private MemberRepository memberRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private EntityManager entityManager;

    private Long newMemberId() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member member = new Member("test-" + suffix + "@example.com", "hashed-password",
                "t" + suffix, LocalDate.of(2001, 3, 14), null);
        return memberRepository.saveAndFlush(member).getId();
    }

    private Long newCardId(Long memberId) {
        return billingKeyRepository.saveAndFlush(
                new BillingKey(memberId, "test-billing-key-" + UUID.randomUUID(), "신한", "53651011****333*")).getId();
    }

    private AutoRenewal newContract(Long memberId) {
        return AutoRenewal.start(memberId, "PRO", newCardId(memberId), START, START.plusMonths(1));
    }

    private void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void contract_isSaved_andLoaded() {
        Long memberId = newMemberId();
        AutoRenewal saved = autoRenewalRepository.saveAndFlush(newContract(memberId));
        flushAndClear();

        AutoRenewal found = autoRenewalRepository.findById(saved.getId()).orElseThrow();
        assertThat(found.getStatus()).isEqualTo(AutoRenewalStatus.ACTIVE);
        assertThat(found.getCurrentPeriodNo()).isEqualTo(1);
        assertThat(found.getCurrentPeriodEnd().toInstant()).isEqualTo(START.plusMonths(1).toInstant());
        assertThat(found.getVersion()).isZero();
    }

    @Test
    void cancelAndEnd_areSaved() {
        AutoRenewal saved = autoRenewalRepository.saveAndFlush(newContract(newMemberId()));
        saved.cancel(START.plusDays(1));
        saved.end(AutoRenewalEndType.EXPIRED, START.plusMonths(1));
        autoRenewalRepository.saveAndFlush(saved);
        flushAndClear();

        AutoRenewal found = autoRenewalRepository.findById(saved.getId()).orElseThrow();
        assertThat(found.getStatus()).isEqualTo(AutoRenewalStatus.ENDED);
        assertThat(found.getEndType()).isEqualTo(AutoRenewalEndType.EXPIRED);
        assertThat(found.getCanceledAt()).isNotNull();
        assertThat(found.getEndedAt()).isNotNull();
        assertThat(found.getVersion()).isEqualTo(1);   // 수정 1번 → version +1
    }

    // ── 카드 없는 계약 (V12, S15P31C109-233) ──

    @Test
    void cardlessCancelScheduledContract_isSaved_andLoaded() {
        Long memberId = newMemberId();
        AutoRenewal saved = autoRenewalRepository.saveAndFlush(
                AutoRenewal.startCanceledWithoutCard(memberId, "PRO", START, START.plusMonths(1), START));
        flushAndClear();

        AutoRenewal found = autoRenewalRepository.findById(saved.getId()).orElseThrow();
        assertThat(found.getStatus()).isEqualTo(AutoRenewalStatus.CANCEL_SCHEDULED);
        assertThat(found.getBillingKeyId()).isNull();
        assertThat(autoRenewalRepository.findLiveByMemberId(memberId)).isPresent();   // 살아 있는 계약으로 본다
    }

    @Test
    void cardlessActiveContract_isRejectedByDb() {
        Long memberId = newMemberId();
        AutoRenewal saved = autoRenewalRepository.saveAndFlush(newContract(memberId));

        // 자동 결제하는 ACTIVE는 카드가 꼭 있어야 한다 (ck_auto_renewals_billing_key)
        assertThatThrownBy(() -> {
            entityManager.createNativeQuery("UPDATE auto_renewals SET billing_key_id = NULL WHERE id = :id")
                    .setParameter("id", saved.getId())
                    .executeUpdate();
            entityManager.flush();
        }).rootCause().hasMessageContaining("ck_auto_renewals_billing_key");
    }

    @Test
    void secondLiveContract_forSameMember_fails() {
        Long memberId = newMemberId();
        autoRenewalRepository.saveAndFlush(newContract(memberId));

        // 회원당 살아 있는 계약은 하나 (ux_auto_renewals_live_member)
        assertThatThrownBy(() -> autoRenewalRepository.saveAndFlush(newContract(memberId)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void newContract_isAllowed_afterPreviousEnded() {
        Long memberId = newMemberId();
        AutoRenewal first = autoRenewalRepository.saveAndFlush(newContract(memberId));
        first.end(AutoRenewalEndType.PAYMENT_FAILED, START.plusMonths(1));
        autoRenewalRepository.saveAndFlush(first);

        AutoRenewal second = autoRenewalRepository.saveAndFlush(newContract(memberId));

        assertThat(second.getId()).isNotEqualTo(first.getId());
    }

    @Test
    void concurrentUpdate_failsWithOptimisticLock() {
        AutoRenewal saved = autoRenewalRepository.saveAndFlush(newContract(newMemberId()));

        // 다른 요청(예: 스케줄러)이 먼저 같은 계약을 고쳐 커밋한 상황을 흉내 낸다: DB의 version만 올린다
        // 이 객체는 아직 예전 version을 들고 있으므로 저장하면 충돌해야 한다
        entityManager.createNativeQuery("UPDATE auto_renewals SET version = version + 1 WHERE id = :id")
                .setParameter("id", saved.getId())
                .executeUpdate();

        saved.cancel(START.plusDays(1));

        assertThatThrownBy(() -> autoRenewalRepository.saveAndFlush(saved))
                .isInstanceOf(OptimisticLockingFailureException.class);
    }
}
