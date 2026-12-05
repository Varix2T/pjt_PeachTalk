"""eval/retry_check.py 판정 함수 (S15P31C109-263). 서버·DB 없이 순수 함수만 본다."""
from eval.retry_check import judge_case1, judge_case2_fail, judge_case2_retry, judge_case3

OK = {"status_code": 200, "user_message_id": 10, "ai_message_id": 11}
JOB = {"id": 5, "status": "registered", "attempts": 0}


def test_case1_same_ids_one_job_passes():
    ok, _ = judge_case1(OK, dict(OK), [JOB])
    assert ok


def test_case1_new_message_id_or_two_jobs_fails():
    assert not judge_case1(OK, {**OK, "user_message_id": 12}, [JOB])[0]
    assert not judge_case1(OK, dict(OK), [JOB, {**JOB, "id": 6}])[0]
    assert not judge_case1(OK, {**OK, "ai_message_id": 13}, [JOB])[0]


def test_case2_fail_requires_504_saved_message_registered_job():
    message = {"id": 10, "next_message": None}
    assert judge_case2_fail({"status_code": 504}, message, [JOB])[0]
    assert not judge_case2_fail({"status_code": 200}, message, [JOB])[0]
    assert not judge_case2_fail({"status_code": 504}, None, [JOB])[0]
    assert not judge_case2_fail({"status_code": 504}, {**message, "next_message": {"id": 11}}, [JOB])[0]
    assert not judge_case2_fail({"status_code": 504}, message, [{**JOB, "status": "queued"}])[0]


def test_case2_retry_same_row_moves_to_queued():
    queued = {**JOB, "status": "queued"}
    assert judge_case2_retry([JOB], OK, 10, [queued])[0]
    assert not judge_case2_retry([JOB], {**OK, "user_message_id": 12}, 10, [queued])[0]
    assert not judge_case2_retry([JOB], OK, 10, [{**queued, "id": 6}])[0]
    assert not judge_case2_retry([JOB], OK, 10, [JOB])[0]


def test_case3_second_must_be_409_without_rows():
    second = {"status_code": 409, "code": "CHAT_REPLY_IN_PROGRESS"}
    assert judge_case3(OK, second, None, 3, 4)[0]
    assert not judge_case3(OK, {"status_code": 200}, None, 3, 4)[0]
    assert not judge_case3(OK, second, {"id": 12}, 3, 4)[0]
    assert not judge_case3(OK, second, None, 3, 5)[0]
