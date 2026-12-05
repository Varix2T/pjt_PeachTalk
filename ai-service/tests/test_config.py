"""설정 테스트. 실제 DB 없이 실행된다."""

import pytest
from pydantic import ValidationError

from app.core.config import Settings


def test_app_timezone_defaults_to_seoul() -> None:
    settings = Settings(_env_file=None)

    assert settings.app_timezone == "Asia/Seoul"
    assert str(settings.tz) == "Asia/Seoul"


def test_unknown_app_timezone_fails_at_startup() -> None:
    # 오타(Seol)는 첫 요청이 아니라 설정을 읽는 순간 실패해야 한다.
    with pytest.raises(ValidationError) as exc_info:
        Settings(_env_file=None, app_timezone="Asia/Seol")

    assert "알 수 없는 시간대입니다" in str(exc_info.value)
