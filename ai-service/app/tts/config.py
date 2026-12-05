"""TTS 합성·음성 저장소 설정.

다른 모듈(core Settings, GuardrailSettings)과 같은 방식으로 .env 파일 또는 프로세스 환경변수에서 읽는다.
환경변수가 .env보다 우선한다. 서버는 .env를 파일로만 마운트하므로(os.getenv로는 보이지 않는다) 반드시 이 설정을 거친다.
GMS API 키는 공통 GMS_API_KEY(core Settings)를 같이 쓴다.
"""

from functools import lru_cache

from pydantic import Field, SecretStr
from pydantic_settings import BaseSettings, SettingsConfigDict


class TtsSettings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    # GMS 음성 생성 (Gemini Interactions 주소·모델·기본 음색)
    tts_gms_url: str = ""
    tts_gms_model: str = ""
    tts_gms_voice: str = ""
    tts_gms_voice_styles: dict[str, str] = Field(default_factory=dict)

    # RunPod 음색 변환 워커의 /convert 전체 주소와 공유 토큰
    tts_runpod_url: str = ""
    tts_niah_synthesis_url: str = ""
    tts_runpod_token: SecretStr | None = None

    # 합성한 WAV를 올리는 비공개 S3. 버킷이 비어 있으면 /tts는 503 TTS_UNAVAILABLE
    storage_s3_bucket: str = ""
    storage_s3_region: str = "ap-northeast-2"

    # 선택. 둘 다 있으면 이 키로 S3에 올리고, 없으면 AWS SDK 기본 자격증명(프로세스 환경변수·~/.aws·EC2 IAM 역할)을 쓴다
    aws_access_key_id: str = ""
    aws_secret_access_key: SecretStr | None = None

    @property
    def runpod_token(self) -> str:
        return self.tts_runpod_token.get_secret_value() if self.tts_runpod_token else ""

    def s3_client_kwargs(self) -> dict[str, str]:
        """boto3.client("s3", **kwargs)에 넘길 인자. 키가 없으면 리전만 넘겨 기본 자격증명 순서를 따른다."""
        kwargs = {"region_name": self.storage_s3_region.strip() or "ap-northeast-2"}
        key_id = self.aws_access_key_id.strip()
        secret = self.aws_secret_access_key.get_secret_value().strip() if self.aws_secret_access_key else ""
        if key_id and secret:
            kwargs["aws_access_key_id"] = key_id
            kwargs["aws_secret_access_key"] = secret
        return kwargs


@lru_cache
def get_tts_settings() -> TtsSettings:
    return TtsSettings()
