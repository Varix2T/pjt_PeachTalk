package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.BillingKeyConverter;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

// 로컬 DB(V6 적용)에 붙여서 구매자 키·저장 카드 엔티티 매핑과 빌링키 암호화 저장을 확인한다
// @Transactional: 테스트마다 끝나면 롤백하므로 DB에 데이터가 남지 않는다
@SpringBootTest
@Transactional
class BillingKeyRepositoryTest {

    // 테스트용 빌링키 형식의 값 (실제 키 아님)
    private static final String BILLING_KEY = "test-billing-key-Z2V0LXRoZS1rZXk";

    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentCustomerRepository paymentCustomerRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private BillingKeyConverter billingKeyConverter;
    @Autowired private EntityManager entityManager;

    private Long newMemberId() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member member = new Member("test-" + suffix + "@example.com", "hashed-password",
                "t" + suffix, LocalDate.of(2001, 3, 14), null);
        return memberRepository.saveAndFlush(member).getId();
    }

    // 1차 캐시를 비워서 다음 조회가 DB에서 다시 읽게 한다
    private void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }

    // ---------- 구매자 키 ----------

    @Test
    void paymentCustomer_isSaved_andFoundByMemberId() {
        Long memberId = newMemberId();
        PaymentCustomer saved = paymentCustomerRepository.saveAndFlush(PaymentCustomer.issue(memberId));
        flushAndClear();

        PaymentCustomer found = paymentCustomerRepository.findById(memberId).orElseThrow();
        assertThat(found.getCustomerKey()).isEqualTo(saved.getCustomerKey());
        assertThat(found.getCustomerKey()).isNotEqualTo(String.valueOf(memberId));
        assertThat(found.isNew()).isFalse();
    }

    @Test
    void paymentCustomer_sameMemberTwice_fails_insteadOfOverwriting() {
        Long memberId = newMemberId();
        paymentCustomerRepository.saveAndFlush(new PaymentCustomer(memberId, "cus-" + UUID.randomUUID()));
        flushAndClear();

        // Persistable 덕분에 merge(덮어쓰기)가 아니라 INSERT → PK 충돌
        assertThatThrownBy(() -> paymentCustomerRepository.saveAndFlush(
                new PaymentCustomer(memberId, "cus-" + UUID.randomUUID())))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void paymentCustomer_duplicateCustomerKey_fails() {
        String customerKey = "cus-" + UUID.randomUUID();
        paymentCustomerRepository.saveAndFlush(new PaymentCustomer(newMemberId(), customerKey));

        assertThatThrownBy(() -> paymentCustomerRepository.saveAndFlush(
                new PaymentCustomer(newMemberId(), customerKey)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void insertIfAbsent_newMember_insertsKey() {
        Long memberId = newMemberId();

        int inserted = paymentCustomerRepository.insertIfAbsent(memberId, "cus-" + memberId + "-a");
        flushAndClear();

        assertThat(inserted).isEqualTo(1);
        assertThat(paymentCustomerRepository.findById(memberId).orElseThrow().getCustomerKey())
                .isEqualTo("cus-" + memberId + "-a");
    }

    @Test
    void insertIfAbsent_existingMember_keepsOldKey_withoutError() {
        Long memberId = newMemberId();
        paymentCustomerRepository.saveAndFlush(new PaymentCustomer(memberId, "cus-" + memberId + "-old"));
        flushAndClear();

        int inserted = paymentCustomerRepository.insertIfAbsent(memberId, "cus-" + memberId + "-new");
        flushAndClear();

        // 충돌로 트랜잭션이 깨지지 않았으므로 이어서 조회할 수 있다
        assertThat(inserted).isZero();
        assertThat(paymentCustomerRepository.findById(memberId).orElseThrow().getCustomerKey())
                .isEqualTo("cus-" + memberId + "-old");
    }

    @Test
    void findByIdForUpdate_returnsKey_orEmpty() {
        Long memberId = newMemberId();
        paymentCustomerRepository.saveAndFlush(new PaymentCustomer(memberId, "cus-" + memberId));
        flushAndClear();

        assertThat(paymentCustomerRepository.findByIdForUpdate(memberId))
                .get().extracting(PaymentCustomer::getCustomerKey).isEqualTo("cus-" + memberId);
        assertThat(paymentCustomerRepository.findByIdForUpdate(newMemberId())).isEmpty();
    }

    // ---------- 저장 카드 ----------

    @Test
    void billingKey_isSaved_andDecryptedOnLoad() {
        Long memberId = newMemberId();
        BillingKey saved = billingKeyRepository.saveAndFlush(
                new BillingKey(memberId, BILLING_KEY, "신한", "53651011****333*"));
        flushAndClear();

        BillingKey found = billingKeyRepository.findById(saved.getId()).orElseThrow();
        assertThat(found.getBillingKey()).isEqualTo(BILLING_KEY);
        assertThat(found.getCardCompany()).isEqualTo("신한");
        assertThat(found.getCardMaskedNumber()).isEqualTo("53651011****333*");
        assertThat(found.isOwnedBy(memberId)).isTrue();
        assertThat(found.isOwnedBy(memberId + 1)).isFalse();
    }

    @Test
    void billingKey_isStoredEncrypted_inDb() {
        BillingKey saved = billingKeyRepository.saveAndFlush(
                new BillingKey(newMemberId(), BILLING_KEY, "신한", "53651011****333*"));
        flushAndClear();

        // 엔티티를 거치지 않고 DB 값을 직접 읽는다
        String stored = (String) entityManager
                .createNativeQuery("SELECT billing_key_encrypted FROM billing_keys WHERE id = :id")
                .setParameter("id", saved.getId())
                .getSingleResult();

        assertThat(stored).isNotEqualTo(BILLING_KEY).doesNotContain(BILLING_KEY);
        assertThat(billingKeyConverter.convertToEntityAttribute(stored)).isEqualTo(BILLING_KEY);
    }

    @Test
    void sameMember_canHaveSeveralCards() {
        Long memberId = newMemberId();
        billingKeyRepository.saveAndFlush(new BillingKey(memberId, BILLING_KEY + "-1", "신한", "53651011****333*"));
        billingKeyRepository.saveAndFlush(new BillingKey(memberId, BILLING_KEY + "-2", "국민", "94451234****567*"));

        Long count = (Long) entityManager
                .createQuery("SELECT COUNT(b) FROM BillingKey b WHERE b.memberId = :memberId")
                .setParameter("memberId", memberId)
                .getSingleResult();
        assertThat(count).isEqualTo(2);
    }
}
