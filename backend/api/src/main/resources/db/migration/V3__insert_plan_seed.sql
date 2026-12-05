-- 플랜·한도 초기값 (가안, 원가 계산 후 확정)
INSERT INTO plans (code, name, monthly_price) VALUES
                                                  ('FREE', 'Free', 0),
                                                  ('PRO',  'Pro',  4900),
                                                  ('MAX',  'Max',  9900);

INSERT INTO plan_limits (plan_code, limit_type, limit_value) VALUES
                                                                 ('FREE', 'CHAT_DAILY', 20),
                                                                 ('PRO',  'CHAT_DAILY', 100),
                                                                 ('MAX',  'CHAT_DAILY', 250);
-- TTS_DAILY, PROACTIVE_DAILY는 수치 확정 후 새 마이그레이션으로 추가