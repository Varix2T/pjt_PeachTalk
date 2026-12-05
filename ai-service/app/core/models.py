"""SQLAlchemy 모델의 공통 부모.

기억 관련 테이블은 모두 `ai` 스키마에 둔다. public 스키마는 Spring 쪽이 관리한다.
각 모듈의 테이블 클래스는 이 Base를 상속한다.
"""

from sqlalchemy import MetaData
from sqlalchemy.orm import DeclarativeBase

AI_SCHEMA = "ai"


class Base(DeclarativeBase):
    metadata = MetaData(schema=AI_SCHEMA)
