package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.user.dto.WithdrawMemberRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

// 회원 탈퇴 요청 형식 검사 (앱 전체는 띄우지 않음). API에서 400으로 나오는지는 MemberWithdrawTest에서 확인한다
class WithdrawMemberRequestTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUpValidator() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        factory.close();
    }

    private Set<String> errorMessages(WithdrawMemberRequest request) {
        Set<ConstraintViolation<WithdrawMemberRequest>> violations = validator.validate(request);
        return violations.stream().map(ConstraintViolation::getMessage).collect(java.util.stream.Collectors.toSet());
    }

    @Test
    void passwordOnly_isValid() {
        assertThat(errorMessages(new WithdrawMemberRequest("peach1234", null, null))).isEmpty();
    }

    @Test
    void allFields_isValid() {
        assertThat(errorMessages(new WithdrawMemberRequest("peach1234", true, "서비스를 잘 쓰지 않아요"))).isEmpty();
    }

    @Test
    void missingOrBlankPassword_isInvalid() {
        assertThat(errorMessages(new WithdrawMemberRequest(null, null, null))).containsExactly("비밀번호를 입력해 주세요.");
        assertThat(errorMessages(new WithdrawMemberRequest("", null, null))).containsExactly("비밀번호를 입력해 주세요.");
        assertThat(errorMessages(new WithdrawMemberRequest("   ", null, null))).containsExactly("비밀번호를 입력해 주세요.");
    }

    @Test
    void reason_upTo200Chars_isValid_over200_isInvalid() {
        assertThat(errorMessages(new WithdrawMemberRequest("peach1234", null, "가".repeat(200)))).isEmpty();
        assertThat(errorMessages(new WithdrawMemberRequest("peach1234", null, "가".repeat(201))))
                .containsExactly("탈퇴 사유는 200자 이하로 입력해 주세요.");
    }

    @Test
    void subscriptionConfirmed_onlyWhenTrue() {
        assertThat(new WithdrawMemberRequest("peach1234", true, null).isActiveSubscriptionConfirmed()).isTrue();
        assertThat(new WithdrawMemberRequest("peach1234", false, null).isActiveSubscriptionConfirmed()).isFalse();
        assertThat(new WithdrawMemberRequest("peach1234", null, null).isActiveSubscriptionConfirmed()).isFalse();
    }

    @Test
    void toString_hidesPassword() {
        String text = new WithdrawMemberRequest("peach1234", true, "사유").toString();

        assertThat(text).doesNotContain("peach1234").contains("password=****");
    }
}
