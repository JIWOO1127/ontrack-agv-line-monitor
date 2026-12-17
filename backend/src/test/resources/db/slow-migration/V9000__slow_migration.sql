-- 테스트 전용(DbSocketTimeoutSpringTest). 앱의 DB 응답 제한보다 오래 걸리는 마이그레이션을 흉내 낸다.
-- 운영 마이그레이션 폴더(db/migration)가 아니므로 앱에는 들어가지 않는다.
SELECT pg_sleep(3);
